"""Small supervised categorical model. Unconfirmed OCR hints never train it."""
import hashlib
import math
from pathlib import Path

from research_lab.checkpoint import atomic_json
from .engine import FIELDS, LABELS, load_json, validate_report, values, TAG

BINS = (5, 6, 10)


def features(state):
    if (not isinstance(state, dict) or set(state) != set(FIELDS)
            or any(type(state[k]) is not int or not lo <= state[k] <= hi
                   for k, (lo, hi) in FIELDS.items())):
        raise ValueError("invalid state")
    return min(state["hp"] // 20, 4), min(state["gold"] // 10, 5), state["level"] - 1


def examples(report):
    out = []
    rows = report["samples"]
    for i, row in enumerate(rows[1:], 1):
        before, after = values(rows[i-1]), values(row)
        if row["confirmed"] and before is not None and after is not None:
            out.append((features(before), row["label"]))
    return out


def fit(items):
    counts = {label: 0 for label in LABELS}
    bins = {label: [[0] * n for n in BINS] for label in LABELS}
    for vector, label in items:
        counts[label] += 1
        for i, value in enumerate(vector):
            bins[label][i][value] += 1
    return counts, bins


def validate_model(model):
    if (not isinstance(model, dict) or model.get("schema") != 1 or model.get("algorithm") != "categorical-nb-v1"
            or not isinstance(model.get("patch"), str) or not TAG.fullmatch(model["patch"])):
        raise ValueError("invalid model")
    counts, bins = model.get("counts"), model.get("bins")
    if (not isinstance(counts, dict) or not isinstance(bins, dict) or set(counts) != set(LABELS)
            or set(bins) != set(LABELS)):
        raise ValueError("invalid model counts")
    for label in LABELS:
        n, columns = counts[label], bins[label]
        if (type(n) is not int or not 0 <= n <= 180000
                or not isinstance(columns, list) or len(columns) != len(BINS)):
            raise ValueError("invalid model label")
        for col, size in zip(columns, BINS):
            if (not isinstance(col, list) or len(col) != size or any(type(v) is not int or v < 0 for v in col)
                    or sum(col) != n):
                raise ValueError("invalid model feature counts")
    return model


def predict(model, state):
    vector = features(state)
    return scores(validate_model(model), vector)


def scores(model, vector):
    counts, bins = model["counts"], model["bins"]
    total = sum(counts.values())
    log_scores = {}
    for label in LABELS:
        # Restrict to observed labels. Laplace-smooth feature likelihoods.
        if counts[label] <= 0:
            continue
        log_scores[label] = math.log(counts[label] / total) + sum(
            math.log((bins[label][i][v]+1) / (counts[label]+BINS[i]))
            for i, v in enumerate(vector))
    if not log_scores:
        raise ValueError("model has no labels")
    max_score = max(log_scores.values())
    weights = {label: math.exp(score-max_score) for label, score in log_scores.items()}
    norm = sum(weights.values())
    return {label: round(weight/norm, 6) for label, weight in
            sorted(weights.items(), key=lambda item: (-item[1], item[0]))}


def train(paths, output, *, patch, seed=42):
    if not isinstance(patch, str) or not TAG.fullmatch(patch) or type(seed) is not int:
        raise ValueError("invalid patch/seed")
    output = Path(output)
    if output.exists():
        raise ValueError("model already exists")
    paths = list(paths)
    if not 2 <= len(paths) <= 500:
        raise ValueError("provide 2–500 video reports")
    by_video = {}
    for path in paths:
        report = validate_report(load_json(path))
        if report["patch"] != patch:
            raise ValueError("mixed patch; select one patch")
        video = report["video_sha256"]
        if video in by_video:
            raise ValueError("duplicate video SHA; prevents exact-file leakage")
        by_video[video] = examples(report)
    grouped = [video for video, rows in by_video.items() if rows]
    if len(grouped) < 2:
        raise ValueError("need confirmed intervals from at least two distinct videos")
    ordered = sorted(grouped, key=lambda h: hashlib.sha256(f"{seed}:{h}".encode()).digest())
    test_ids = ordered[:max(1, len(ordered)//5)]
    train_ids = ordered[len(test_ids):]
    training = [item for video in train_ids for item in by_video[video]]
    testing = [item for video in test_ids for item in by_video[video]]
    if len(training) < 2 or len(set(label for _, label in training)) < 2:
        raise ValueError("training split requires at least two different confirmed labels")
    counts, bins = fit(training)
    model = {"schema": 1, "algorithm": "categorical-nb-v1", "patch": patch, "counts": counts,
             "bins": bins, "seed": seed, "train_videos": train_ids, "test_videos": test_ids}
    majority = max(LABELS, key=lambda label: counts[label])
    correct = sum(next(iter(scores(model, vector))) == label for vector, label in testing)
    baseline = sum(majority == label for _, label in testing)
    model["evaluation"] = {"train_samples": len(training), "test_samples": len(testing),
                           "accuracy": round(correct/len(testing), 6),
                           "majority_baseline": round(baseline/len(testing), 6),
                           "evaluation_kind": "held-out-video action labels; not placement/rank"}
    atomic_json(output, model)
    return model
