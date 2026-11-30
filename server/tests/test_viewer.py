"""The drop viewer: GET /drops/{id} and /drops/{id}/files/{name}. Read-only, ledger-listed files only."""

from __future__ import annotations

import json
import shutil
import uuid
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from binocucom.app import create_app
from binocucom.config import load_config
from binocucom.viewer import split_frontmatter

PNG = b"\x89PNG\r\n\x1a\n" + b"\x00" * 64


def post_drop(client: TestClient, auth: dict, text: str = "Bar clips near the bezel", files=None,
              project: str = "alpha") -> dict:
    meta = {
        "client_drop_id": str(uuid.uuid4()),
        "project": project,
        "created": "2026-11-30T09:15:00-05:00",
        "type": "bug",
        "tags": ["ui", "bezel"],
        "text": text,
    }
    r = client.post("/drops", data={"meta": json.dumps(meta)}, files=files or [], headers=auth)
    assert r.status_code == 201, r.text
    return r.json()


@pytest.fixture
def dropped(client, auth):
    files = [("files", ("shot.png", PNG, "image/png")), ("files", ("notes.txt", b"hello", "text/plain")),
             ("files", ("bundle.zip", b"PK\x03\x04", "application/zip"))]
    return post_drop(client, auth, files=files)


def test_detail_shows_text_fields_and_files(client, auth, dropped):
    r = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth)
    assert r.status_code == 200
    d = r.json()
    assert d["text"] == "Bar clips near the bezel"
    assert d["type"] == "bug" and d["tags"] == ["ui", "bezel"]
    assert d["created"] == "2026-11-30T09:15:00-05:00"
    assert d["source"] == "binocucom-phone"
    assert d["available"] is True and d["filed"] is False
    assert d["file"] == dropped["file"]
    assert [(a["kind"], a["available"]) for a in d["attachments"]] == [("image", True), ("text", True), ("file", True)]
    assert d["attachments"][0]["size"] == len(PNG)


def test_detail_never_exposes_paths(client, auth, dropped, roots):
    text = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth).text
    assert str(roots["mounted"]) not in text and "\\\\" not in text


def test_files_served_with_safe_types(client, auth, dropped):
    base = f"/drops/{dropped['client_drop_id']}/files"
    png, txt, zipf = dropped["attachments"]
    r = client.get(f"{base}/{png}", headers=auth)
    assert r.status_code == 200 and r.content == PNG
    assert r.headers["content-type"] == "image/png"
    assert r.headers["content-disposition"].startswith("inline")
    assert r.headers["x-content-type-options"] == "nosniff"
    r = client.get(f"{base}/{txt}", headers=auth)
    assert r.headers["content-type"].startswith("text/plain") and r.text == "hello"
    r = client.get(f"{base}/{zipf}", headers=auth)
    assert r.headers["content-disposition"].startswith("attachment")


def test_only_this_drops_files(client, auth, dropped):
    other = post_drop(client, auth, text="other", files=[("files", ("b.png", PNG, "image/png"))])
    base = f"/drops/{dropped['client_drop_id']}/files"
    # (A bare ".." isn't tested: the HTTP client folds "files/.." into the drop's own detail URL.)
    for name in (other["attachments"][0], dropped["file"], "...png", "..%2F..%2Fprojects.json", "x.png"):
        assert client.get(f"{base}/{name}", headers=auth).status_code == 404, name


@pytest.mark.parametrize("drop_id", ["not-a-uuid", str(uuid.uuid4())])
def test_unknown_drop(client, auth, drop_id):
    r = client.get(f"/drops/{drop_id}", headers=auth)
    assert r.status_code == 404
    assert r.json()["detail"]["code"] == "unknown_drop"


def test_needs_auth(client, dropped):
    assert client.get(f"/drops/{dropped['client_drop_id']}").status_code == 401
    assert client.get(f"/drops/{dropped['client_drop_id']}/files/{dropped['attachments'][0]}").status_code == 401


def test_browser_cookie_works(projects_path, state):
    app = create_app(load_config(projects_path), state)
    browser = TestClient(app, base_url="https://testserver")
    token = app.state.tokens.current()
    d = post_drop(browser, {"Authorization": f"Bearer {token}"}, files=[("files", ("s.png", PNG, "image/png"))])
    browser.post("/web/login", json={"token": token}, headers={"X-Binocucom": "web"})
    assert browser.get(f"/drops/{d['client_drop_id']}").status_code == 200
    assert browser.get(f"/drops/{d['client_drop_id']}/files/{d['attachments'][0]}").status_code == 200


def test_still_found_after_agent_files_it_in_done(client, auth, dropped, roots):
    inbox = roots["mounted"] / "inbox"
    (inbox / "done").mkdir(exist_ok=True)
    for name in [dropped["file"], *dropped["attachments"]]:
        shutil.move(inbox / name, inbox / "done" / name)
    d = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth).json()
    assert d["available"] is True and d["filed"] is True
    assert d["text"] == "Bar clips near the bezel"
    r = client.get(f"/drops/{dropped['client_drop_id']}/files/{dropped['attachments'][0]}", headers=auth)
    assert r.status_code == 200 and r.content == PNG


def test_deleted_files_show_as_gone(client, auth, dropped, roots):
    inbox = roots["mounted"] / "inbox"
    (inbox / dropped["attachments"][0]).unlink()
    (inbox / dropped["file"]).unlink()
    d = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth).json()
    assert d["available"] is False and d["text"] == ""
    assert d["attachments"][0]["available"] is False and d["attachments"][0]["size"] is None
    r = client.get(f"/drops/{dropped['client_drop_id']}/files/{dropped['attachments'][0]}", headers=auth)
    assert r.status_code == 404


def test_late_transcript_included(client, auth, dropped, roots):
    inbox = roots["mounted"] / "inbox"
    late = inbox / dropped["file"].replace(".md", ".transcript.md")
    late.write_text("---\ntranscript_of: \"x.md\"\n---\n\n## Transcript\n\nTesting one two", encoding="utf-8")
    d = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth).json()
    assert d["late_transcript"] == "## Transcript\n\nTesting one two"


def test_unmounted_project_is_503(client, auth, dropped, roots):
    roots["mounted"].rename(roots["mounted"].with_name("unplugged"))
    r = client.get(f"/drops/{dropped['client_drop_id']}", headers=auth)
    assert r.status_code == 503 and r.json()["detail"]["code"] == "drive_not_ready"


def test_viewer_never_writes(client, auth, dropped, roots):
    inbox = roots["mounted"] / "inbox"
    before = {p: p.stat().st_mtime_ns for p in inbox.rglob("*") if p.is_file()}
    client.get(f"/drops/{dropped['client_drop_id']}", headers=auth)
    for name in dropped["attachments"]:
        client.get(f"/drops/{dropped['client_drop_id']}/files/{name}", headers=auth)
    after = {p: p.stat().st_mtime_ns for p in inbox.rglob("*") if p.is_file()}
    assert before == after


def test_split_frontmatter():
    fields, body = split_frontmatter('---\ntype: bug\ntags: ["a", "b"]\ncreated: 2026-11-30T09:15:00-05:00\n---\n\nHi\n')
    assert fields == {"type": "bug", "tags": ["a", "b"], "created": "2026-11-30T09:15:00-05:00"}
    assert body == "Hi"
    assert split_frontmatter("no header") == ({}, "no header")
    assert split_frontmatter("---\nunclosed") == ({}, "---\nunclosed")
