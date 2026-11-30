from __future__ import annotations

import os
import time
from pathlib import Path

import pytest

from binocucom.auth import TokenStore


def test_projects_requires_token(client):
    r = client.get("/projects")
    assert r.status_code == 401
    assert r.headers["www-authenticate"] == "Bearer"


@pytest.mark.parametrize(
    "header",
    [
        "Bearer wrong-token-wrong-token-wrong-token-wrong",
        "Bearer ",
        "Basic dXNlcjpwYXNz",
        "garbage",
    ],
)
def test_bad_or_malformed_token_rejected(client, header):
    assert client.get("/projects", headers={"Authorization": header}).status_code == 401


def test_valid_token_accepted(client, auth):
    assert client.get("/projects", headers=auth).status_code == 200


def test_scheme_is_case_insensitive(client, token):
    assert client.get("/projects", headers={"Authorization": f"bearer {token}"}).status_code == 200


def test_token_created_once_and_stable(state: Path):
    store = TokenStore(state)
    first = store.ensure()
    assert len(first) >= 32
    assert (state / "token").exists()
    assert TokenStore(state).ensure() == first


def test_rotate_takes_effect_without_restart(client, auth, state):
    old = auth["Authorization"]
    # Make sure the mtime visibly changes on coarse filesystems.
    time.sleep(0.01)
    new = TokenStore(state).rotate()
    os.utime(state / "token", ns=(time.time_ns(), time.time_ns() + 1_000_000))
    assert client.get("/projects", headers={"Authorization": old}).status_code == 401
    assert client.get("/projects", headers={"Authorization": f"Bearer {new}"}).status_code == 200


def test_short_token_file_refused(state):
    (state / "token").write_text("short\n", encoding="utf-8")
    with pytest.raises(RuntimeError):
        TokenStore(state).current()
