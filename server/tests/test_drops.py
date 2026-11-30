from __future__ import annotations

import json
import shutil
import uuid
from datetime import datetime, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

import binocucom.app as app_module
import binocucom.drops as drops
from binocucom.app import create_app
from binocucom.config import load_config
from binocucom.ledger import Ledger

from .conftest import write_projects

CREATED = "2026-11-28T20:15:00-05:00"
PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 100


@pytest.fixture
def env(tmp_path: Path):
    roots = {"main": tmp_path / "main", "ref": tmp_path / "ref", "gone": tmp_path / "gone"}
    roots["main"].mkdir()
    roots["ref"].mkdir()
    cfg_path = write_projects(
        tmp_path / "projects.json",
        [
            {"id": "main", "name": "Main", "root": str(roots["main"])},
            {"id": "ref", "name": "Ref", "root": str(roots["ref"]), "inbox": "sub/inbox",
             "default_usage": "reference-only"},
            {"id": "gone", "name": "Gone", "root": str(roots["gone"])},
        ],
    )
    state = tmp_path / "state"
    app = create_app(load_config(cfg_path), state)
    client = TestClient(app)
    auth = {"Authorization": f"Bearer {app.state.tokens.current()}"}
    return {"client": client, "auth": auth, "roots": roots, "state": state, "cfg": cfg_path, "app": app}


def meta(**over) -> dict:
    m = {
        "client_drop_id": str(uuid.uuid4()),
        "project": "main",
        "created": CREATED,
        "type": "bug",
        "tags": ["bug", "ui"],
        "text": "Mini-player bar clips near the bezel",
    }
    m.update(over)
    return m


def post(env, m: dict, files: list | None = None, headers: dict | None = None):
    return env["client"].post(
        "/drops",
        headers=headers if headers is not None else env["auth"],
        data={"meta": json.dumps(m)},
        files=files,
    )


def inbox(env, project="main") -> Path:
    return env["roots"][project] / ("sub/inbox" if project == "ref" else "inbox")


def listing(d: Path) -> list[str]:
    return sorted(p.name for p in d.iterdir() if p.is_file()) if d.exists() else []


def frontmatter(md: Path) -> dict[str, str]:
    lines = md.read_text(encoding="utf-8").split("\n")
    assert lines[0] == "---"
    end = lines.index("---", 1)
    return dict(line.split(": ", 1) for line in lines[1:end])


# --- happy paths -------------------------------------------------------------------------------

def test_text_drop_writes_one_md(env):
    m = meta()
    r = post(env, m)
    assert r.status_code == 201, r.text
    body = r.json()
    id4 = m["client_drop_id"].replace("-", "")[:4]
    assert body["file"] == f"2026-11-28_201500_mini-player-bar-clips-near-the-bezel_{id4}.md"
    assert body["attachments"] == []

    d = inbox(env)
    assert listing(d) == [".gdignore", body["file"]]
    assert listing(d / ".staging") == []
    fm = frontmatter(d / body["file"])
    assert fm["id"] == m["client_drop_id"]
    assert fm["created"] == "2026-11-28T20:15:00-05:00"
    assert fm["project"] == "main"
    assert fm["type"] == "bug"
    assert json.loads(fm["tags"]) == ["bug", "ui"]
    assert "usage" not in fm and "attachments" not in fm
    assert (d / body["file"]).read_text(encoding="utf-8").endswith("\n\nMini-player bar clips near the bezel\n")


