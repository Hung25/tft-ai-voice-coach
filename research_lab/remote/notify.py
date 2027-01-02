"""Opt-in Telegram update notice; no polling, no hard-coded credentials."""
import json
import os
from pathlib import Path
from urllib.request import Request, urlopen

from . import API_VERSION


def main():
    try:
        token_file = Path(os.environ["TFT_TELEGRAM_BOT_TOKEN_FILE"])
        if token_file.stat().st_mode & 0o077:
            raise ValueError("bot token file must be private")
        token = token_file.read_text().strip()
        chat = int(os.environ["TFT_TELEGRAM_CHAT_ID"])
        # Strict Telegram token shape; never include the URL or secret in failure output.
        if len(token) > 128 or ":" not in token or any(not (c.isalnum() or c in ":_-") for c in token):
            raise ValueError("invalid bot token")
        message = (
            f"TFT AI Research Lab {API_VERSION}: mã nguồn cập nhật, bài kiểm thử đạt.\n"
            "Khởi động lại backend để sử dụng bản mới.\n"
            "/research_status /research_train /research_pause /research_resume "
            "/research_stop /research_models /research_history /research_logs"
        )
        req = Request(f"https://api.telegram.org/bot{token}/sendMessage",
                      data=json.dumps({"chat_id": chat, "text": message}).encode(),
                      headers={"Content-Type": "application/json"}, method="POST")
        with urlopen(req, timeout=10) as response:
            result = json.loads(response.read(8192))
        if not result.get("ok"):
            raise ValueError("Telegram rejected notice")
        print("Telegram notice sent.")
    except (OSError, ValueError, KeyError):
        raise SystemExit("Telegram notice not sent; check local configuration.")


if __name__ == "__main__":
    main()
