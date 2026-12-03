"""Verify and measure Xray routing on a disposable Windows VM or Linux network namespace."""

import argparse
import concurrent.futures
import contextlib
import hashlib
import http.server
import json
import os
import pathlib
import shutil
import socket
import socketserver
import ssl
import statistics
import subprocess
import sys
import tempfile
import threading
import time
import uuid
import zipfile


TARGET = "198.51.100.23"
TARGET_V6 = "2001:db8::23"
DESKTOP = pathlib.Path(__file__).resolve().parents[3]
WINDOWS = sys.platform == "win32"
CLIENT = '''
import http.client, json, os, socket, sys, time
target = (sys.argv[1], 7345)
family = socket.AF_INET6 if ":" in target[0] else socket.AF_INET
kind = sys.argv[2]

def read_tcp():
    with socket.create_connection(target, timeout=3) as conn:
        conn.sendall(b"GET / HTTP/1.0\\r\\n\\r\\n")
        with http.client.HTTPResponse(conn) as response:
            response.begin()
            if response.status != 200:
                raise RuntimeError("TCP probe did not receive HTTP 200")
            return response.read().decode()

if kind == "tcp":
    print(read_tcp())
elif kind.startswith("measure-"):
    expected = sys.argv[3].encode()
    started = time.perf_counter()
    if read_tcp().encode() != expected:
        raise RuntimeError("TCP response came from the wrong route")
    tcp_ms = (time.perf_counter() - started) * 1000
    samples = []
    scenario = kind.removeprefix("measure-").encode()
    with socket.socket(family, socket.SOCK_DGRAM) as conn:
        conn.connect(target)
        conn.settimeout(0.75)
        for sequence in range(8):
            payload = scenario + bytes([sequence]) + os.urandom(8)
            started = time.perf_counter()
            conn.send(payload)
            try:
                response = conn.recv(64)
            except TimeoutError:
                samples.append(None)
            else:
                if response != expected + payload:
                    raise RuntimeError("UDP reply has the wrong route or probe identifier")
                samples.append((time.perf_counter() - started) * 1000)
            time.sleep(0.01)
    print(json.dumps({"tcp_ms": tcp_ms, "udp_ms": samples}))
else:
    with socket.socket(family, socket.SOCK_DGRAM) as conn:
        conn.settimeout(3)
        if kind == "udp-connected":
            conn.connect(target)
            conn.send(b"probe")
        else:
            conn.sendto(b"probe", target)
        print(conn.recv(32).decode())
'''


class Http(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200)
        self.send_header("Content-Length", str(len(self.server.marker)))
        self.end_headers()
        self.wfile.write(self.server.marker)

    def log_message(self, *_):
        pass


class Datagram(socketserver.BaseRequestHandler):
    def handle(self):
        payload, sock = self.request
        marker = self.server.marker
        if payload == b"probe":
            sock.sendto(marker, self.client_address)
            return
        if len(payload) < 9:
            return
        scenario, sequence = payload[:-9], payload[-9]
        if scenario not in (b"healthy", b"impaired", b"blocked"):
            return
        if scenario == b"blocked" or (scenario == b"impaired" and sequence == 4):
            return
        if scenario == b"impaired":
            time.sleep(0.06 if sequence % 2 else 0.015)
        sock.sendto(marker + payload, self.client_address)


def validate_environment():
    if WINDOWS:
        import ctypes

        hosted = os.getenv("GITHUB_ACTIONS") == "true" and os.getenv("RUNNER_ENVIRONMENT") == "github-hosted"
        if not (hosted or os.getenv("WHITEGAME_DISPOSABLE_VM") == "1") or not ctypes.windll.shell32.IsUserAnAdmin():
            raise SystemExit("Run this probe as administrator on a disposable Windows VM.")
    elif sys.platform != "linux" or os.path.samefile("/proc/self/ns/net", "/proc/1/ns/net"):
        raise SystemExit("Run this probe in a disposable Linux network namespace with unshare -n.")


