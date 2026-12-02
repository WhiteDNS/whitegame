"""Verify two executable paths and TUN cleanup inside a disposable Linux network namespace."""

import concurrent.futures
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
import zipfile


TARGET = "198.51.100.23"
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


if len(sys.argv) != 2:
    raise SystemExit(f"Usage: unshare -n python3 {sys.argv[0]} Xray-linux-64.zip")
if os.path.samefile("/proc/self/ns/net", "/proc/1/ns/net"):
    raise SystemExit("Run this probe in a disposable network namespace with unshare -n.")
package_script = pathlib.Path(__file__).resolve().parents[3] / "package-linux.sh"
expected_checksum = next(line.split("=", 1)[1] for line in package_script.read_text().splitlines()
                         if line.startswith("xray_sha256="))
with tempfile.TemporaryDirectory(prefix="whitegame-xray-") as directory:
    root = pathlib.Path(directory)
    archive_path = shutil.copyfile(sys.argv[1], root / "xray.zip")
    with open(archive_path, "rb") as archive:
        if hashlib.file_digest(archive, "sha256").hexdigest() != expected_checksum:
            raise SystemExit("Archive checksum differs from the packaged Xray version.")
    subprocess.run(["ip", "link", "set", "lo", "up"], check=True)
    with zipfile.ZipFile(archive_path) as archive:
        binary = pathlib.Path(archive.extract("xray", root))
    binary.chmod(0o700)
    selected = root / "selected-app"
    shutil.copy2(sys.executable, selected)
    servers = []
    outbounds = []
    for marker in ("direct", "selected"):
        tcp = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Http)
        port = tcp.server_address[1]
        udp = socketserver.ThreadingUDPServer(("127.0.0.1", port), Datagram)
        for server in (tcp, udp):
            server.marker = marker.encode()
            threading.Thread(target=server.serve_forever, daemon=True).start()
            servers.append(server)
        outbounds.append({"tag": marker, "protocol": "freedom", "settings": {"redirect": f"127.0.0.1:{port}"}})

    path = root / "xray.json"
    path.write_text(json.dumps({
        "log": {"loglevel": "warning"},
        "inbounds": [{"protocol": "tun", "tag": "tun", "settings": {
            "name": "whitegtest", "gateway": ["198.18.0.1/30"],
            "autoSystemRoutingTable": [f"{TARGET}/32"], "autoOutboundsInterface": "",
        }}],
        "outbounds": outbounds,
        "routing": {"rules": [{"type": "field", "inboundTag": ["tun"], "process": [str(selected)], "outboundTag": "selected"}]},
    }))
    core = subprocess.Popen([binary, "run", "-config", path])
    try:
        for _ in range(50):
            route = subprocess.run(["ip", "route", "get", TARGET], text=True, capture_output=True)
            if "dev whitegtest" in route.stdout:
                break
            if core.poll() is not None:
                raise RuntimeError("Xray exited before installing the TUN route")
            time.sleep(0.1)
        else:
            raise RuntimeError("Xray did not install the test TUN route")

        def run(app, kind, expected):
            result = subprocess.run([app, "-c", CLIENT, TARGET, kind], text=True, capture_output=True, timeout=6)
            marker = result.stdout.strip() or (result.stderr.splitlines() or ["no output"])[-1]
            print(f"{expected} {kind} -> {marker}", flush=True)
            return result.returncode == 0 and marker == expected

        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as tasks:
            results = [tasks.submit(run, app, kind, marker)
                       for app, marker in ((sys.executable, "direct"), (selected, "selected"))
                       for kind in ("tcp", "udp-connected", "udp-unconnected")]
            ok = all(result.result() for result in concurrent.futures.as_completed(results))
    finally:
        core.terminate()
        try:
            core.wait(timeout=5)
        except subprocess.TimeoutExpired:
            core.kill()
            core.wait()
            raise
        for server in servers:
            server.server_close()
    route = subprocess.run(["ip", "route", "get", TARGET], text=True, capture_output=True)
    print(f"route removed={route.returncode != 0}")
    sys.exit(0 if ok and route.returncode != 0 else 1)
