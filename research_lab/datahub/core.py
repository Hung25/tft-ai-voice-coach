"""Local factual dataset audits. Never fetch URLs or persist original source rows."""
from collections import Counter, defaultdict
import csv
from datetime import datetime
import hashlib
import json
import math
from pathlib import Path
import re

MAX_BYTES = 512 * 1024**2
MAX_ROWS = 500_000
MAX_COLS = 12_000
WIDE_NAME = re.compile(r"(na1|kr|euw1|oc1)_(challengers|grandmasters|masters)_(\d+\.\d+\.\d+\.\d+)(?:_(\d{4}-\d{2}-\d{2}))?_matches\.csv\Z")
MATCH_ID = re.compile(r"[A-Za-z0-9_-]{1,128}\Z")
TRAIT = re.compile(r"Set\d+_[A-Za-z0-9_]{1,128}\Z", re.I)
UNIT = re.compile(r"TFT\d+_[A-Za-z0-9_]{1,128}\Z", re.I)
ITEM = re.compile(r"TFT\d+_[A-Za-z0-9_]{1,128}_item\d+\Z", re.I)
FEATURES = ("units", "upgraded", "items", "active_traits", "augments")


def path_check(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= MAX_BYTES:
        raise ValueError("Expected a non-empty local regular file ≤512 MiB")
    return path


def digest(path):
    path = path_check(path)
    h = hashlib.sha256()
    size = 0
    with path.open("rb") as stream:
        for part in iter(lambda: stream.read(1024*1024), b""):
            size += len(part)
            if size > MAX_BYTES:
                raise ValueError("File exceeds configured limit")
            h.update(part)
    return h.hexdigest()


def rows(path, required):
    path = path_check(path)
    with path.open("r", encoding="utf-8-sig", newline="") as f:
        reader = csv.reader(f, strict=True)
        fields = next(reader, [])
        if (not fields or len(fields) > MAX_COLS or len(set(fields)) != len(fields)
                or not set(required).issubset(fields)):
            raise ValueError("CSV columns missing, duplicated or exceed limit")
        yield fields
        for n, row in enumerate(reader, 1):
            if n > MAX_ROWS or len(row) != len(fields):
                raise ValueError("CSV row limit or malformed row")
            yield row


def integer(s, lo, hi):
    if not isinstance(s, str) or len(s) > 24:
        raise ValueError("Invalid numeric value")
    number = float(s)
    if not math.isfinite(number) or not number.is_integer() or not lo <= number <= hi:
        raise ValueError("Invalid numeric value")
    return int(number)


def match_id(s):
    if not isinstance(s, str) or not MATCH_ID.fullmatch(s):
        raise ValueError("Malformed match ID")
    return s.upper()


def grouping(match_rows, outcomes):
    size = Counter()
    valid = set()
    for mid in match_rows:
        ranks = outcomes.get(mid, [])
        size[len(ranks)] += 1
        if len(ranks) == 8 and set(ranks) == set(range(1,9)):
            valid.add(mid)
    return valid, {str(k): v for k, v in sorted(size.items())}


def audit_riley(matches_csv, participants_csv):
    """Check complete lobbies, per-build coverage, terminal-level correlations."""
    iterator = rows(matches_csv, ("match_id", "game_datetime", "game_version", "tft_set_number"))
    columns = next(iterator)
    index = {k: columns.index(k) for k in ("match_id","game_datetime","game_version","tft_set_number")}
    matches = {}
    duplicate_matches = 0
    conflicts = set()
    for row in iterator:
        mid = match_id(row[index["match_id"]])
        date = datetime.fromisoformat(row[index["game_datetime"]].replace("Z","+00:00"))
        if date.tzinfo is None:
            raise ValueError("Timestamp must include timezone")
        version = row[index["game_version"]]
        if not version.strip() or len(version) > 256:
            raise ValueError("Invalid build")
        set_num = integer(row[index["tft_set_number"]],1,100)
        value = (date, version, set_num)
        if mid in matches:
            duplicate_matches += 1
            if matches[mid] != value:
                conflicts.add(mid)
        else:
            matches[mid] = value
    iterator = rows(participants_csv, ("match_id","puuid","placement","level"))
    columns = next(iterator)
    index = {k:columns.index(k) for k in ("match_id","puuid","placement","level")}
    out = defaultdict(list)
    seen = set()
    observed = []
    orphan = invalid = duplicates = records = 0
    for row in iterator:
        records += 1
        mid = match_id(row[index["match_id"]])
        if mid not in matches:
            orphan += 1
            continue
        player = row[index["puuid"]]
        if not player or len(player) > 256:
            invalid += 1
            conflicts.add(mid)
            continue
        # Identifiers used only transiently to detect duplicates; never returned.
        key = (mid, hashlib.sha256(player.encode()).digest())
        if key in seen:
            duplicates += 1
            conflicts.add(mid)
            continue
        seen.add(key)
        try:
            rank = integer(row[index["placement"]],1,8)
            level = integer(row[index["level"]],1,30)
        except ValueError:
            invalid += 1
            conflicts.add(mid)
            continue
        out[mid].append(rank)
        observed.append((mid,rank,level))
    valid, sizes = grouping(matches,out)
    valid -= conflicts
    per_build = defaultdict(Counter)
    for mid, (_,version,set_num) in matches.items():
        bucket = per_build[f"{set_num}:{version}"]
        bucket["matches"] += 1
        bucket["complete"] += int(mid in valid)
    by_level = defaultdict(Counter)
    by_set_level = defaultdict(lambda: defaultdict(Counter))
    by_set = defaultdict(Counter)
    for mid,(_,_,set_num) in matches.items():
        by_set[str(set_num)]["matches"] += 1
        by_set[str(set_num)]["complete"] += int(mid in valid)
    for mid,rank,level in observed:
        if mid in valid:
            by_level[str(level)]["n"] += 1
            by_level[str(level)]["top4"] += int(rank <= 4)
            by_level[str(level)]["rank_sum"] += rank
            sl=by_set_level[str(matches[mid][2])][str(level)]
            sl["n"]+=1;sl["top4"]+=int(rank<=4);sl["rank_sum"]+=rank
    dates = sorted(x[0] for x in matches.values())
    return {"kind":"riley-postgame-audit", "matches":len(matches), "rows":records,
            "complete_lobbies":len(valid),"excluded_lobbies":len(matches)-len(valid),
            "duplicate_matches":duplicate_matches,"duplicate_participants":duplicates,
            "orphan_rows":orphan,"invalid_rows":invalid,"lobby_sizes":sizes,
            "date_range":[dates[0].isoformat(),dates[-1].isoformat()] if dates else [],
            "builds":{k:dict(v) for k,v in per_build.items()}, "sets":{k:dict(v) for k,v in by_set.items()},
            "final_level":{k:{"n":v["n"],"top4_rate":round(v["top4"]/v["n"],6),
                              "mean_placement":round(v["rank_sum"]/v["n"],6)} for k,v in by_level.items()},
            "final_level_by_set":{set_num:{k:{"n":v["n"],"top4_rate":round(v["top4"]/v["n"],6),
              "mean_placement":round(v["rank_sum"]/v["n"],6)} for k,v in levels.items()}
              for set_num,levels in by_set_level.items()},
            "warning":"Final level and final rank are retrospective; association is not a causal or early-game predictor. Do not pool different sets for strategy."}


def wide_metadata(path):
    m = WIDE_NAME.fullmatch(Path(path).name)
    if not m:
        raise ValueError("Kaggle CSV filename must encode region, tier, exact build and optional date")
    region,tier,build,date = m.groups()
    if date:
        datetime.fromisoformat(date)
    return region,tier,build,date


def wide_columns(header):
    groups = {k:[] for k in ("unit","item","trait","augment")}
    for i,name in enumerate(header):
        if re.fullmatch(r"augment[0-2]",name,re.I):
            groups["augment"].append(i)
        elif ITEM.fullmatch(name):
            groups["item"].append(i)
        elif UNIT.fullmatch(name):
            groups["unit"].append(i)
        elif TRAIT.fullmatch(name):
            groups["trait"].append(i)
    return groups


def missing(value):
    return value.strip().lower() in {"","nan","null","none","<na>"}


def category_present(value):
    # Dataset authors use string IDs and sparse nulls. 0 is not automatically an item ID.
    return not missing(value) and value.strip() not in {"0","0.0"}


def extract_wide(row, groups):
    if not all(groups.values()):
        return None
    unit_tiers = [integer(row[i],0,4) for i in groups["unit"] if not missing(row[i])]
    traits = [integer(row[i],0,30) for i in groups["trait"] if not missing(row[i])]
    if not any(t>0 for t in unit_tiers):return None
    return (sum(t>0 for t in unit_tiers),sum(t>=2 for t in unit_tiers),
            sum(category_present(row[i]) for i in groups["item"]),
            sum(t>0 for t in traits),sum(category_present(row[i]) for i in groups["augment"]))


def scan_wide(paths):
    """Stream wide CSVs, dedupe overlap by normalized match ID and placement.

    Do not return any rows with ambiguous/incomplete lobbies to training.
    Two rows with same ID/placement but different exact raw content conflict.
    Region/tier filenames describe collection cohort, not every player's rank.
    """
    paths = list(paths)
    if not 1 <= len(paths) <= 100:
        raise ValueError("Provide 1–100 CSV files")
    lobbies = defaultdict(dict)
    match_build = {}
    conflict = set()
    files=[]
    duplicate=invalid=total=0
    for path in paths:
        region,tier,build,date=wide_metadata(path)
        iterator=rows(path,("match_id","placement"))
        header=next(iterator)
        groups=wide_columns(header)
        info={"file":Path(path).name,"region":region,"seed_tier":tier,"build":build,
              "file_date":date,"columns":len(header),"recognized":{k:len(v) for k,v in groups.items()},
              "unrecognized_columns":len(header)-2-sum(len(v) for v in groups.values()),
              "rows":0, "invalid":0}
        i_id,i_rank=header.index("match_id"),header.index("placement")
        # Header order changes across files. Hash canonical non-empty fields; do not preserve rows.
        order=sorted(range(len(header)),key=lambda i:header[i])
        for row in iterator:
            info["rows"]+=1;total+=1
            if total>MAX_ROWS:
                raise ValueError("Combined row limit reached")
            mid=None
            try:
                mid=match_id(row[i_id]);rank=integer(row[i_rank],1,8)
            except ValueError:
                invalid+=1;info["invalid"]+=1
                if mid is not None:conflict.add(mid)
                continue
            if mid in match_build and match_build[mid]!=build:
                conflict.add(mid)
            match_build.setdefault(mid,build)
            try:
                feats=extract_wide(row,groups)
            except ValueError:
                invalid+=1;info["invalid"]+=1;conflict.add(mid)
                continue
            signature=hashlib.sha256(json.dumps([(header[i],row[i]) for i in order
                if i!=i_id and not missing(row[i])],separators=(",",":")).encode()).digest()
            prior=lobbies[mid].get(rank)
            if prior:
                duplicate+=1
                if prior[1]!=signature or prior[0]!=feats:
                    conflict.add(mid)
            else:
                lobbies[mid][rank]=(feats,signature)
        files.append(info)
    accepted=[]
    per_build=defaultdict(Counter)
    for mid,build in match_build.items():
        bucket=per_build[build]
        bucket["unique_lobbies"]+=1
        records=lobbies[mid]
        if mid in conflict:
            bucket["conflict_lobbies"]+=1
        elif set(records)!=set(range(1,9)):
            bucket["incomplete_lobbies"]+=1
        else:
            bucket["complete_lobbies"]+=1
            if all(value[0] is not None for value in records.values()):
                bucket["feature_ready_lobbies"]+=1
                anon=hashlib.sha256(mid.encode()).hexdigest()
                for rank,(features,_) in sorted(records.items()):
                    accepted.append((anon,build,rank,features))
    report={"kind":"kaggle-postgame-audit","files":files,"rows":total,"invalid_rows":invalid,
            "duplicate_or_conflicting_rows":duplicate,"conflict_lobbies":len(conflict),
            "unique_lobbies":len(match_build),"builds":{k:dict(v) for k,v in per_build.items()},
            "eligible_rows":len(accepted),"warning":"Blank fields treated as sparse absence only with verified encoding. Terminal summaries cannot supervise action timing."}
    return report,accepted


def audit_video(paths):
    from research_lab.video.engine import load_json, validate_report, values
    paths=list(paths)
    if not 1<=len(paths)<=500:raise ValueError("Provide 1–500 video reports")
    reports=[];seen=set()
    for p in paths:
        report=validate_report(load_json(p));video=report["video_sha256"]
        if video in seen:
            raise ValueError("Duplicate source video; select one calibration per clip")
        seen.add(video)
        samples=report["samples"]
        counts=Counter()
        for j,row in enumerate(samples[1:],1):
            if row["confirmed"] and values(samples[j-1]) is not None and values(row) is not None:
                counts[row["label"]]+=1
        reports.append({"patch":report["patch"],"layout":report["layout"],
                        "duration_ms":report["duration_ms"],"samples":len(samples),
                        "complete_ocr":sum(values(row) is not None for row in samples),
                        "reviewed":sum(counts.values()),"label_counts":dict(counts)})
    return {"kind":"authorized-video-report-audit","videos":len(reports),"reports":reports,
            "warning":"A report cannot prove recording or training authorization; rights gate is separate."}


def authorize(manifest, paths, source):
    """Fail closed: private local rights attestation AND exact input hashes.

    A user attestation records a decision, not independent legal verification.
    Never infer that CC0 on a publisher page clears upstream rights.
    """
    manifest=path_check(manifest)
    if manifest.stat().st_mode & 0o077 or manifest.stat().st_size>1024*1024:
        raise ValueError("Rights manifest must be private and ≤1 MiB")
    data=json.loads(manifest.read_text(encoding="utf-8"))
    if (not isinstance(data,dict) or data.get("source")!=source
            or data.get("authorized_for_training") is not True
            or data.get("upstream_rights_reviewed") is not True
            or not isinstance(data.get("evidence"),str) or not 10<=len(data["evidence"].strip())<=2000
            or not isinstance(data.get("files"),dict)):
        raise ValueError("Training requires affirmative, documented source/upstream permission")
    paths=list(paths)
    if source=="kaggle-tft-matches" and data.get("sparse_encoding_verified") is not True:
        raise ValueError("Confirm sparse CSV encoding before learning")
    if len({Path(p).name for p in paths})!=len(paths):
        raise ValueError("Duplicate filenames")
    actual={Path(p).name:digest(p) for p in paths}
    if data["files"]!=actual:
        raise ValueError("Rights manifest does not match exact input hashes")
    return actual
