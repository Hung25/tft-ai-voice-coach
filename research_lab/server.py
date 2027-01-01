"""Local-only read-only HTTP monitoring for the A90 worker.

Use an SSH tunnel for access from another device. No jobs or commands are exposed.
"""
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

from . import RULESET
from .checkpoint import MAX_BYTES, load_policy


def make_server(model: Path, report: Path, port: int = 8765) -> HTTPServer:
    model, report = Path(model), Path(report)

    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(5)

        def reply(self, status: int, payload: dict) -> None:
            body = json.dumps(payload, allow_nan=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            try:
                if self.path == "/health":
                    self.reply(200, {"status": "ok", "ruleset": RULESET})
                elif self.path == "/status":
                    p = load_policy(model)
                    self.reply(200, {"episodes": p.episodes, "states": len(p.table), "seed": p.seed})
                elif self.path == "/report":
                    with report.open("rb") as f:
                        raw = f.read(MAX_BYTES + 1)
                    if len(raw) > MAX_BYTES:
                        raise ValueError("report too large")
                    data = json.loads(raw)
                    if not isinstance(data, dict) or data.get("ruleset") != RULESET:
                        raise ValueError("invalid report")
                    self.reply(200, data)
                else:
                    self.reply(404, {"error": "not found"})
            except FileNotFoundError:
                self.reply(404, {"error": "run train/evaluate first"})
            except (OSError, ValueError):
                self.reply(503, {"error": "artifact unavailable or invalid"})

    return HTTPServer(("127.0.0.1", port), Handler)


def serve(model: Path, report: Path, port: int) -> None:
    with make_server(model, report, port) as server:
        print(f"Research monitor: http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