def test_attachments_written_with_shared_base_name(env):
    m = meta(text="", project="ref")
    r = post(env, m, files=[("files", ("Screenshot_2026.PNG", PNG, "image/png")),
                            ("files", ("notes.pdf", b"%PDF-1.7 x", "application/pdf"))])
    assert r.status_code == 201, r.text
    body = r.json()
    base = body["file"][:-3]
    assert "screenshot-2026" in base  # slug from the file name when there's no text
    assert body["attachments"] == [f"{base}.png", f"{base}_2.pdf"]

    d = inbox(env, "ref")
    assert (d / f"{base}.png").read_bytes() == PNG
    assert (d / f"{base}_2.pdf").read_bytes() == b"%PDF-1.7 x"
    fm = frontmatter(d / body["file"])
    assert json.loads(fm["attachments"]) == body["attachments"]
    assert json.loads(fm["original_names"]) == ["Screenshot_2026.PNG", "notes.pdf"]
    assert fm["usage"] == "reference-only"
    assert (d / ".gdignore").exists()
    assert listing(d / ".staging") == []


def test_hostile_text_and_names_stay_inside_frontmatter(env):
    nasty = 'evil"\n---\nproject: hacked\x00'
    r = post(env, meta(text="line1\r\nline2\x00", tags=[]),
             files=[("files", (nasty + ".png", PNG, "image/png"))])
    assert r.status_code == 201, r.text
    md = inbox(env) / r.json()["file"]
    fm = frontmatter(md)
    assert fm["project"] == "main"
    assert len(json.loads(fm["original_names"])) == 1  # httpx percent-encodes it on the way
    assert md.read_text(encoding="utf-8").endswith("\n\nline1\nline2\n")


def test_render_escapes_raw_hostile_names():
    # A client that sends the name raw: it must stay one JSON-escaped line.
    nasty = 'evil"\n---\nproject: hacked\x00.png'
    m = drops.parse_meta(json.dumps(meta(text="")))
    project = drops.Project(id="main", name="Main", root=Path("."), inbox="inbox", builds=None,
                            default_usage=None)
    text = drops.render_markdown(m, project.id, None, "2026-11-29T00:00:00+00:00", ["a.png"], [nasty])
    lines = text.split("\n")
    end = lines.index("---", 1)
    fm = dict(line.split(": ", 1) for line in lines[1:end])
    assert fm["project"] == "main"
    assert json.loads(fm["original_names"]) == [nasty]


# --- idempotency -------------------------------------------------------------------------------

def test_repeat_returns_original_and_writes_nothing(env):
    m = meta()
    first = post(env, m, files=[("files", ("a.png", PNG, "image/png"))])
    assert first.status_code == 201
    before = listing(inbox(env))

    again = post(env, m, files=[("files", ("a.png", PNG, "image/png"))])
    assert again.status_code == 200
    assert again.json() == first.json()
    assert listing(inbox(env)) == before


def test_repeat_after_agent_moved_files_to_done(env):
    m = meta()
    first = post(env, m).json()
    d = inbox(env)
    (d / "done").mkdir()
    shutil.move(d / first["file"], d / "done" / first["file"])

    again = post(env, m)
    assert again.status_code == 200
    assert listing(d) == [".gdignore"]  # nothing recreated


def test_ledger_survives_restart(env):
    m = meta()
    first = post(env, m).json()
    app2 = create_app(load_config(env["cfg"]), env["state"])
    c2 = TestClient(app2)
    again = c2.post("/drops", headers=env["auth"], data={"meta": json.dumps(m)})
    assert again.status_code == 200 and again.json() == first


# --- naming ------------------------------------------------------------------------------------

def test_same_name_gets_a_suffix_including_names_in_done(env):
    # Two different drops that would get the same name: same time, text and first 4 id chars.
    a = meta(client_drop_id="abcd0000-0000-4000-8000-000000000001")
    b = meta(client_drop_id="abcd0000-0000-4000-8000-000000000002")
    c = meta(client_drop_id="abcd0000-0000-4000-8000-000000000003")
    fa = post(env, a).json()["file"]
    d = inbox(env)
    (d / "done").mkdir()
    shutil.move(d / fa, d / "done" / fa)
    fb = post(env, b).json()["file"]
    fc = post(env, c).json()["file"]
    assert fb == fa.replace("_abcd.md", "_abcd-2.md")
    assert fc == fa.replace("_abcd.md", "_abcd-3.md")


