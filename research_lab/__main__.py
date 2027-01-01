"""CLI for Cloud experiments and a small Termux worker."""
import argparse
import json
from pathlib import Path
import sys

from .checkpoint import atomic_json, load_policy, save_policy
from .experiment import evaluate, replay, train
from .policy import QPolicy

DEFAULT_MODEL = Path("research_lab/runs/policy.json")
DEFAULT_REPORT = Path("research_lab/runs/report.json")


def bounded_int(low: int, high: int):
    def parse(raw: str) -> int:
        try:
            value = int(raw)
        except ValueError as exc:
            raise argparse.ArgumentTypeError("expected integer") from exc
        if not low <= value <= high:
            raise argparse.ArgumentTypeError(f"expected integer in [{low}, {high}]")
        return value
    return parse


def parser() -> argparse.ArgumentParser:
    cli = argparse.ArgumentParser(description="Offline strategy AI research lab")
    sub = cli.add_subparsers(dest="command", required=True)

    learning = sub.add_parser("train", help="create or resume a local model")
    learning.add_argument("--episodes", type=bounded_int(1, 1_000_000), default=1000)
    learning.add_argument("--seed", type=bounded_int(0, 2**32 - 1))
    learning.add_argument("--model", type=Path, default=DEFAULT_MODEL)
    learning.add_argument("--checkpoint-every", type=bounded_int(1, 100_000), default=100)
    learning.add_argument("--resume", action="store_true")

    benchmark = sub.add_parser("evaluate", help="compare model against fixed policies")
    benchmark.add_argument("--games", type=bounded_int(1, 100_000), default=500)
    benchmark.add_argument("--seed", type=bounded_int(0, 2**32 - 1), default=2027)
    benchmark.add_argument("--model", type=Path, default=DEFAULT_MODEL)
    benchmark.add_argument("--report", type=Path, default=DEFAULT_REPORT)

    trace = sub.add_parser("replay", help="record actions and state in one benchmark match")
    trace.add_argument("--seed", type=bounded_int(0, 2**32 - 1), default=2027)
    trace.add_argument("--episode", type=bounded_int(0, 100_000_000), default=0)
    trace.add_argument("--model", type=Path, default=DEFAULT_MODEL)
    trace.add_argument("--out", type=Path, default=Path("research_lab/runs/replay.json"))

    status = sub.add_parser("status", help="inspect checkpoint metadata")
    status.add_argument("--model", type=Path, default=DEFAULT_MODEL)

    server = sub.add_parser("serve", help="read-only localhost status/report HTTP")
    server.add_argument("--model", type=Path, default=DEFAULT_MODEL)
    server.add_argument("--report", type=Path, default=DEFAULT_REPORT)
    server.add_argument("--port", type=bounded_int(1024, 65535), default=8765)

    return cli


def metadata(policy: QPolicy) -> dict:
    return {"episodes": policy.episodes, "states": len(policy.table), "seed": policy.seed}


def main(argv: list[str] | None = None) -> int:
    cli = parser()
    args = cli.parse_args(argv)
    try:
        if args.command == "train":
            if args.resume:
                policy = load_policy(args.model)
                if args.seed is not None and args.seed != policy.seed:
                    raise ValueError("--seed must match the resumed model")
            else:
                if args.model.exists():
                    raise ValueError("model already exists; use --resume or another --model")
                policy = QPolicy(seed=42 if args.seed is None else args.seed)
            left = args.episodes
            try:
                while left:
                    batch = min(left, args.checkpoint_every)
                    train(policy, batch)
                    save_policy(args.model, policy)
                    left -= batch
                    print(json.dumps(metadata(policy)), flush=True)
            except KeyboardInterrupt:
                print("Stopped; last completed atomic checkpoint is retained.", file=sys.stderr)
                return 130
        elif args.command == "evaluate":
            if args.model.resolve() == args.report.resolve():
                raise ValueError("--report must not overwrite the model")
            report = evaluate(load_policy(args.model), args.games, args.seed)
            atomic_json(args.report, report)
            print(json.dumps(report, indent=2))
        elif args.command == "replay":
            if args.model.resolve() == args.out.resolve():
                raise ValueError("--out must not overwrite the model")
            result = replay(load_policy(args.model), args.seed, args.episode)
            atomic_json(args.out, result)
            print(json.dumps({"placement": result["placement"], "rounds": len(result["rounds"]),
                              "out": str(args.out)}))
        elif args.command == "status":
            print(json.dumps(metadata(load_policy(args.model))))
        elif args.command == "serve":
            from .server import serve
            serve(args.model, args.report, args.port)
    except (ValueError, OSError) as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
