"""Adapter for an existing Telegram poller. DOES NOT poll or send Telegram itself.

The caller must pass a Telegram update obtained by its authenticated bot.
Both private chat ID and sender ID must be explicitly allowlisted.
"""
import json
import os
from pathlib import Path
import ssl
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import (build_opener, HTTPRedirectHandler, HTTPSHandler, ProxyHandler, Request)

from .config import read_tokens


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class LocalApi:
    def __init__(self, base: str, token: str, ca: str | None = None):
        url = urlsplit(base)
        if (url.scheme not in {"http", "https"} or url.hostname not in {"127.0.0.1", "localhost", "::1"}
                or url.username or url.password or url.path not in {"", "/"} or url.query or url.fragment):
            raise ValueError("Telegram bridge must target loopback")
        self.base = base.rstrip("/")
        self.token = token
        context = ssl.create_default_context(cafile=ca)
        self.opener = build_opener(ProxyHandler({}), NoRedirect(), HTTPSHandler(context=context))

    def call(self, path: str, body: dict | None = None) -> dict:
        request = Request(self.base + "/v1/" + path,
                          headers={"Authorization": "Bearer " + self.token, "Content-Type": "application/json"},
                          data=None if body is None else json.dumps(body).encode(),
                          method="GET" if body is None else "POST")
        with self.opener.open(request, timeout=6) as response:
            raw = response.read(512 * 1024 + 1)
            if len(raw) > 512 * 1024:
                raise ValueError("response too large")
            return json.loads(raw)


HELP = (
    "/research — menu nút bấm (khi bot đã gắn menu adapter)\n"
    "/research_status — trạng thái AI/server\n"
    "/research_train 1000 — training thêm\n"
    "/research_pause · /research_resume · /research_stop\n"
    "/research_models — phiên bản model\n"
    "/research_history — kết quả gần nhất\n"
    "/research_logs — nhật ký\n"
    "/research_version — phiên bản backend\n"
    "/research_update · /research_update_status — cập nhật opt-in"
)


def handle_update(update: dict, *, allowed_chat_id: int, allowed_user_id: int, client: LocalApi) -> str | None:
    message = update.get("message", {})
    chat, sender = message.get("chat", {}), message.get("from", {})
    text = message.get("text")
    if not isinstance(text, str) or not (text.startswith("/research_") or text.split("@", 1)[0] == "/research"):
        return None
    if chat.get("type") != "private" or chat.get("id") != allowed_chat_id or sender.get("id") != allowed_user_id:
        return None
    parts = text.split()
    command = parts[0].split("@", 1)[0]
    try:
        if command in {"/research", "/research_help"}:
            return HELP
        if command == "/research_status" and len(parts) == 1:
            status = client.call("status")
            t, m, s = status["training"], status["model"], status["system"]
            return (f"Research {status['api_version']} online\n"
                    f"Model: {m['id']} ({m['episodes']} trận)\n"
                    f"Training: {t['state']} / {t['phase']}\n"
                    f"Tiến độ: {t['episodes']}/{t['target_episodes']}, checkpoint {t['checkpoint_episodes']}\n"
                    f"CPU: {s['cpu_percent']}% · RAM còn {s['ram_available_mb']} MB\n"
                    f"Nhiệt độ: {s['temperature_c']} °C")
        if command == "/research_train" and len(parts) == 2 and parts[1].isdigit() and len(parts[1]) <= 6:
            episodes = int(parts[1])
            if 1 <= episodes <= 100_000:
                t = client.call("training/start", {"episodes": episodes})
                return f"Đã nhận job: {t['id']} · mục tiêu {t['target_episodes']} trận"
        if command in {"/research_pause", "/research_resume", "/research_stop"} and len(parts) == 1:
            t = client.call("training/" + command.removeprefix("/research_"), {})
            return f"Training: {t['state']} · checkpoint {t['checkpoint_episodes']}"
        if command == "/research_version" and len(parts) == 1:
            return "Research backend " + client.call("health")["api_version"]
        if command == "/research_models" and len(parts) == 1:
            return "\n".join(f"{'✓ ' if m['active'] else ''}{m['id']} ({m['episodes']} trận)"
                             for m in client.call("models")["models"][:10])
        if command == "/research_history" and len(parts) == 1:
            items = client.call("history")["experiments"][:5]
            return "\n".join(f"{h['training_episodes']} trận · Top 4 {h['results']['learned']['top4_rate']:.1%} · "
                             f"Hạng TB {h['results']['learned']['mean_placement']}" for h in items) or "Chưa có đánh giá"
        if command == "/research_logs" and len(parts) == 1:
            return "\n".join(f"{e['event']}: {e['message']}" for e in client.call("logs")["logs"][:10]) or "Chưa có nhật ký"
        return HELP
    except HTTPError as exc:
        return f"Server trả HTTP {exc.code}; kiểm tra /research_status trước khi gửi lại lệnh."
    except (OSError, ValueError, KeyError):
        return "Không truy cập được Research Server; kiểm tra backend và cấu hình local."


def handle_from_env(update: dict) -> str | None:
    """Drop-in adapter; configure environment on the existing private bot server."""
    # Check authorization before reading secrets or invoking the local backend.
    message = update.get("message", {})
    if not (str(message.get("text", "")).startswith("/research_") or str(message.get("text", "")).split("@", 1)[0] == "/research"):
        return None
    try:
        chat = int(os.environ["TFT_TELEGRAM_CHAT_ID"])
        user = int(os.environ["TFT_TELEGRAM_USER_ID"])
    except (KeyError, ValueError):
        return None
    if message.get("chat", {}).get("id") != chat or message.get("from", {}).get("id") != user:
        return None
    if message.get("chat", {}).get("type") != "private":
        return None
    # Local admin must explicitly opt in. Only the two exact fixed commands are accepted.
    command = str(message.get("text", "")).strip()
    if command in {"/research_update", "/research_update_status"}:
        if os.environ.get("TFT_RESEARCH_ALLOW_UPDATE") != "1":
            return "Cập nhật từ Telegram chưa được bật trên server."
        from .telegram_update import start_update, update_status
        try:
            if command == "/research_update_status":
                return update_status()
            return start_update(Path(os.environ["TFT_RESEARCH_UPDATE_REPO"]))
        except (OSError, ValueError, KeyError):
            return "Không khởi động được updater; kiểm tra cấu hình local."
    try:
        token_file = Path(os.environ["TFT_TELEGRAM_API_TOKEN_FILE"])
        client = LocalApi(os.environ.get("TFT_REMOTE_URL", "http://127.0.0.1:8766"),
                          read_tokens(token_file)[0], os.environ.get("TFT_REMOTE_CA_FILE"))
        return handle_update(update, allowed_chat_id=chat, allowed_user_id=user, client=client)
    except (KeyError, ValueError, OSError):
        return "Cấu hình Research API trên server chưa hợp lệ."
