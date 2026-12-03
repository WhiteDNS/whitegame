"""Verify executable-based Xray routing on a disposable Windows VM or Linux network namespace."""

import concurrent.futures
import contextlib
import hashlib
import http.server
import json
import os
import pathlib
import shutil
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import uuid
import zipfile


TARGET = "198.51.100.23"
DESKTOP = pathlib.Path(__file__).resolve().parents[3]
WINDOWS = sys.platform == "win32"
CLIENT = '''
import socket, sys
target = (sys.argv[1], 7345)
kind = sys.argv[2]
if kind == "tcp":
    with socket.create_connection(target, timeout=3) as conn:
        conn.sendall(b"GET / HTTP/1.0\\r\\n\\r\\n")
        print(conn.makefile("rb").read().split(b"\\r\\n\\r\\n", 1)[1].decode())
else:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as conn:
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
        self.end_headers()
        self.wfile.write(self.server.marker)

    def log_message(self, *_):
        pass


class Datagram(socketserver.BaseRequestHandler):
    def handle(self):
        _, sock = self.request
        sock.sendto(self.server.marker, self.client_address)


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


def wait_ready(worker, condition, seconds):
    end = time.monotonic() + seconds
    while time.monotonic() < end and worker.poll() is None:
        if condition():
            return
        time.sleep(0.2)
    raise RuntimeError("Xray did not install its test TUN route.")


def linux_route():
    return subprocess.run(["ip", "route", "get", TARGET], text=True, capture_output=True, timeout=8)


@contextlib.contextmanager
def linux_tunnel(binary, config, adapter):
    subprocess.run(["ip", "link", "set", "lo", "up"], check=True, timeout=8)
    worker = subprocess.Popen([binary, "run", "-config", config])
    try:
        wait_ready(worker, lambda: f"dev {adapter}" in linux_route().stdout, 10)
        yield
    finally:
        worker.terminate()
        try:
            worker.wait(timeout=5)
        except subprocess.TimeoutExpired:
            worker.kill()
            worker.wait()
            raise
        if linux_route().returncode == 0:
            raise RuntimeError("The Linux test route remained after disconnect.")
        print("Test route removed", flush=True)


def ps_literal(value):
    return "'" + str(value).replace("'", "''") + "'"


def windows_routes():
    script = ("$ErrorActionPreference='Stop'; "
              f"Get-NetRoute -PolicyStore ActiveStore | Where-Object DestinationPrefix -eq '{TARGET}/32' | "
              "Select-Object -ExpandProperty InterfaceAlias")
    routes = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            check=True, text=True, stdout=subprocess.PIPE, timeout=20)
    return routes.stdout.strip().splitlines()


@contextlib.contextmanager
def windows_tunnel(binary, config, adapter):
    if windows_routes():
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
        if adapter not in windows_routes():
            raise RuntimeError("Wintun reported ready without the fixture host route.")
        yield
    finally:
        (session / "stop").touch()
        worker.wait(timeout=40)
        state = phase()
        if state.get("phase") != "stopped" or windows_routes():
            raise RuntimeError(f"Windows fixture ended with {state.get('phase')}: {state.get('detail')}")
        print("Test route removed", flush=True)


def probe(app, kind, expected, env):
    result = subprocess.run([app, "-c", CLIENT, TARGET, kind], env=env,
                            text=True, capture_output=True, timeout=8)
    marker = result.stdout.strip() or (result.stderr.splitlines() or ["no output"])[-1]
    print(f"{pathlib.Path(app).name} {kind} expected {expected}, received {marker}", flush=True)
    return result.returncode == 0 and marker == expected


def main(archive):
    validate_environment()
    with tempfile.TemporaryDirectory(prefix="whitegame-xray-") as directory, contextlib.ExitStack() as stack:
        root = pathlib.Path(directory).resolve()
        binary = unpack_engine(archive, root)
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
        config = root / f"{adapter}.json"
        config.write_text(json.dumps({
            "log": {"loglevel": "warning"},
            "inbounds": [{"protocol": "tun", "tag": "tun", "settings": {
                "name": adapter, "gateway": ["198.18.0.1/30"],
                "autoSystemRoutingTable": [f"{TARGET}/32"], "autoOutboundsInterface": "",
            }}],
            "outbounds": outbounds,
            "routing": {"rules": [{"type": "field", "inboundTag": ["tun"],
                                  "process": [app.as_posix() for app in selected], "outboundTag": "selected"}]},
        }), encoding="utf-8")
        run_tunnel = windows_tunnel if WINDOWS else linux_tunnel
        with run_tunnel(binary, config, adapter), concurrent.futures.ThreadPoolExecutor(max_workers=9) as tasks:
            results = [tasks.submit(probe, app, kind, expected, env)
                       for app, expected in [(sys.executable, "direct")] + [(app, "selected") for app in selected]
                       for kind in ("tcp", "udp-connected", "udp-unconnected")]
            results = [task.result() for task in concurrent.futures.as_completed(results)]
        return 0 if all(results) else 1


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit(f"Usage: python {sys.argv[0]} <packaged Xray archive>")
    sys.exit(main(sys.argv[1]))
