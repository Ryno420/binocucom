from __future__ import annotations

import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from binocucom.app import create_app
from binocucom.config import load_config


def write_projects(path: Path, projects: list[dict], public_url: str = "https://example.test") -> Path:
    path.write_text(json.dumps({"public_url": public_url, "projects": projects}), encoding="utf-8")
    return path


@pytest.fixture
def state(tmp_path: Path) -> Path:
    d = tmp_path / "state"
    d.mkdir()
    return d


@pytest.fixture
def roots(tmp_path: Path) -> dict[str, Path]:
    mounted = tmp_path / "mounted_project"
    mounted.mkdir()
    return {"mounted": mounted, "missing": tmp_path / "not_mounted_project"}


@pytest.fixture
def projects_path(tmp_path: Path, roots: dict[str, Path]) -> Path:
    return write_projects(
        tmp_path / "projects.json",
        [
            {"id": "alpha", "name": "Alpha", "root": str(roots["mounted"]), "builds": "apks"},
            {
                "id": "beta",
                "name": "Beta",
                "root": str(roots["missing"]),
                "default_usage": "reference-only",
            },
        ],
    )


@pytest.fixture
def client(projects_path: Path, state: Path) -> TestClient:
    app = create_app(load_config(projects_path), state)
    return TestClient(app)


@pytest.fixture
def token(client: TestClient) -> str:
    return client.app.state.tokens.current()


@pytest.fixture
def auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}
