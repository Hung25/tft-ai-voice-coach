"""Opt-in fixed-branch source updater for the authorized existing Telegram bot.

No user input is interpolated into commands. The operator enables and sets the
local repo path; update script stages and tests source before fast-forwarding.
"""
import fcntl
import json
import os
from pathlib import Path
import subprocess
import sys
from time import time

from research_lab.checkpoint import atomic_json

STATUS_DIR = Path.home() / ".config/tft-research"


def start_update(repo: Path, status_dir: Path = STATUS_DIR) -> str:
    repo = repo.resolve(strict=True)
    script = repo / "scripts/update-research-termux.sh"
    if not (repo / ".git").exists() or not script.is_file():
        raise ValueError("update requires a checked-out research repository")
    status_dir.mkdir(parents=True, exist_ok=True, mode=0o700)
    lock = (status_dir / "update.lock").open("a")
    try:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return "Đang có lượt cập nhật; dùng /research_update_status."
        status = status_dir / "update-status.json"
        atomic_json(status, {"state": "running", "timestamp": time()})
        with (status_dir / "update.log").open("a") as log:
            os.chmod(log.name, 0o600)
            try:
                subprocess.Popen([sys.executable, "-m", "research_lab.remote.telegram_update",
                                  str(repo), str(status), str(lock.fileno())],
                                 cwd=repo, stdin=subprocess.DEVNULL, stdout=log, stderr=log,
                                 pass_fds=(lock.fileno(),), start_new_session=True)
            except OSError:
                atomic_json(status, {"state": "failed", "timestamp": time()})
                raise
        return "Đã khởi động cập nhật source + test. /research_update_status để xem kết quả; restart backend sau khi đạt."
    finally:
        lock.close()


def update_status(status_dir: Path = STATUS_DIR) -> str:
    status = status_dir / "update-status.json"
    if not status.exists():
        return "Chưa có lượt cập nhật."
    data = json.loads(status.read_text())
    state = data.get("state", "unknown")
    if state == "passed":
        return "Cập nhật source và kiểm thử đạt. Restart backend để nạp code mới."
    if state == "failed":
        return "Cập nhật/test chưa đạt. Kiểm tra update.log ở server qua SSH."
    if state == "running":
        # Detect a crashed updater without falsely reporting indefinite progress.
        with (status_dir / "update.lock").open("a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                return "Đang cập nhật và chạy test."
            return "Updater bị gián đoạn; kiểm tra update.log và thử lại."
    return "Không xác định trạng thái cập nhật."


def main():
    if len(sys.argv) != 4:
        raise SystemExit("local updater only")
    repo, status = Path(sys.argv[1]), Path(sys.argv[2])
    fd = int(sys.argv[3])
    try:
        code = subprocess.run(["bash", str(repo / "scripts/update-research-termux.sh")],
                              cwd=repo, check=False).returncode
        atomic_json(status, {"state": "passed" if code == 0 else "failed", "timestamp": time()})
    finally:
        os.close(fd)


if __name__ == "__main__":
    main()
