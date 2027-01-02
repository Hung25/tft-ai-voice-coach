"""One opt-in local video job at a time; private inbox, no shell interpolation."""
import fcntl
import json
import os
from pathlib import Path
import subprocess
import sys
from time import time
from threading import Thread
from uuid import uuid4

from research_lab.checkpoint import atomic_json
from .engine import EXTENSIONS, analyze, file_digest, load_calibration, load_json
from .learner import train


def root_dir():
    return Path(os.environ.get("TFT_RESEARCH_VIDEO_DIR", Path.home() / ".local/share/tft-research-video")).expanduser().resolve()


def prepare(root):
    root.mkdir(parents=True, exist_ok=True, mode=0o700)
    if root.stat().st_mode & 0o077:
        raise ValueError("video directory must be private (chmod 700)")
    for name in ("inbox", "reports", "models"):
        directory = root / name
        directory.mkdir(exist_ok=True, mode=0o700)
        if directory.is_symlink() or directory.stat().st_mode & 0o077:
            raise ValueError("video subdirectory must be private")


def status(root):
    prepare(root)
    state_path = root / "job.json"
    state = load_json(state_path) if state_path.exists() else {"state": "idle"}
    if state.get("state") == "running":
        with (root / "job.lock").open("a") as lock:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                state = {**state, "state": "interrupted"}
            except BlockingIOError:
                pass
    return {"job": state, "videos": sum(p.is_file() and not p.is_symlink() and p.suffix.lower() in EXTENSIONS
                                       for p in (root / "inbox").iterdir()),
            "reports": len(list((root / "reports").glob("*.json"))),
            "models": len(list((root / "models").glob("*.json"))),
            "calibrated": (root / "calibration.json").is_file()}


def start(root, action):
    if action not in {"analyze", "train"}:
        raise ValueError("invalid video job")
    prepare(root)
    load_calibration(root / "calibration.json")
    with (root / "job.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return "Đang có một tác vụ video. Kiểm tra tiến độ."
        atomic_json(root / "job.json", {"state": "running", "action": action, "started_at": time()})
        try:
            python = os.environ.get("TFT_RESEARCH_VIDEO_PYTHON", sys.executable)
            child = subprocess.Popen([python, "-m", "research_lab.video.jobs", str(root), action, str(lock.fileno())],
                             pass_fds=(lock.fileno(),), stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                             stderr=subprocess.DEVNULL, start_new_session=True)
            Thread(target=child.wait, daemon=True, name="video-job-reaper").start()
        except OSError:
            atomic_json(root / "job.json", {"state": "failed", "action": action, "error": "Không khởi chạy được tác vụ."})
            raise
    return "Đã nhận tác vụ video. Xem Tiến độ trong menu Video."


def perform(root, action):
    prepare(root)
    cfg = load_calibration(root / "calibration.json")
    if action == "analyze":
        candidates = sorted(p for p in (root / "inbox").iterdir()
                            if p.is_file() and not p.is_symlink() and p.suffix.lower() in EXTENSIONS)
        if len(candidates) > 100:
            raise ValueError("inbox limit: 100 videos; archive old files")
        for path in candidates:
            digest = file_digest(path)
            # Include layout/calibration in output ID, but learner rejects duplicate video SHA.
            import hashlib
            tag = hashlib.sha256(json.dumps(cfg, sort_keys=True).encode()).hexdigest()[:12]
            out = root / "reports" / (digest + "-" + tag + ".json")
            if not out.exists():
                report = analyze(path, root / "calibration.json", out, interval=5, max_samples=180)
                return {"report": out.name, "samples": len(report["samples"]),
                        "complete": sum(all(x is not None for x in s["fields"].values()) for s in report["samples"])}
        return {"message": "Không có video mới."}
    if action == "train":
        candidates = [p for p in sorted((root / "reports").glob("*.json"))
                      if not p.is_symlink() and load_json(p).get("patch") == cfg["patch"]]
        if len(list((root / "models").glob("*.json"))) >= 100:
            raise ValueError("archive older video models first")
        model = train(candidates, root / "models" / (uuid4().hex + ".json"), patch=cfg["patch"])
        return model["evaluation"]
    raise ValueError("invalid job")


def main():
    if len(sys.argv) != 4:
        raise SystemExit("local launcher only")
    root, action, fd = Path(sys.argv[1]), sys.argv[2], int(sys.argv[3])
    try:
        try:
            os.nice(10)
        except OSError:
            pass
        try:
            payload = perform(root, action)
            atomic_json(root / "job.json", {"state": "completed", "action": action, "result": payload})
        except (ValueError, OSError, KeyError, TypeError, IndexError, AttributeError) as exc:
            # Do not leak file paths, tokens or command lines to Telegram.
            atomic_json(root / "job.json", {"state": "failed", "action": action,
                        "error": str(exc)[:180] if isinstance(exc, ValueError) else type(exc).__name__})
    finally:
        os.close(fd)


if __name__ == "__main__":
    main()
