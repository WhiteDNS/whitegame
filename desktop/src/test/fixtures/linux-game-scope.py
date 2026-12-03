"""Check that only a Linux game's cgroup and its child processes use the test TUN."""

import contextlib
import json
import pathlib
import runpy
import subprocess
import sys
import tempfile
import uuid


FIXTURE = runpy.run_path(str(pathlib.Path(__file__).with_name("xray-process-routing.py")))
V4 = "198.51.100.23"
V6 = "2001:db8::23"
MARK = "0x5747"
TABLE = "5747"
BACKEND = '''
import http.server, runpy, socket, socketserver, sys, threading
fixture = runpy.run_path(sys.argv[1])
address, marker = sys.argv[2:]
if ':' in address:
    http.server.ThreadingHTTPServer.address_family = socket.AF_INET6
    socketserver.ThreadingUDPServer.address_family = socket.AF_INET6
with http.server.ThreadingHTTPServer((address, 7345), fixture['Http']) as tcp, \
     socketserver.ThreadingUDPServer((address, 7345), fixture['Datagram']) as udp:
    tcp.marker = udp.marker = marker.encode()
    threading.Thread(target=tcp.serve_forever, daemon=True).start()
    print('ready', flush=True)
    udp.serve_forever()
'''


def run(*args, **kwargs):
    return subprocess.run(args, check=True, text=True, timeout=8, **kwargs)


@contextlib.contextmanager
def worker(*args, **settings):
    with subprocess.Popen(args, **settings) as process:
        try:
            yield process
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()


def backend(stack, address, marker, ns=()):
    script = str(pathlib.Path(__file__).with_name("xray-process-routing.py"))
    process = stack.enter_context(worker(*ns, sys.executable, "-c", BACKEND, script, address, marker,
                                         text=True, stdout=subprocess.PIPE))
    # Each bind finishes before the sender can connect.
    ready = subprocess.run(["timeout", "6", "head", "-n", "1"], stdin=process.stdout, text=True, capture_output=True)
    if ready.stdout.strip() != "ready":
        raise RuntimeError(f"The {marker} test destination did not start.")


def verify(scope, expected, reachable=True):
    for destination in (V4, V6):
        for kind in ("tcp", "udp-connected", "udp-unconnected"):
            command = [sys.executable, "-c", FIXTURE["CLIENT"], destination, kind]
            if scope:
                command = [
                    sys.executable, "-c",
                    "import os,pathlib,subprocess,sys; pathlib.Path(sys.argv[1]).write_text(str(os.getpid())); "
                    "sys.exit(subprocess.call(sys.argv[2:]))", str(scope / "cgroup.procs"), *command,
                ]
            result = subprocess.run(command, text=True, capture_output=True, timeout=8)
            if reachable:
                ok = result.returncode == 0 and result.stdout.strip() == expected
            else:
                ok = result.returncode != 0 and any(error in result.stderr for error in (
                    "Network is unreachable", "No route to host", "TimeoutError:"))
            if not ok:
                raise RuntimeError(f"{destination} {kind} expected {expected}, received {result.stdout} {result.stderr}")
            print(f"{destination} {kind}: {expected}", flush=True)


def main(archive):
    FIXTURE["validate_environment"]()
    base = pathlib.Path("/sys/fs/cgroup")
    current = pathlib.Path(pathlib.Path("/proc/self/cgroup").read_text().strip().split(":", 2)[2].lstrip("/"))
    name = current / f"whitegame-test-{uuid.uuid4().hex[:10]}"
    scope = base / name
    with contextlib.ExitStack() as stack:
        temporary = stack.enter_context(tempfile.TemporaryDirectory(prefix="whitegame-scope-"))
        root = pathlib.Path(temporary)
        binary = FIXTURE["unpack_engine"](archive, root)
        scope.mkdir()
        stack.callback(scope.rmdir)
        peer = stack.enter_context(worker("unshare", "--net", "--", "sleep", "120"))
        peer_ns = pathlib.Path(f"/proc/{peer.pid}/ns/net")
        FIXTURE["wait_ready"](peer, lambda: not peer_ns.samefile("/proc/self/ns/net"), 5,
                              "The destination network namespace did not start.")
        ns = ("nsenter", "-t", str(peer.pid), "-n", "--")
        run("ip", "link", "set", "lo", "up")
        run(*ns, "ip", "link", "set", "lo", "up")
        run("ip", "link", "add", "wg-direct", "type", "veth", "peer", "name", "wg-dest", "netns", str(peer.pid))
        run("ip", "link", "set", "wg-direct", "up")
        run(*ns, "ip", "link", "set", "wg-dest", "up")
        for prefix, destination, peer_ip, local_ip in (
            ("32", V4, "192.0.2.1/30", "192.0.2.2/30"),
            ("128", V6, "fd11::1/64", "fd11::2/64"),
        ):
            flags = ("nodad",) if prefix == "128" else ()
            run("ip", "address", "add", local_ip, "dev", "wg-direct", *flags)
            run(*ns, "ip", "address", "add", peer_ip, "dev", "wg-dest", *flags)
            run(*ns, "ip", "address", "add", f"{destination}/{prefix}", "dev", "lo", *flags)
            run("ip", "route", "add", f"{destination}/{prefix}", "via", peer_ip.split("/")[0], "dev", "wg-direct")
            backend(stack, destination, "direct", ns)
        backend(stack, "127.0.0.1", "selected")
        config = root / "tun.json"
        config.write_text(json.dumps({
            "inbounds": [{"protocol": "tun", "settings": {"name": "wg-scope", "gateway": ["198.18.0.1/30", "fd12::1/64"],
                                                             "autoSystemRoutingTable": [], "autoOutboundsInterface": ""}}],
            "outbounds": [{"protocol": "freedom", "settings": {"redirect": "127.0.0.1:7345"}}],
        }), encoding="utf-8")
        with worker(binary, "run", "-config", config) as core:
            FIXTURE["wait_ready"](core, lambda: subprocess.run(["ip", "link", "show", "dev", "wg-scope"],
                                                              capture_output=True, timeout=5).returncode == 0, 10)
            for family, destination, length in (("-4", V4, 32), ("-6", V6, 128)):
                run("ip", family, "route", "add", f"{destination}/{length}", "dev", "wg-scope", "table", TABLE)
                run("ip", family, "rule", "add", "pref", "17001", "fwmark", MARK, "lookup", TABLE)
                run("ip", family, "rule", "add", "pref", "17002", "fwmark", MARK, "unreachable")
            run("nft", "-f", "-", input=f'''
                table inet whitegame_test {{
                    chain output {{
                        type route hook output priority mangle; policy accept;
                        socket cgroupv2 level {len(name.parts)} "{name.as_posix()}" meta mark set {MARK}
                    }}
                }}
            ''')
            verify(None, "direct")
            verify(scope, "selected")
        verify(scope, "blocked after TUN exit", reachable=False)
        verify(None, "direct")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit(f"Usage: {sys.argv[0]} <packaged Linux Xray archive>")
    main(sys.argv[1])
