"""Bounded, local SQLite audit, inference history, and experiment reports."""
import json
from pathlib import Path
import sqlite3
from threading import Lock
from time import time


class History:
    def __init__(self, path: Path):
        self._lock = Lock()
        self.db = sqlite3.connect(path, check_same_thread=False, timeout=5)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA synchronous=FULL")
        self.db.executescript("""
            CREATE TABLE IF NOT EXISTS events(
                id INTEGER PRIMARY KEY, timestamp REAL NOT NULL, event TEXT NOT NULL,
                message TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS experiments(
                job_id TEXT PRIMARY KEY, timestamp REAL NOT NULL, result TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS inferences(
                id INTEGER PRIMARY KEY, timestamp REAL NOT NULL, observation TEXT NOT NULL,
                result TEXT NOT NULL);
        """)
        self.db.commit()

    def event(self, event: str, message: str) -> None:
        with self._lock, self.db:
            self.db.execute("INSERT INTO events(timestamp,event,message) VALUES(?,?,?)",
                            (time(), event, message))
            self.db.execute("DELETE FROM events WHERE id NOT IN (SELECT id FROM events ORDER BY id DESC LIMIT 1000)")

    def inference(self, observation: dict, result: dict) -> None:
        with self._lock, self.db:
            self.db.execute("INSERT INTO inferences(timestamp,observation,result) VALUES(?,?,?)",
                            (time(), json.dumps(observation), json.dumps(result)))
            self.db.execute("DELETE FROM inferences WHERE id NOT IN (SELECT id FROM inferences ORDER BY id DESC LIMIT 1000)")

    def experiment(self, job_id: str, result: dict) -> None:
        with self._lock, self.db:
            self.db.execute("INSERT OR REPLACE INTO experiments(job_id,timestamp,result) VALUES(?,?,?)",
                            (job_id, time(), json.dumps(result)))
            self.db.execute("DELETE FROM experiments WHERE job_id NOT IN (SELECT job_id FROM experiments ORDER BY timestamp DESC LIMIT 200)")

    def logs(self, limit: int) -> list[dict]:
        with self._lock:
            return [{"timestamp": t, "event": e, "message": m}
                    for t, e, m in self.db.execute(
                        "SELECT timestamp,event,message FROM events ORDER BY id DESC LIMIT ?", (limit,))]

    def experiments(self, limit: int) -> list[dict]:
        with self._lock:
            return [{"job_id": j, "timestamp": t, **json.loads(r)}
                    for j, t, r in self.db.execute(
                        "SELECT job_id,timestamp,result FROM experiments ORDER BY timestamp DESC LIMIT ?", (limit,))]

    def inferences(self, limit: int) -> list[dict]:
        with self._lock:
            return [{"timestamp": t, "observation": json.loads(o), "result": json.loads(r)}
                    for t, o, r in self.db.execute(
                        "SELECT timestamp,observation,result FROM inferences ORDER BY id DESC LIMIT ?", (limit,))]

    def close(self):
        with self._lock:
            self.db.close()