@pytest.mark.parametrize(
    "text,expected",
    [
        ("Hello, World!", "hello-world"),
        ("Café déjà vu", "cafe-deja-vu"),
        ("   ", ""),
        ("CON", "con"),
        ("a" * 60, "a" * 40),
        ("word " * 20, "word-word-word-word-word-word-word-word"),
        ("../../etc/passwd", "etc-passwd"),
    ],
)
def test_slugify(text, expected):
    assert drops.slugify(text) == expected


def test_slug_fallbacks():
    m = drops.parse_meta(json.dumps(meta(text="!!!", type="idea")))
    assert drops.drop_slug(m, []) == "idea"


# --- rejections --------------------------------------------------------------------------------

def test_requires_token(env):
    assert post(env, meta(), headers={}).status_code == 401
    assert listing(inbox(env)) == []


@pytest.mark.parametrize(
    "override,code",
    [
        ({"client_drop_id": "not-a-uuid"}, "bad_id"),
        ({"created": "2026-11-28T20:15:00"}, "bad_created"),
        ({"created": "yesterday"}, "bad_created"),
        ({"created": "1999-01-01T00:00:00+00:00"}, "bad_created"),
        ({"type": "rant"}, "bad_type"),
        ({"tags": ["Bad Tag"]}, "bad_tags"),
        ({"tags": ["x"] * 11}, "bad_tags"),
        ({"text": 5}, "bad_text"),
        ({"text": "x" * 100_001}, "text_too_long"),
        ({"text": "   "}, "empty_drop"),
        ({"project": ""}, "bad_project"),
    ],
)
def test_bad_meta_is_422(env, override, code):
    r = post(env, meta(**override))
    assert r.status_code == 422, r.text
    assert r.json()["detail"]["code"] == code
    assert listing(inbox(env)) == []


def test_meta_not_json(env):
    r = env["client"].post("/drops", headers=env["auth"], data={"meta": "{nope"})
    assert r.status_code == 422 and r.json()["detail"]["code"] == "bad_meta"


def test_missing_meta(env):
    r = env["client"].post("/drops", headers=env["auth"], files=[("files", ("a.png", PNG, "image/png"))])
    assert r.status_code == 422 and r.json()["detail"]["code"] == "bad_meta"


def test_unknown_project_is_404(env):
    r = post(env, meta(project="nope"))
    assert r.status_code == 404 and r.json()["detail"]["code"] == "unknown_project"


@pytest.mark.parametrize("name", ["evil.exe", "script.ps1", "noext", "x.png.bat"])
def test_bad_extension_is_415(env, name):
    r = post(env, meta(), files=[("files", (name, b"MZ", "application/octet-stream"))])
    assert r.status_code == 415, r.text
    assert listing(inbox(env)) == []


def test_part_without_filename_is_rejected(env):
    # Starlette reads a part with filename="" as a plain field, not a file.
    r = post(env, meta(), files=[("files", ("", b"MZ", "application/octet-stream"))])
    assert r.status_code == 422 and r.json()["detail"]["code"] == "bad_files"
    assert listing(inbox(env)) == []


def test_too_many_files(env):
    files = [("files", (f"{i}.png", PNG, "image/png")) for i in range(drops.MAX_FILES + 1)]
    r = post(env, meta(), files=files)
    assert r.status_code == 400 and r.json()["detail"]["code"] == "bad_form"
    assert listing(inbox(env)) == []


def test_too_large_is_413(env, monkeypatch):
    monkeypatch.setattr(app_module, "MAX_REQUEST_BYTES", 50)
    r = post(env, meta(), files=[("files", ("a.png", PNG, "image/png"))])
    assert r.status_code == 413 and r.json()["detail"]["code"] == "too_large"


