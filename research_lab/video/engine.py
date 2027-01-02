"""Bounded CPU video analysis using local FFmpeg and Tesseract (no video downloads)."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess

from research_lab.checkpoint import atomic_json

FIELDS = {"hp": (0, 100), "gold": (0, 999), "level": (1, 10)}
LABELS = ("hold", "spend", "level_up", "reposition", "other")
EXTENSIONS = {".mp4", ".mkv", ".webm", ".mov"}
MAX_FILE = 2 * 1024**3
MAX_JSON = 4 * 1024**2
MAX_SAMPLES = 360
SHA = re.compile(r"[a-f0-9]{64}\Z")
TAG = re.compile(r"[a-zA-Z0-9_.-]{1,40}\Z")


def load_json(path):
    with Path(path).open("rb") as f:
        raw = f.read(MAX_JSON + 1)
    if len(raw) > MAX_JSON:
        raise ValueError("JSON too large")
    return json.loads(raw)


def file_digest(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file() or path.suffix.lower() not in EXTENSIONS:
        raise ValueError("only regular local MP4/MKV/WebM/MOV files")
    if not 0 < path.stat().st_size <= MAX_FILE:
        raise ValueError("video must be at most 2 GiB")
    digest = hashlib.sha256()
    total = 0
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            total += len(chunk)
            if total > MAX_FILE:
                raise ValueError("video too large")
            digest.update(chunk)
    return digest.hexdigest()


def load_calibration(path):
    cfg = load_json(path)
    if not isinstance(cfg, dict) or set(cfg) != {"patch", "layout", "regions"}:
        raise ValueError("invalid calibration")
    if any(not isinstance(cfg[k], str) or not TAG.fullmatch(cfg[k]) for k in ("patch", "layout")):
        raise ValueError("invalid patch/layout")
    regions = cfg["regions"]
    if not isinstance(regions, dict) or set(regions) != set(FIELDS):
        raise ValueError("exactly hp/gold/level regions required")
    for box in regions.values():
        if (not isinstance(box, list) or len(box) != 4
                or any(type(v) not in (float, int) or not math.isfinite(v) for v in box)):
            raise ValueError("invalid ROI")
        x, y, w, h = box
        if min(x, y) < 0 or min(w, h) <= 0 or x + w > 1 or y + h > 1:
            raise ValueError("ROI outside frame")
    return cfg


def run_tool(name, arguments, *, data=None, timeout=20):
    binary = shutil.which(name)
    if not binary:
        raise ValueError(f"missing {name}; see installation guide")
    # FFmpeg only accepts file/pipe protocols and known video demuxers below.
    # No shell or arbitrary user-specified command. Suppress decoder stderr.
    try:
        result = subprocess.run([binary, *arguments], input=data, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=timeout, check=True,
                                env={**os.environ, "OMP_THREAD_LIMIT": "1"})
    except (subprocess.SubprocessError, OSError) as exc:
        raise ValueError(f"{name} failed or timed out") from exc
    return result.stdout


def probe(path):
    raw = run_tool("ffprobe", ["-v", "error", "-max_alloc", "134217728",
                   "-protocol_whitelist", "file,pipe", "-format_whitelist", "mov,matroska,webm",
                   "-select_streams", "v:0", "-show_entries", "stream=width,height:format=duration",
                   "-of", "json", str(Path(path).absolute())])
    info = json.loads(raw)
    try:
        w, h = info["streams"][0]["width"], info["streams"][0]["height"]
        duration = float(info["format"]["duration"])
    except (KeyError, IndexError, TypeError, ValueError) as exc:
        raise ValueError("video metadata missing") from exc
    if not (type(w) is int and type(h) is int and 32 <= w <= 3840 and 32 <= h <= 2160
            and math.isfinite(duration) and 0 < duration <= 7200):
        raise ValueError("unsupported video dimensions/duration (4K, 2h max)")
    return w, h, duration


def parse_ocr(tsv, field, threshold=70):
    words = []
    for line in tsv.decode("utf-8", "replace").splitlines()[1:]:
        cells = line.split("\t")
        if len(cells) != 12 or not cells[11].strip():
            continue
        try:
            confidence = float(cells[10])
        except ValueError:
            continue
        words.append((cells[11].strip(), confidence))
    if len(words) != 1:
        return None
    value, confidence = words[0]
    if not re.fullmatch(r"[0-9]{1,3}", value) or not threshold <= confidence <= 100:
        return None
    number = int(value)
    low, high = FIELDS[field]
    if not low <= number <= high:
        return None
    return {"value": number, "confidence": round(confidence, 2)}


def read_field(path, timestamp, dims, box, field, threshold):
    w, h = dims
    x, y, bw, bh = box
    left, top = int(x*w), int(y*h)
    width, height = min(w-left, round(bw*w)), min(h-top, round(bh*h))
    if min(width, height) < 4:
        raise ValueError("ROI too small in pixels")
    # Crop in RGB (avoids 4:2:0 alignment rounding), then enlarge to bounded dimensions.
    scale = f"scale={min(768, max(64,width*3))}:{min(512,max(48,height*3))}"
    vf = f"format=rgb24,crop={width}:{height}:{left}:{top},{scale},format=gray"
    pgm = run_tool("ffmpeg", ["-v", "error", "-nostdin", "-max_alloc", "134217728",
                   "-protocol_whitelist", "file,pipe", "-format_whitelist", "mov,matroska,webm",
                   "-threads", "1", "-filter_threads", "1", "-noautorotate",
                   "-ss", f"{timestamp:.3f}", "-i", str(Path(path).absolute()), "-map", "0:v:0",
                   "-an", "-sn", "-dn", "-frames:v", "1", "-vf", vf,
                   "-f", "image2pipe", "-vcodec", "pgm", "pipe:1"])
    if not pgm:
        return None
    readings = []
    for psm in ("7", "8"):
        tsv = run_tool("tesseract", ["stdin", "stdout", "-l", "eng", "--psm", psm,
                       "-c", "tessedit_char_whitelist=0123456789", "tsv"], data=pgm)
        result = parse_ocr(tsv, field, threshold)
        if result is not None:
            readings.append(result)
    return agree(readings)


def agree(readings):
    if not readings or len({r["value"] for r in readings}) != 1:
        return None
    return min(readings, key=lambda r: r["confidence"])


def values(row):
    fields = row["fields"]
    if any(fields[k] is None for k in FIELDS):
        return None
    return {k: fields[k]["value"] for k in FIELDS}


def hint(previous, current):
    if not previous or not current:
        return None
    if current["level"] > previous["level"]:
        return "level_up_observed"
    if current["gold"] < previous["gold"]:
        return "gold_decreased"
    if current == previous:
        return "unchanged"
    return "state_changed"


def analyze(path, calibration, output, *, interval=5.0, max_samples=MAX_SAMPLES, threshold=70):
    if (not 1 <= interval <= 120 or type(max_samples) is not int or not 2 <= max_samples <= MAX_SAMPLES
            or type(threshold) is not int or not 50 <= threshold <= 100):
        raise ValueError("invalid sampling limits")
    path, output = Path(path), Path(output)
    if output.exists():
        raise ValueError("report already exists")
    digest = file_digest(path)
    cfg = load_calibration(calibration)
    w, h, duration = probe(path)
    # Adaptive interval covers the whole clip within a fixed sample cap.
    interval = max(float(interval), duration / max_samples)
    rows = []
    for i in range(min(max_samples, math.ceil(duration / interval))):
        timestamp = i * interval
        fields = {field: read_field(path, timestamp, (w, h), box, field, threshold)
                  for field, box in cfg["regions"].items()}
        row = {"timestamp_ms": round(timestamp * 1000), "fields": fields,
               "hint": None, "label": None, "confirmed": False}
        row["hint"] = hint(values(rows[-1]) if rows else None, values(row))
        rows.append(row)
    # Detect replacement or edits while analyzing; do not commit stale observations.
    if file_digest(path) != digest:
        raise ValueError("video changed during analysis")
    report = {"schema": 1, "video_sha256": digest, "source_name": path.name[:180], "patch": cfg["patch"], "layout": cfg["layout"],
              "calibration_sha256": hashlib.sha256(json.dumps(cfg, sort_keys=True).encode()).hexdigest(),
              "duration_ms": round(duration * 1000), "min_confidence": threshold, "samples": rows}
    atomic_json(output, report)
    return report


def validate_report(data):
    if (not isinstance(data, dict) or type(data.get("schema")) is not int or data["schema"] != 1
            or not isinstance(data.get("video_sha256"), str) or not SHA.fullmatch(data["video_sha256"])
            or any(not isinstance(data.get(k), str) or not TAG.fullmatch(data[k]) for k in ("patch", "layout"))
            or type(data.get("min_confidence")) is not int or not 50 <= data["min_confidence"] <= 100
            or type(data.get("duration_ms")) is not int or not 1 <= data["duration_ms"] <= 7200000):
        raise ValueError("invalid video report")
    rows = data.get("samples")
    if not isinstance(rows, list) or not 1 <= len(rows) <= MAX_SAMPLES:
        raise ValueError("invalid samples")
    previous = -1
    for row in rows:
        if (not isinstance(row, dict) or type(row.get("timestamp_ms")) is not int
                or not previous < row["timestamp_ms"] <= data["duration_ms"]
                or type(row.get("confirmed")) is not bool
                or row.get("label") not in (None, *LABELS)
                or (row["confirmed"] and row.get("label") is None)):
            raise ValueError("invalid sample")
        previous = row["timestamp_ms"]
        fields = row.get("fields")
        if not isinstance(fields, dict) or set(fields) != set(FIELDS):
            raise ValueError("invalid fields")
        for name, field in fields.items():
            if field is None:
                continue
            low, high = FIELDS[name]
            if (not isinstance(field, dict) or type(field.get("value")) is not int
                    or not low <= field["value"] <= high
                    or type(field.get("confidence")) not in (int, float)
                    or not data["min_confidence"] <= field["confidence"] <= 100):
                raise ValueError("invalid OCR reading")
    return data


def review(path, timestamp_ms, label):
    if label not in LABELS:
        raise ValueError("unknown label")
    data = validate_report(load_json(path))
    for i, row in enumerate(data["samples"]):
        if row["timestamp_ms"] == timestamp_ms and i:
            if values(data["samples"][i-1]) is None or values(row) is None:
                raise ValueError("cannot confirm an interval with missing OCR values")
            row["label"], row["confirmed"] = label, True
            atomic_json(Path(path), data)
            return
    raise ValueError("no reviewable interval at that timestamp")
