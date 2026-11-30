"""Server configuration: local state dir (off Drive) and projects.json (on Drive).

Environment overrides (used by tests and by the laptop):
  BINOCUCOM_STATE_DIR   local state dir (token, ledger, logs). Never on Drive.
  BINOCUCOM_PROJECTS    path to projects.json.
"""

from __future__ import annotations

import json
import os
import re
from dataclasses import dataclass
from pathlib import Path, PurePosixPath, PureWindowsPath

SERVER_DIR = Path(__file__).resolve().parent.parent
DEFAULT_PROJECTS_FILE = SERVER_DIR / "projects.json"

PROJECT_ID_RE = re.compile(r"^[a-z0-9_-]{1,32}$")
ALLOWED_USAGE = {None, "reference-only"}


class ConfigError(ValueError):
    """projects.json is missing or invalid."""


def default_state_dir() -> Path:
    local = os.environ.get("LOCALAPPDATA")
    if local:
        return Path(local) / "Binocucom"
    return Path.home() / ".local" / "share" / "Binocucom"


def state_dir() -> Path:
    override = os.environ.get("BINOCUCOM_STATE_DIR")
    return Path(override) if override else default_state_dir()


def projects_file() -> Path:
    override = os.environ.get("BINOCUCOM_PROJECTS")
    return Path(override) if override else DEFAULT_PROJECTS_FILE


@dataclass(frozen=True)
class Project:
    id: str
    name: str
    root: Path
    inbox: str
    builds: str | None
    default_usage: str | None

    @property
    def inbox_dir(self) -> Path:
        return self.root / self.inbox

    @property
    def builds_dir(self) -> Path | None:
        return self.root / self.builds if self.builds else None

    def is_mounted(self) -> bool:
        try:
            return self.root.is_dir()
        except OSError:
            return False


@dataclass(frozen=True)
class ServerConfig:
    public_url: str
    projects: tuple[Project, ...]

    def get(self, project_id: str) -> Project | None:
        for p in self.projects:
            if p.id == project_id:
                return p
        return None


def _relative_subpath(value: object, field: str, pid: str) -> str:
    if not isinstance(value, str) or not value.strip():
        raise ConfigError(f"project '{pid}': '{field}' must be a non-empty string")
    # Check both path rules on every OS. On Windows "/abs" is not "absolute" (no drive),
    # yet root / "/abs" jumps to the drive root, so reject any drive, root, or anchor.
    win, posix = PureWindowsPath(value), PurePosixPath(value.replace("\\", "/"))
    if (
        win.drive or win.root or win.anchor
        or posix.is_absolute()
        or ".." in win.parts or ".." in posix.parts
        or ":" in value
    ):
        raise ConfigError(f"project '{pid}': '{field}' must be a relative path inside root")
    return value


def load_config(path: Path | None = None) -> ServerConfig:
    path = path or projects_file()
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError as e:
        raise ConfigError(f"projects file not found: {path}") from e
    except json.JSONDecodeError as e:
        raise ConfigError(f"projects file is not valid JSON: {path}: {e}") from e

    if not isinstance(raw, dict) or not isinstance(raw.get("projects"), list):
        raise ConfigError("projects.json must be an object with a 'projects' list")

    public_url = raw.get("public_url", "")
    if not isinstance(public_url, str):
        raise ConfigError("'public_url' must be a string")

    seen: set[str] = set()
    projects: list[Project] = []
    for entry in raw["projects"]:
        if not isinstance(entry, dict):
            raise ConfigError("each project must be an object")
        pid = entry.get("id")
        if not isinstance(pid, str) or not PROJECT_ID_RE.match(pid):
            raise ConfigError(f"bad project id {pid!r} (use a-z, 0-9, '_' or '-', max 32)")
        if pid in seen:
            raise ConfigError(f"duplicate project id '{pid}'")
        seen.add(pid)

        name = entry.get("name") or pid
        root = entry.get("root")
        if not isinstance(root, str) or not root.strip():
            raise ConfigError(f"project '{pid}': 'root' is required")

        inbox = _relative_subpath(entry.get("inbox", "inbox"), "inbox", pid)
        builds = entry.get("builds")
        if builds is not None:
            builds = _relative_subpath(builds, "builds", pid)

        usage = entry.get("default_usage")
        if usage not in ALLOWED_USAGE:
            raise ConfigError(f"project '{pid}': default_usage must be null or 'reference-only'")

        projects.append(
            Project(
                id=pid,
                name=str(name),
                root=Path(root),
                inbox=inbox,
                builds=builds,
                default_usage=usage,
            )
        )

    return ServerConfig(public_url=public_url, projects=tuple(projects))
