from __future__ import annotations

import hashlib
import os
import time
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from binocucom.app import create_app
from binocucom.builds import version_from_name
from binocucom.config import load_config

from .conftest import write_projects


def apk(path: Path, age: float = 3600, content: bytes = b"PK apk") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(content)
    t = time.time() - age
    os.utime(path, (t, t))
    return path


@pytest.fixture
def env(tmp_path):
    a, b = tmp_path / "a", tmp_path / "b"
    cfg = load_config(write_projects(tmp_path / "p.json", [
        {"id": "a", "name": "Alpha", "root": str(a), "builds": "apks"},
        {"id": "b", "name": "Beta", "root": str(b)},
        {"id": "gone", "name": "Gone", "root": str(tmp_path / "gone"), "builds": "apks"},
    ]))
    a.mkdir()
    b.mkdir()
    for i in range(7):
        apk(a / "apks" / f"App-0.{i}-debug.apk", age=1000 - i)
    apk(a / "apks" / "App-0.9-fresh.apk", age=5)           # still being written
    apk(a / "apks" / "Old debug APKs" / "App-0.0.1.apk")   # subfolder
    apk(a / "apks" / "App.aab")
    apk(a / "apks" / "empty.apk", content=b"")
    apk(a / "secret.apk")                                  # outside the build folder
    apk(b / "builds" / "b.apk")                            # project without 'builds'
    app = create_app(cfg, tmp_path / "state")
    client = TestClient(app)
    return client, {"Authorization": f"Bearer {app.state.tokens.current()}"}, a


def test_listing_rules(env):
    client, auth, _ = env
    items = client.get("/builds", headers=auth).json()["builds"]
    assert [x["filename"] for x in items] == [f"App-0.{i}-debug.apk" for i in (6, 5, 4, 3, 2)]
    first = items[0]
    assert first["project"] == "a" and first["project_name"] == "Alpha"
    assert first["version"] == "0.6" and first["size"] == 6 and first["sha256"] is None
    assert first["modified"].endswith("+00:00")


def test_download_then_hash_is_cached(env):
    client, auth, a = env
    r = client.get("/builds/a/App-0.6-debug.apk", headers=auth)
    assert r.status_code == 200 and r.content == b"PK apk"
    assert r.headers["content-type"] == "application/vnd.android.package-archive"
    assert int(r.headers["content-length"]) == 6
    items = client.get("/builds", headers=auth).json()["builds"]
    assert items[0]["sha256"] == hashlib.sha256(b"PK apk").hexdigest()
    assert items[1]["sha256"] is None

    apk(a / "apks" / "App-0.6-debug.apk", age=999 - 5, content=b"PK rebuilt")
    items = client.get("/builds", headers=auth).json()["builds"]
    rebuilt = next(x for x in items if x["filename"] == "App-0.6-debug.apk")
    assert rebuilt["sha256"] is None  # changed file, old hash dropped


@pytest.mark.parametrize("path", [
    "/builds/a/App-0.0-debug.apk",          # older than the newest five
    "/builds/a/App-0.9-fresh.apk",
    "/builds/a/empty.apk",
    "/builds/a/App.aab",
    "/builds/a/..%2Fsecret.apk",
    "/builds/a/%2E%2E%5Csecret.apk",
    "/builds/a/Old%20debug%20APKs%2FApp-0.0.1.apk",
    "/builds/a/C:%5Cwindows%5Cwin.ini",
    "/builds/b/b.apk",
    "/builds/nope/x.apk",
])
def test_only_listed_files_download(env, path):
    client, auth, _ = env
    assert client.get(path, headers=auth).status_code == 404


def test_unmounted_project_is_503(env):
    client, auth, _ = env
    assert client.get("/builds/gone/x.apk", headers=auth).status_code == 503


def test_builds_need_a_token(env):
    client, _, _ = env
    assert client.get("/builds").status_code == 401
    assert client.get("/builds/a/App-0.6-debug.apk").status_code == 401


@pytest.mark.parametrize("name,version", [
    ("ParzP-0.33-debug.apk", "0.33"),
    ("DeadFit_v9.55_debug.apk", "9.55"),
    ("DeadFit_itch_demo.apk", None),
    ("app-debug.apk", None),
    ("Game v1.2.3.apk", "1.2.3"),
])
def test_version_from_name(name, version):
    assert version_from_name(name) == version
