from __future__ import annotations

from pathlib import Path

import pytest

from binocucom.config import DEFAULT_PROJECTS_FILE, ConfigError, load_config

from .conftest import write_projects


def cfg(tmp_path: Path, projects: list[dict]):
    return load_config(write_projects(tmp_path / "p.json", projects))


def test_defaults(tmp_path):
    c = cfg(tmp_path, [{"id": "a", "root": str(tmp_path)}])
    p = c.get("a")
    assert p.name == "a"
    assert p.inbox == "inbox"
    assert p.inbox_dir == tmp_path / "inbox"
    assert p.builds_dir is None
    assert c.get("zzz") is None


@pytest.mark.parametrize("bad_id", ["", "UPPER", "has space", "../x", "a" * 33, 5, None])
def test_bad_ids(tmp_path, bad_id):
    with pytest.raises(ConfigError):
        cfg(tmp_path, [{"id": bad_id, "root": str(tmp_path)}])


def test_duplicate_id(tmp_path):
    with pytest.raises(ConfigError, match="duplicate"):
        cfg(tmp_path, [{"id": "a", "root": "x"}, {"id": "a", "root": "y"}])


@pytest.mark.parametrize(
    "inbox",
    ["..", "../escape", "a/../../b", "..\\escape", "/abs", "\\abs", "C:\\abs", "C:rel",
     "\\\\server\\share", "", "   "],
)
def test_inbox_must_stay_inside_root(tmp_path, inbox):
    with pytest.raises(ConfigError):
        cfg(tmp_path, [{"id": "a", "root": str(tmp_path), "inbox": inbox}])


def test_builds_must_stay_inside_root(tmp_path):
    with pytest.raises(ConfigError):
        cfg(tmp_path, [{"id": "a", "root": str(tmp_path), "builds": "../other"}])


def test_bad_usage(tmp_path):
    with pytest.raises(ConfigError):
        cfg(tmp_path, [{"id": "a", "root": "x", "default_usage": "anything-goes"}])


def test_missing_root(tmp_path):
    with pytest.raises(ConfigError):
        cfg(tmp_path, [{"id": "a"}])


def test_missing_and_broken_file(tmp_path):
    with pytest.raises(ConfigError, match="not found"):
        load_config(tmp_path / "nope.json")
    (tmp_path / "bad.json").write_text("{not json", encoding="utf-8")
    with pytest.raises(ConfigError, match="valid JSON"):
        load_config(tmp_path / "bad.json")


EXAMPLE_PROJECTS_FILE = DEFAULT_PROJECTS_FILE.with_name("projects.example.json")


@pytest.mark.skipif(not EXAMPLE_PROJECTS_FILE.exists(), reason="only in the published repo")
def test_example_projects_json_is_valid():
    c = load_config(EXAMPLE_PROJECTS_FILE)
    assert c.projects and c.public_url.startswith("https://")


@pytest.mark.skipif(not DEFAULT_PROJECTS_FILE.exists(), reason="no local projects.json (public checkout)")
def test_real_projects_json_is_valid():
    c = load_config(DEFAULT_PROJECTS_FILE)
    assert {p.id for p in c.projects} == {"parzp", "deadfit", "shinobi", "cavedweller", "general"}
    assert c.get("deadfit").default_usage == "reference-only"
    assert c.public_url.startswith("https://")