def unpack_engine(source, root):
    if WINDOWS:
        script = (DESKTOP / "package.ps1").read_text(encoding="utf-8")
        checksum = next(line.split("'")[1] for line in script.splitlines() if line.startswith("$engineChecksum = "))
        members = ("xray.exe", "wintun.dll")
    else:
        script = (DESKTOP / "package-linux.sh").read_text(encoding="utf-8")
        checksum = next(line.split("=", 1)[1] for line in script.splitlines() if line.startswith("xray_sha256="))
        members = ("xray",)
    archive_path = shutil.copyfile(source, root / "xray.zip")
    with open(archive_path, "rb") as archive:
        if hashlib.file_digest(archive, "sha256").hexdigest() != checksum:
            raise SystemExit("Archive checksum differs from the packaged Xray version.")
    with zipfile.ZipFile(archive_path) as archive:
        for member in members:
            archive.extract(member, root)
    binary = root / members[0]
    binary.chmod(0o700)
    return binary


def wait_ready(worker, condition, seconds, error="Xray did not install its test TUN route."):
    end = time.monotonic() + seconds
    while time.monotonic() < end and worker.poll() is None:
        if condition():
            return
        time.sleep(0.2)
    raise RuntimeError(error)


def linux_route(target):
    return subprocess.run(["ip", "route", "get", target], text=True, capture_output=True, timeout=8)


@contextlib.contextmanager
def linux_tunnel(binary, config, adapter, prefix):
    target = prefix.split("/", 1)[0]
    worker = subprocess.Popen([binary, "run", "-config", config])
    try:
        wait_ready(worker, lambda: f"dev {adapter}" in linux_route(target).stdout, 10)
        yield
    finally:
        worker.terminate()
        try:
            worker.wait(timeout=5)
        except subprocess.TimeoutExpired:
            worker.kill()
            worker.wait()
            raise
        if linux_route(target).returncode == 0:
            raise RuntimeError("The Linux test route remained after disconnect.")
        print("Test route removed", flush=True)


def ps_literal(value):
    return "'" + str(value).replace("'", "''") + "'"


def windows_routes(prefix):
    script = ("$ErrorActionPreference='Stop'; "
              f"Get-NetRoute -PolicyStore ActiveStore | Where-Object DestinationPrefix -eq '{prefix}' | "
              "Select-Object -ExpandProperty InterfaceAlias")
    routes = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            check=True, text=True, stdout=subprocess.PIPE, timeout=20)
    return routes.stdout.strip().splitlines()


@contextlib.contextmanager
def windows_tunnel(binary, config, adapter, prefix):
    if windows_routes(prefix):
        raise RuntimeError("The documentation address already has a host route on this VM.")
    session = config.parent
    status_path = session / "status.json"
    supervisor = DESKTOP / "src/main/resources/whitegame/WindowsNetwork.ps1"
    manifest = json.dumps({
        "kind": "xray", "name": "WhiteGame process routing test", "adapter": adapter, "usesTun": True,
        "reconnect": False, "lease": str(uuid.uuid4()), "payloadSha": hashlib.sha256(config.read_bytes()).hexdigest(),
    })
    wrapper = session / "run-fixture.ps1"
    wrapper.write_text("\n".join((
        f"$session = {ps_literal(session)}", f"$engine = {ps_literal(binary)}", f"$ownerProcessId = {os.getpid()}",
        "$workerId = 'process-fixture'", "$recover = $false",
        f"$manifest = ConvertFrom-Json -InputObject {ps_literal(manifest)}",
        f". {ps_literal(supervisor)}",
    )), encoding="utf-8-sig")

    def phase():
        try:
            return json.loads(status_path.read_text(encoding="utf-8-sig"))
        except FileNotFoundError:
            return {}

    worker = subprocess.Popen(["powershell.exe", "-NoProfile", "-NonInteractive", "-File", wrapper],
                              creationflags=subprocess.CREATE_NO_WINDOW)
    try:
        wait_ready(worker, lambda: phase().get("phase") == "running", 42)
        if adapter not in windows_routes(prefix):
            raise RuntimeError("Wintun reported ready without the fixture host route.")
        yield
    finally:
        (session / "stop").touch()
        worker.wait(timeout=40)
        state = phase()
        if state.get("phase") != "stopped" or windows_routes(prefix):
            raise RuntimeError(f"Windows fixture ended with {state.get('phase')}: {state.get('detail')}")
        print("Test route removed", flush=True)


