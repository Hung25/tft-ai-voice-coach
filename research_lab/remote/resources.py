"""Portable, best-effort Linux/Termux metrics. Unknown is null, never fabricated."""
import os
from pathlib import Path
import shutil
from threading import Lock


class Resources:
    def __init__(self, directory: Path):
        self.directory = directory
        self._previous = None
        self._lock = Lock()

    def cpu(self) -> float | None:
        try:
            values = [int(x) for x in Path("/proc/stat").read_text().splitlines()[0].split()[1:9]]
            idle, total = values[3] + values[4], sum(values)
            with self._lock:
                previous = self._previous
                self._previous = (idle, total)
            if previous is not None and total > previous[1]:
                return round(100 * (1 - (idle - previous[0]) / (total - previous[1])), 1)
        except (OSError, IndexError, ValueError):
            pass
        return None

    @staticmethod
    def memory() -> tuple[int | None, int | None]:
        try:
            values = {}
            for line in Path("/proc/meminfo").read_text().splitlines():
                key, value = line.split(":", 1)
                values[key] = int(value.split()[0])
            return values["MemTotal"] // 1024, values["MemAvailable"] // 1024
        except (OSError, KeyError, IndexError, ValueError):
            return None, None

    @staticmethod
    def temperature() -> float | None:
        values = []
        for zone in Path("/sys/class/thermal").glob("thermal_zone*"):
            try:
                kind = (zone / "type").read_text().strip().lower()
                if not any(k in kind for k in ("cpu", "package", "soc", "x86_pkg")):
                    continue
                raw = float((zone / "temp").read_text())
                value = raw / 1000 if abs(raw) >= 1000 else raw
                if 0 <= value <= 150:
                    values.append(value)
            except (OSError, ValueError):
                continue
        return round(max(values), 1) if values else None

    def snapshot(self) -> dict:
        total, available = self.memory()
        disk = shutil.disk_usage(self.directory)
        return {
            "cpu_percent": self.cpu(), "cpu_threads": os.cpu_count(),
            "ram_total_mb": total, "ram_available_mb": available,
            "temperature_c": self.temperature(),
            "disk_total_mb": disk.total // 1048576, "disk_free_mb": disk.free // 1048576,
        }