def test_drive_not_ready_is_503_and_retry_works_later(env):
    m = meta(project="gone")
    r = post(env, m)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "drive_not_ready"
    env["roots"]["gone"].mkdir()  # Drive mounts
    assert post(env, m).status_code == 201


# --- failures and recovery ---------------------------------------------------------------------

def test_failed_write_leaves_nothing_and_retry_succeeds(env, monkeypatch):
    real_publish = drops._publish

    def flaky(staged: Path, final: Path):
        if final.suffix == ".md":
            raise OSError(28, "No space left on device")
        real_publish(staged, final)

    m = meta()
    files = [("files", ("a.png", PNG, "image/png"))]
    monkeypatch.setattr(drops, "_publish", flaky)
    r = post(env, m, files=files)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "write_failed"
    assert listing(inbox(env)) == [".gdignore"]          # attachment rolled back
    assert listing(inbox(env) / ".staging") == []
    assert env["app"].state.ledger.get(m["client_drop_id"]) is None

    monkeypatch.setattr(drops, "_publish", real_publish)
    r = post(env, m, files=files)
    assert r.status_code == 201
    assert len(listing(inbox(env))) == 3  # .gdignore, .png, .md


def test_recover_undoes_half_written_drop(tmp_path):
    led = Ledger(tmp_path / "ledger.db")
    inbox_dir = tmp_path / "inbox"
    (inbox_dir / ".staging").mkdir(parents=True)
    att = inbox_dir / "x.png"
    att.write_bytes(PNG)
    (inbox_dir / ".staging" / "id-1_1.part").write_bytes(b"half")
    led.begin("id-1", "main", inbox_dir / "x.md", [att], {"file": "x.md"}, "2026-11-28T20:00:00")

    assert drops.recover(led) == 1
    assert not att.exists()
    assert list((inbox_dir / ".staging").iterdir()) == []
    assert led.get("id-1") is None


def test_recover_keeps_drop_whose_md_landed(tmp_path):
    led = Ledger(tmp_path / "ledger.db")
    md = tmp_path / "y.md"
    md.write_text("---\n---\n")
    led.begin("id-2", "main", md, [], {"file": "y.md"}, "2026-11-28T20:00:00")
    assert drops.recover(led) == 1
    assert led.get("id-2").status == "stored"
    assert md.exists()


def test_stale_writing_row_is_redone_without_restart(env):
    m = meta()
    led = env["app"].state.ledger
    d = inbox(env)
    d.mkdir()
    orphan = d / "orphan.png"
    orphan.write_bytes(PNG)
    led.begin(m["client_drop_id"], "main", d / "never.md", [orphan], {"file": "never.md"}, "t")
    r = post(env, m)
    assert r.status_code == 201
    assert not orphan.exists()


# --- recent ------------------------------------------------------------------------------------

def test_recent(env):
    ids = []
    for i, project in enumerate(["main", "ref", "main"]):
        m = meta(project=project, text=f"drop {i}")
        ids.append(m["client_drop_id"])
        post(env, m)

    c, auth = env["client"], env["auth"]
    assert c.get("/drops/recent").status_code == 401
    all_ = c.get("/drops/recent", headers=auth).json()["drops"]
    assert [d["client_drop_id"] for d in all_] == ids[::-1]
    assert all_[0]["transcription_status"] is None
    main = c.get("/drops/recent?project=main&limit=1", headers=auth).json()["drops"]
    assert [d["client_drop_id"] for d in main] == [ids[2]]
    assert c.get("/drops/recent?project=nope", headers=auth).status_code == 404
    assert c.get("/drops/recent?limit=0", headers=auth).status_code == 422
    assert c.get("/drops/recent?limit=101", headers=auth).status_code == 422


def test_created_keeps_its_offset():
    m = drops.parse_meta(json.dumps(meta()))
    assert m.created.tzinfo is not None
    assert m.created.astimezone(timezone.utc) == datetime(2026, 11, 29, 1, 15, tzinfo=timezone.utc)