def probe(app, target, kind, expected, env, launcher=None):
    command = [app, "-c", CLIENT, target, kind]
    if launcher is not None:
        command = [launcher, "-c", "import subprocess, sys; subprocess.run(sys.argv[1:], check=True)", *command]
    result = subprocess.run(command, env=env,
                            text=True, capture_output=True, timeout=8)
    marker = result.stdout.strip() or (result.stderr.splitlines() or ["no output"])[-1]
    role = f"{pathlib.Path(app).name} (launched by selected launcher)" if launcher is not None else pathlib.Path(app).name
    print(f"{role} {kind} expected {expected}, received {marker}", flush=True)
    return result.returncode == 0 and marker == expected


@contextlib.contextmanager
def relay(binary, root, outbound):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    cert = json.loads(subprocess.check_output(
        [binary, "tls", "cert", "-domain=localhost", "-expire=1h", "-json"], text=True, timeout=8,
    ))
    pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert("\n".join(cert["certificate"]))).hexdigest()
    identity = str(uuid.uuid4())
    stream = {"network": "ws", "security": "tls", "wsSettings": {"path": "/whitegame-probe"}}
    settings = outbound["settings"]
    target, target_port = settings["redirect"].rsplit(":", 1)
    settings["finalRules"] = [
        {"action": "allow", "network": "tcp,udp", "port": int(target_port), "ip": [f"{target}/32"]},
        {"action": "block"},
    ]
    config = root / "relay.json"
    config.write_text(json.dumps({
        "log": {"loglevel": "warning", "access": "none"},
        "inbounds": [{
            "listen": "127.0.0.1", "port": port, "protocol": "vless",
            "settings": {"clients": [{"id": identity}], "decryption": "none"},
            "streamSettings": {**stream, "tlsSettings": {"certificates": [cert]}},
        }],
        "outbounds": [outbound],
    }), encoding="utf-8")

    def listening():
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.5):
                return True
        except (ConnectionRefusedError, TimeoutError):
            return False

    with subprocess.Popen([binary, "run", "-config", config]) as worker:
        try:
            wait_ready(worker, listening, 8, "Xray did not start the VLESS relay.")
            yield {
                "tag": "selected", "protocol": "vless",
                "settings": {"address": "127.0.0.1", "port": port, "id": identity, "encryption": "none"},
                "streamSettings": {**stream, "tlsSettings": {"serverName": "localhost", "pinnedPeerCertSha256": pin}},
            }
        finally:
            if worker.poll() is None:
                worker.kill()


def measure(app, target, scenario, marker, env):
    sample = json.loads(subprocess.check_output(
        [app, "-c", CLIENT, target, f"measure-{scenario}", marker], env=env, text=True, timeout=15,
    ))
    udp = sample["udp_ms"]
    warm = [rtt for rtt in udp[1:] if rtt is not None]
    changes = [abs(a - b) for a, b in zip(udp[1:], udp[2:]) if a is not None and b is not None]
    received = sum(rtt is not None for rtt in udp)
    report = {
        "http_first_reply_ms": round(sample["tcp_ms"], 2),
        "udp_first_packet_rtt_ms": round(udp[0], 2) if udp[0] is not None else None,
        "udp_warm_median_ms": round(statistics.median(warm), 2) if warm else None,
        "udp_warm_mean_rtt_change_ms": round(statistics.mean(changes), 2) if changes else None,
        "udp_received": received, "udp_sent": len(udp), "udp_loss_pct": 100 * (len(udp) - received) / len(udp),
    }
    print(f"{marker}/{scenario}: {json.dumps(report)}", flush=True)
    expected_missing = {"healthy": [], "impaired": [4], "blocked": list(range(len(udp)))}[scenario]
    failed = [sequence for sequence, rtt in enumerate(udp) if rtt is None]
    if failed != expected_missing:
        raise RuntimeError(f"{marker}/{scenario}: expected missing probes {expected_missing}, got {failed}")
    if scenario == "impaired" and (report["udp_warm_mean_rtt_change_ms"] or 0) < 20:
        raise RuntimeError("The probe failed to observe the injected UDP RTT variation.")


