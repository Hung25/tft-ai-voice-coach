"""Versioned, bounded JSON checkpoints (no executable/pickle data)."""
import json
import math
import os
from pathlib import Path
import tempfile

from . import RULESET
from .policy import ACTION_COUNT, STATE_LIMITS, QPolicy

SCHEMA = 1
MAX_BYTES = 8 * 1024 * 1024


def atomic_json(path: Path, data: dict) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temp = tempfile.mkstemp(prefix=f".{path.name}.", dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(data, f, separators=(",", ":"), sort_keys=True, allow_nan=False)
            f.write("\n")
            f.flush()
            os.fsync(f.fileno())
        os.replace(temp, path)
    finally:
        if os.path.exists(temp):
            os.unlink(temp)


def save_policy(path: Path, policy: QPolicy) -> None:
    atomic_json(path, {
        "schema": SCHEMA, "ruleset": RULESET, "algorithm": "tabular-q-v1",
        "episodes": policy.episodes, "seed": policy.seed,
        "table": [[list(key), values] for key, values in sorted(policy.table.items())],
    })


def load_policy(path: Path) -> QPolicy:
    with Path(path).open("rb") as f:
        raw = f.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("checkpoint exceeds size limit")
    data = json.loads(raw)
    if (not isinstance(data, dict) or data.get("schema") != SCHEMA
            or data.get("ruleset") != RULESET or data.get("algorithm") != "tabular-q-v1"):
        raise ValueError("incompatible checkpoint")
    episodes, seed, rows = data.get("episodes"), data.get("seed"), data.get("table")
    if (type(episodes) is not int or episodes < 0 or type(seed) is not int
            or not isinstance(rows, list) or len(rows) > math.prod(STATE_LIMITS)):
        raise ValueError("invalid checkpoint metadata")
    table = {}
    for row in rows:
        if not isinstance(row, list) or len(row) != 2:
            raise ValueError("invalid checkpoint row")
        key, values = row
        if (not isinstance(key, list) or len(key) != len(STATE_LIMITS)
                or any(type(v) is not int or not 0 <= v < limit
                       for v, limit in zip(key, STATE_LIMITS))):
            raise ValueError("invalid state key")
        state = tuple(key)
        if (state in table or not isinstance(values, list) or len(values) != ACTION_COUNT
                or any(type(v) not in (int, float) or not -1 <= v <= 1 for v in values)):
            raise ValueError("invalid Q values")
        table[state] = [float(v) for v in values]
    return QPolicy(table, episodes, seed)
