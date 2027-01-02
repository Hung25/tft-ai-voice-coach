import argparse
import json
from pathlib import Path

from .engine import LABELS, analyze, review, load_json
from .learner import train, predict


def main():
    p = argparse.ArgumentParser(description="Local offline video learning; no game-client or URL access")
    sub = p.add_subparsers(dest="command", required=True)
    scan = sub.add_parser("analyze")
    for opt in ("video", "calibration", "output"):
        scan.add_argument("--"+opt, type=Path, required=True)
    scan.add_argument("--interval", type=float, default=5)
    scan.add_argument("--max-samples", type=int, default=360)
    scan.add_argument("--confidence", type=int, default=70)
    check = sub.add_parser("review")
    check.add_argument("--report", type=Path, required=True)
    check.add_argument("--timestamp-ms", type=int, required=True)
    check.add_argument("--label", choices=LABELS, required=True)
    learn = sub.add_parser("train")
    learn.add_argument("--reports", type=Path, nargs="+", required=True)
    learn.add_argument("--patch", required=True)
    learn.add_argument("--output", type=Path, required=True)
    guess = sub.add_parser("predict")
    guess.add_argument("--model", type=Path, required=True)
    for field in ("hp", "gold", "level"):
        guess.add_argument("--"+field, type=int, required=True)
    args = p.parse_args()
    try:
        if args.command == "analyze":
            result = analyze(args.video, args.calibration, args.output, interval=args.interval,
                             max_samples=args.max_samples, threshold=args.confidence)
            result = {"samples": len(result["samples"]), "video_sha256": result["video_sha256"]}
        elif args.command == "review":
            review(args.report, args.timestamp_ms, args.label)
            result = {"confirmed": True, "timestamp_ms": args.timestamp_ms}
        elif args.command == "train":
            result = train(args.reports, args.output, patch=args.patch)["evaluation"]
        else:
            result = predict(load_json(args.model), {k: getattr(args, k) for k in ("hp", "gold", "level")})
        print(json.dumps(result))
    except (ValueError, OSError, KeyError, TypeError) as exc:
        p.error(str(exc))


if __name__ == "__main__":
    main()
