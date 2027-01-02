"""Register a validated local offline checkpoint as a selectable model (server stopped)."""
import argparse
import fcntl
from pathlib import Path
from uuid import uuid4

from research_lab.checkpoint import load_policy, save_policy
from .worker import MAX_SNAPSHOTS


def register_model(source: Path, directory: Path) -> str:
    policy = load_policy(source)
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (directory / "worker.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            raise ValueError("stop the backend before importing") from exc
        versions = directory / "versions"
        versions.mkdir(exist_ok=True, mode=0o700)
        if len(list(versions.glob("q-*.json"))) >= MAX_SNAPSHOTS:
            raise ValueError("version limit reached; archive old, inactive versions first")
        model_id = f"q-{policy.episodes}-{uuid4().hex}"
        save_policy(versions / (model_id + ".json"), policy)
        return model_id


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--data-dir", type=Path, required=True)
    args = parser.parse_args()
    try:
        print(register_model(args.source, args.data_dir))
    except (OSError, ValueError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
