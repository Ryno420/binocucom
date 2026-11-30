"""APK listing and download from each project's build folder.

Rules (PLAN.md "Builds tab"): top-level .apk files only, newest 5 per project, skip files changed in
the last 30 s (Drive may still be writing them). A download is only served if its name is one the
listing rules produce, so a request can never reach another path.
"""

from __future__ import annotations

import hashlib
import re
import threading
import time
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

from .config import Project, ServerConfig

PER_PROJECT = 5
MIN_AGE_SECONDS = 30
_VERSION_RE = re.compile(r"(?:^|[-_ ])v?(\d+(?:\.\d+)+)", re.IGNORECASE)


@dataclass(frozen=True)
class Apk:
    project: Project
    path: Path
    size: int
    mtime_ns: int


def version_from_name(filename: str) -> str | None:
    m = _VERSION_RE.search(filename.removesuffix(".apk"))
    return m.group(1) if m else None


class HashCache:
    """SHA-256 by (path, size, mtime). Filled when a file is first downloaded; listing never hashes,
    because reading hundreds of MB from Drive would stall the list."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._hashes: dict[tuple[str, int, int], str] = {}

    def get(self, apk: Apk) -> str | None:
        with self._lock:
            return self._hashes.get((str(apk.path), apk.size, apk.mtime_ns))

    def compute(self, apk: Apk) -> str | None:
        cached = self.get(apk)
        if cached:
            return cached
        digest = hashlib.sha256()
        try:
            with open(apk.path, "rb") as f:
                while chunk := f.read(1024 * 1024):
                    digest.update(chunk)
            stat = apk.path.stat()
        except OSError:
            return None
        if (stat.st_size, stat.st_mtime_ns) != (apk.size, apk.mtime_ns):
            return None  # changed while we read it
        value = digest.hexdigest()
        with self._lock:
            self._hashes[(str(apk.path), apk.size, apk.mtime_ns)] = value
        return value


def eligible(project: Project, now: float | None = None) -> list[Apk]:
    """The project's offered APKs, newest first. Empty if it has none or isn't mounted."""
    folder = project.builds_dir
    if folder is None:
        return []
    now = time.time() if now is None else now
    found: list[Apk] = []
    try:
        for entry in folder.iterdir():
            if entry.suffix.lower() != ".apk" or not entry.is_file():
                continue
            stat = entry.stat()
            if now - stat.st_mtime < MIN_AGE_SECONDS or stat.st_size == 0:
                continue
            found.append(Apk(project, entry, stat.st_size, stat.st_mtime_ns))
    except OSError:
        return []
    found.sort(key=lambda a: (a.mtime_ns, a.path.name), reverse=True)
    return found[:PER_PROJECT]


def listing(config: ServerConfig, hashes: HashCache, now: float | None = None) -> list[dict]:
    apks = [a for p in config.projects for a in eligible(p, now)]
    apks.sort(key=lambda a: a.mtime_ns, reverse=True)
    return [
        {
            "project": a.project.id,
            "project_name": a.project.name,
            "filename": a.path.name,
            "version": version_from_name(a.path.name),
            "size": a.size,
            "modified": datetime.fromtimestamp(a.mtime_ns / 1e9, timezone.utc).isoformat(timespec="seconds"),
            "sha256": hashes.get(a),
        }
        for a in apks
    ]


def find(project: Project, filename: str, now: float | None = None) -> Apk | None:
    return next((a for a in eligible(project, now) if a.path.name == filename), None)