def main(archive, measure_relay, ipv6):
    validate_environment()
    target = TARGET_V6 if ipv6 else TARGET
    prefix = f"{target}/128" if ipv6 else f"{target}/32"
    gateway = "fd01:7767::1/64" if ipv6 else "198.18.0.1/30"
    with tempfile.TemporaryDirectory(prefix="whitegame-xray-") as directory, contextlib.ExitStack() as stack:
        root = pathlib.Path(directory).resolve()
        binary = unpack_engine(archive, root)
        if not WINDOWS:
            subprocess.run(["ip", "link", "set", "lo", "up"], check=True, timeout=8)
        env = os.environ.copy()
        if WINDOWS:
            # The copied test executables use the same Python runtime as the control.
            env["PYTHONHOME"] = sys.base_prefix
            env["PATH"] = str(pathlib.Path(sys.executable).parent) + os.pathsep + env["PATH"]
        extension = ".exe" if WINDOWS else ""
        selected = [root / f"{name}{extension}" for name in ("selected-game", "selected-launcher")]
        for app in selected:
            shutil.copy2(sys.executable, app)
        adapter = "WG" + uuid.uuid4().hex[:10] if WINDOWS else "whitegtest"
        outbounds = []
        for marker in ("direct", "selected"):
            tcp = stack.enter_context(http.server.ThreadingHTTPServer(("127.0.0.1", 0), Http))
            port = tcp.server_address[1]
            udp = stack.enter_context(socketserver.ThreadingUDPServer(("127.0.0.1", port), Datagram))
            for server in (tcp, udp):
                server.marker = marker.encode()
                threading.Thread(target=server.serve_forever, daemon=True).start()
                stack.callback(server.shutdown)
            outbounds.append({"tag": marker, "protocol": "freedom", "settings": {"redirect": f"127.0.0.1:{port}"}})
        if measure_relay:
            outbounds[1] = stack.enter_context(relay(binary, root, outbounds[1]))
        config = root / f"{adapter}.json"
        config.write_text(json.dumps({
            "log": {"loglevel": "warning"},
            "inbounds": [{"protocol": "tun", "tag": "tun", "settings": {
                "name": adapter, "gateway": [gateway],
                "autoSystemRoutingTable": [prefix], "autoOutboundsInterface": "",
            }}],
            "outbounds": outbounds,
            "routing": {"rules": [{"type": "field", "inboundTag": ["tun"],
                                  "process": [app.as_posix() for app in selected], "outboundTag": "selected"}]},
        }), encoding="utf-8")
        run_tunnel = windows_tunnel if WINDOWS else linux_tunnel
        with run_tunnel(binary, config, adapter, prefix), concurrent.futures.ThreadPoolExecutor(max_workers=9) as tasks:
            results = [tasks.submit(probe, app, target, kind, expected, env)
                       for app, expected in [(sys.executable, "direct")] + [(app, "selected") for app in selected]
                       for kind in ("tcp", "udp-connected", "udp-unconnected")]
            results = [task.result() for task in concurrent.futures.as_completed(results)]
            results.append(probe(selected[0], target, "udp-connected", "selected", env, launcher=selected[1]))
            results.append(probe(sys.executable, target, "udp-connected", "direct", env, launcher=selected[1]))
            if measure_relay and all(results):
                measure(sys.executable, target, "healthy", "direct", env)
                for scenario in ("healthy", "impaired", "blocked"):
                    measure(selected[0], target, scenario, "selected", env)
        return 0 if all(results) else 1


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", help="The packaged Xray archive for this platform")
    parser.add_argument("--measure-relay", action="store_true", help="Compare the direct route with a controlled VLESS relay")
    parser.add_argument("--ipv6", action="store_true", help="Route an isolated IPv6 documentation address")
    args = parser.parse_args()
    sys.exit(main(args.archive, args.measure_relay, args.ipv6))
