"""Single-writer training supervisor, immutable inference snapshots and durable jobs."""
from copy import deepcopy
import fcntl
import json
from pathlib import Path
from random import Random
import re
from threading import BoundedSemaphore, Condition, RLock, Thread
from time import monotonic, perf_counter, time
from uuid import uuid4

from research_lab import RULESET
from research_lab.checkpoint import atomic_json, load_policy, save_policy
from research_lab.experiment import BASELINES, _benchmark_game, _metrics, train_episode
from research_lab.policy import QPolicy
from . import API_VERSION
from .config import Config
from .inference import ResearchState, decide
from .resources import Resources
from .storage import History

ACTIVE = {"running", "pausing", "paused", "stopping"}
VERSION_PATTERN = re.compile(r"q-[0-9]+-[a-f0-9]{32}\Z")
MAX_SNAPSHOTS = 64


class Conflict(Exception):
    pass


class Busy(Exception):
    pass


class ResearchWorker:
    def __init__(self, config: Config):
        self.config = config
        self.root = config.data_dir
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        self._file_lock = (self.root / "worker.lock").open("a")
        try:
            fcntl.flock(self._file_lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as exc:
            self._file_lock.close()
            raise RuntimeError("another server already owns this data directory") from exc
        try:
            self.model_path = self.root / "policy.json"
            self.job_path = self.root / "job.json"
            self.active_path = self.root / "active.json"
            self.versions = self.root / "versions"
            self.versions.mkdir(exist_ok=True)
            self.cv = Condition(RLock())
            self.policy = load_policy(self.model_path) if self.model_path.exists() else QPolicy()
            if not self.model_path.exists():
                save_policy(self.model_path, self.policy)
            self.published = deepcopy(self.policy)
            self.progress = self.policy.episodes
            self.active_id = "latest"
            self.selected: QPolicy | None = None
            if self.active_path.exists():
                active = json.loads(self.active_path.read_text())["id"]
                if active != "latest":
                    self.selected = load_policy(self._version_path(active))
                    self.active_id = active
            self.history = History(self.root / "history.sqlite3")
            self.resources = Resources(self.root)
            self.job = json.loads(self.job_path.read_text()) if self.job_path.exists() else {
                "id": None, "state": "idle", "start_episodes": self.progress, "target_episodes": self.progress,
            }
            if self.job["state"] == "pausing":
                self.job["state"] = "paused"
            elif self.job["state"] == "stopping":
                self.job["state"] = "stopped"
            atomic_json(self.job_path, self.job)
            self.phase = self.job["state"]
            self.closed = False
            self.inference_count = 0
            self.inference_busy = 0
            self.inference_ms = None
            self.busy_until = 0.0
            self.last_pressure_check = -1.0
            self.pressure = None
            self.inference_slots = BoundedSemaphore(config.max_inference)
            self.thread = Thread(target=self._loop, daemon=True, name="research-trainer")
            self.history.event("server", "Backend started; checkpoint restored")
            self.thread.start()
        except BaseException:
            if hasattr(self, "history"):
                self.history.close()
            self._file_lock.close()
            raise

    def _version_path(self, model_id: str) -> Path:
        if not isinstance(model_id, str) or not VERSION_PATTERN.fullmatch(model_id):
            raise ValueError("invalid model ID")
        return self.versions / (model_id + ".json")

    def _job_state(self, state: str) -> None:
        # Caller holds cv; persist control intent before acknowledging.
        updated = {**self.job, "state": state, "updated_at": time()}
        atomic_json(self.job_path, updated)
        self.job = updated
        self.phase = state
        self.history.event("training", state)
        self.cv.notify_all()

    def start(self, episodes: int, evaluation_seed: int) -> dict:
        with self.cv:
            if self.job["state"] in ACTIVE:
                raise Conflict("a training job is already active")
            if self.closed:
                raise Conflict("server is shutting down")
            job = {
                "id": uuid4().hex, "state": "running", "start_episodes": self.progress,
                "target_episodes": self.progress + episodes, "evaluation_seed": evaluation_seed,
                "created_at": time(), "updated_at": time(),
            }
            atomic_json(self.job_path, job)
            self.job = job
            self.phase = "running"
            self.history.event("training", "Job started")
            self.cv.notify_all()
            return self._training_status()

    def control(self, action: str) -> dict:
        with self.cv:
            current = self.job["state"]
            if action == "pause" and current == "running":
                self._job_state("pausing")
            elif action == "resume" and current == "paused":
                self._job_state("running")
            elif action == "stop" and current in {"running", "paused", "pausing"}:
                self._job_state("stopping")
            elif (action == "pause" and current in {"paused", "pausing"}) or (
                action == "resume" and current == "running") or (
                action == "stop" and current in {"stopping", "stopped"}):
                pass  # Idempotent control retries.
            else:
                raise Conflict("control is not valid in current state")
            return self._training_status()

    def _checkpoint(self):
        if self.policy.episodes == self.published.episodes:
            return
        save_policy(self.model_path, self.policy)
        snapshot = deepcopy(self.policy)
        with self.cv:
            self.published = snapshot

    def _get_pressure(self):
        timestamp = monotonic()
        if timestamp - self.last_pressure_check >= 1 or self.last_pressure_check < 0:
            self.last_pressure_check = timestamp
            _, free = self.resources.memory()
            temp = self.resources.temperature()
            self.pressure = (
                "low-memory" if free is not None and free < self.config.min_free_ram_mb else
                "high-temperature" if temp is not None and temp >= self.config.max_temp_c else None
            )
        return self.pressure

    def _permit(self, phase: str) -> bool:
        with self.cv:
            while not self.closed and self.job["state"] == "running":
                pressure = self._get_pressure()
                if self.inference_busy or monotonic() < self.busy_until:
                    self.phase = "waiting_inference"
                elif pressure:
                    self.phase = pressure
                else:
                    self.phase = phase
                    return True
                self.cv.wait(timeout=0.15)
            return False

    def _evaluate(self, job: dict) -> dict | None:
        results = {}
        for name, selector in {"learned": self.policy.choose, **BASELINES}.items():
            ranks = []
            for i in range(self.config.evaluation_games):
                if not self._permit("evaluating"):
                    return None
                ranks.append(_benchmark_game(selector, job["evaluation_seed"], i))
            results[name] = _metrics(ranks)
        return {
            "ruleset": RULESET, "training_episodes": self.policy.episodes,
            "training_seed": self.policy.seed, "evaluation_seed": job["evaluation_seed"],
            "opponents": {"heuristic": 4, "random": 3}, "results": results,
        }

    def _snapshot(self, model_id: str) -> None:
        path = self._version_path(model_id)
        save_policy(path, self.published)
        with self.cv:
            paths = sorted(self.versions.glob("q-*.json"), key=lambda p: p.stat().st_mtime)
            while len(paths) > MAX_SNAPSHOTS:
                victim = next((p for p in paths if p.stem not in {self.active_id, model_id}), None)
                if victim is None:
                    break
                victim.unlink()
                paths.remove(victim)

    def _loop(self):
        while True:
            try:
                with self.cv:
                    if self.closed:
                        break
                    state = self.job["state"]
                    job = self.job.copy()
                    if state not in {"running", "pausing", "stopping"}:
                        self.cv.wait()
                        continue
                if state in {"pausing", "stopping"}:
                    self._checkpoint()
                    with self.cv:
                        # Stop may supersede a pause while saving.
                        if self.job["state"] == "stopping":
                            self._job_state("stopped")
                        elif self.job["state"] == "pausing":
                            self._job_state("paused")
                    continue
                if self.policy.episodes < job["target_episodes"]:
                    if not self._permit("training"):
                        continue
                    train_episode(self.policy)
                    with self.cv:
                        self.progress = self.policy.episodes
                    if self.progress - self.published.episodes >= self.config.checkpoint_every:
                        self._checkpoint()
                    continue
                self._checkpoint()
                report = self._evaluate(job)
                if report is None:
                    continue
                version = f"q-{self.policy.episodes}-{job['id']}"
                self._snapshot(version)
                with self.cv:
                    if self.job["state"] == "running" and not self.closed:
                        self.history.experiment(job["id"], {**report, "model_id": version})
                        self._job_state("completed")
            except Exception as exc:
                with self.cv:
                    # Never include request contents, secrets or arbitrary paths in remote logs.
                    self.history.event("error", f"Worker failure: {type(exc).__name__}")
                    # Revert partial in-memory work to last durable snapshot.
                    self.policy = deepcopy(self.published)
                    self.progress = self.policy.episodes
                    try:
                        self._job_state("error")
                    except OSError:
                        self.job = {**self.job, "state": "error"}
                        self.phase = "error"
        try:
            self._checkpoint()
        except Exception as exc:
            self.history.event("error", f"Shutdown checkpoint failure: {type(exc).__name__}")

    def _training_status(self) -> dict:
        return {**self.job, "phase": self.phase, "episodes": self.progress,
                "checkpoint_episodes": self.published.episodes}

    def status(self) -> dict:
        with self.cv:
            active = self.selected if self.selected is not None else self.published
            result = {
                "api_version": API_VERSION, "ruleset": RULESET, "online": True,
                "model": {"id": self.active_id, "episodes": active.episodes,
                          "states": len(active.table), "algorithm": "tabular-q-v1"},
                "training": self._training_status(),
                "inference": {"count": self.inference_count, "last_ms": self.inference_ms,
                              "busy": self.inference_busy},
                "limits": {"training_workers": 1, "inference_slots": self.config.max_inference,
                           "min_free_ram_mb": self.config.min_free_ram_mb},
            }
        result["system"] = self.resources.snapshot()
        return result

    def infer(self, state: ResearchState, seed: int) -> dict:
        if not self.inference_slots.acquire(blocking=False):
            raise Busy("inference slots occupied")
        try:
            with self.cv:
                self.inference_busy += 1
                snapshot = self.selected if self.selected is not None else self.published
                model_id = self.active_id
            start = perf_counter()
            result = decide(snapshot, state, seed)
            result.update(model_id=model_id, inference_ms=round((perf_counter() - start) * 1000, 3))
            with self.cv:
                self.inference_count += 1
                self.inference_ms = result["inference_ms"]
            self.history.inference(state.model_dump(), result)
            return result
        finally:
            with self.cv:
                self.inference_busy -= 1
                self.busy_until = monotonic() + self.config.inference_grace_seconds
                self.cv.notify_all()
            self.inference_slots.release()

    def models(self) -> list[dict]:
        with self.cv:
            result = [{"id": "latest", "episodes": self.published.episodes,
                       "active": self.active_id == "latest"}]
            for path in sorted(self.versions.glob("q-*.json"), key=lambda p: p.stat().st_mtime, reverse=True):
                if VERSION_PATTERN.fullmatch(path.stem):
                    result.append({"id": path.stem, "episodes": int(path.stem.split("-")[1]),
                                   "active": path.stem == self.active_id})
            return result

    def activate(self, model_id: str) -> dict:
        with self.cv:
            selected = None if model_id == "latest" else load_policy(self._version_path(model_id))
            atomic_json(self.active_path, {"id": model_id})
            self.selected, self.active_id = selected, model_id
            self.history.event("model", f"Activated {model_id}")
            return {"id": model_id, "episodes": (selected or self.published).episodes}

    def close(self):
        with self.cv:
            self.closed = True
            self.cv.notify_all()
        self.thread.join()
        self.history.close()
        self._file_lock.close()
