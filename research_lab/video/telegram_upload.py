"""Explicitly user-sent video attachments, not URL downloads. Opt-in only."""
import hashlib
import json
import os
from pathlib import Path
import re
import ssl
import tempfile
from urllib.request import build_opener, ProxyHandler, HTTPSHandler, Request

from research_lab.remote.telegram_bridge import NoRedirect
from .jobs import prepare

LIMIT = 20_000_000
QUOTA = 250_000_000
TOKEN_RE = re.compile(r"[0-9]+:[a-zA-Z0-9_-]{1,110}\Z")
FILE_PATH = re.compile(r"[a-zA-Z0-9_./-]{1,256}\Z")


def accept_video(media, root, token_file):
    prepare(root)
    # The existing bot must explicitly supply a private file; never request tokens in chat.
    token_file = Path(token_file)
    if token_file.stat().st_mode & 0o077:
        raise ValueError("bot token file must be private")
    with token_file.open("rb") as source:
        token = source.read(256).decode().strip()
    if not TOKEN_RE.fullmatch(token):
        raise ValueError("invalid bot token")
    file_id, unique = media.get("file_id"), media.get("file_unique_id")
    size = media.get("file_size")
    if (not isinstance(file_id, str) or not 1 <= len(file_id) <= 512
            or not isinstance(unique, str) or not 1 <= len(unique) <= 256
            or type(size) is not int or not 1 <= size <= LIMIT):
        raise ValueError("Telegram video must be 1–20 MB")
    inbox = root / "inbox"
    target = inbox / ("tg-" + hashlib.sha256(unique.encode()).hexdigest() + ".mp4")
    import fcntl
    with (root / "upload.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError("another upload is running") from None
        if target.exists():
            return "Video đã có trong inbox."
        used = sum(p.stat().st_size for p in inbox.iterdir() if p.is_file())
        if used + size > QUOTA or len(list(inbox.iterdir())) >= 100:
            raise ValueError("inbox quota reached; archive older videos")
        opener = build_opener(ProxyHandler({}), NoRedirect(), HTTPSHandler(context=ssl.create_default_context()))
        request = Request(f"https://api.telegram.org/bot{token}/getFile",
                          data=json.dumps({"file_id": file_id}).encode(),
                          headers={"Content-Type": "application/json"})
        with opener.open(request, timeout=15) as response:
            raw = response.read(16385)
        if len(raw) > 16384:
            raise ValueError("invalid Telegram response")
        data = json.loads(raw)
        path = data.get("result", {}).get("file_path")
        if (data.get("ok") is not True or not isinstance(path, str) or not FILE_PATH.fullmatch(path)
                or path.startswith("/") or any(part in {"", ".", ".."} for part in path.split("/"))):
            raise ValueError("invalid Telegram file path")
        remote_size = data.get("result", {}).get("file_size")
        if remote_size is not None and (type(remote_size) is not int or remote_size != size):
            raise ValueError("Telegram file size mismatch")
        fd, tmp = tempfile.mkstemp(prefix=".upload-", dir=inbox)
        try:
            with os.fdopen(fd, "wb") as out, opener.open(
                    f"https://api.telegram.org/file/bot{token}/{path}", timeout=15) as response:
                total = 0
                from time import monotonic
                deadline = monotonic() + 90
                while True:
                    part = response.read(64*1024)
                    if not part:
                        break
                    total += len(part)
                    if total > size or monotonic() > deadline:
                        raise ValueError("Telegram download interrupted or oversized")
                    out.write(part)
                if total != size:
                    raise ValueError("incomplete Telegram file")
                out.flush()
                os.fsync(out.fileno())
            os.replace(tmp, target)
            return "Đã lưu video riêng tư. Chọn Phân tích video trong menu."
        finally:
            if os.path.exists(tmp):
                os.unlink(tmp)
