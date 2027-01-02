"""Real loopback TLS, WebSocket reconnect, and abrupt process restart."""
import inspect
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import unittest
from urllib.error import HTTPError
from urllib.request import build_opener, HTTPSHandler, ProxyHandler, Request

from websockets.sync.client import connect


@unittest.skipUnless(shutil.which("openssl"), "openssl is required for the TLS integration test")
class NetworkTests(unittest.TestCase):
    def test_tls_websocket_reconnect_and_crash_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cert, key, tokens = root / "cert.pem", root / "key.pem", root / "tokens"
            token = "n" * 48
            tokens.write_text(token + "\n")
            tokens.chmod(0o600)
            subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                            "-days", "1", "-keyout", str(key), "-out", str(cert),
                            "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1"],
                           check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            context = ssl.create_default_context(cafile=str(cert))
            opener = build_opener(ProxyHandler({}), HTTPSHandler(context=context))
            with socket.socket() as sock:
                sock.bind(("127.0.0.1", 0))
                port = sock.getsockname()[1]
            url = f"https://127.0.0.1:{port}/v1/"
            args = [sys.executable, "-m", "research_lab.remote", "--port", str(port),
                    "--token-file", str(tokens), "--data-dir", str(root / "data"),
                    "--cert", str(cert), "--key", str(key)]
            env = {**os.environ, "TFT_MIN_FREE_RAM_MB": "0", "TFT_MAX_TEMP_C": "110"}
            auth = {"Authorization": "Bearer " + token}

            def ask(path, body=None, authorized=True):
                headers = auth.copy() if authorized else {}
                if body is not None:
                    headers["Content-Type"] = "application/json"
                req = Request(url + path, headers=headers,
                              data=json.dumps(body).encode() if body is not None else None)
                with opener.open(req, timeout=3) as response:
                    return json.load(response)

            def launch():
                return subprocess.Popen(args, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

            def wait_for(fn, timeout=30):
                end = time.monotonic() + timeout
                while time.monotonic() < end:
                    try:
                        result = fn()
                        if result:
                            return result
                    except OSError:
                        pass
                    time.sleep(.025)
                self.fail("server condition timed out")

            def websocket():
                options = {"ssl": context, "additional_headers": auth, "open_timeout": 3}
                if "proxy" in inspect.signature(connect).parameters:
                    options["proxy"] = None
                return connect(f"wss://127.0.0.1:{port}/v1/ws", **options)

            p = launch()
            try:
                wait_for(lambda: ask("health"))
                with self.assertRaises(HTTPError) as error:
                    ask("health", authorized=False)
                self.assertEqual(error.exception.code, 401)
                with websocket() as ws:
                    self.assertEqual(json.loads(ws.recv(timeout=3))["type"], "status")
                ask("training/start", {"episodes": 500})
                def checkpoint_ready():
                    training = ask("status")["training"]
                    return training if training["checkpoint_episodes"] >= 20 else None
                before = wait_for(checkpoint_ready)
                p.kill()
                p.wait(timeout=5)
                p = launch()
                wait_for(lambda: ask("health"))
                after = ask("status")["training"]
                self.assertEqual(after["id"], before["id"])
                self.assertGreaterEqual(after["checkpoint_episodes"], before["checkpoint_episodes"])
                self.assertEqual(after["target_episodes"], before["target_episodes"])
                with websocket() as ws:
                    data = json.loads(ws.recv(timeout=3))["data"]
                    self.assertEqual(data["training"]["id"], before["id"])
                if after["state"] == "running":
                    ask("training/stop", {})
                    wait_for(lambda: ask("status")["training"]["state"] == "stopped")
            finally:
                if p.poll() is None:
                    p.terminate()
                    try:
                        p.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        p.kill()
                        p.wait(timeout=5)


if __name__ == "__main__":
    unittest.main()
