from __future__ import annotations


def test_health_unauthenticated_leaks_nothing(client):
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"ok": True}


def test_health_wrong_token_is_401(client):
    r = client.get("/health", headers={"Authorization": "Bearer nope-nope-nope-nope-nope-nope-nope"})
    assert r.status_code == 401


def test_health_with_token_reports_mounts(client, auth):
    body = client.get("/health", headers=auth).json()
    assert body["ok"] is True
    assert body["projects"] == {"alpha": True, "beta": False}
    # Depends on whether the voice packages and model are on this machine.
    assert body["whisper"] in ("not_installed", "model_missing", "ready")
    assert body["transcriptions_waiting"] == 0
    assert "version" in body


def test_projects_list(client, auth):
    body = client.get("/projects", headers=auth).json()
    assert body == {
        "projects": [
            {"id": "alpha", "name": "Alpha", "default_usage": None, "available": True, "has_builds": True},
            {
                "id": "beta",
                "name": "Beta",
                "default_usage": "reference-only",
                "available": False,
                "has_builds": False,
            },
        ]
    }


def test_projects_never_expose_paths(client, auth, roots):
    text = client.get("/projects", headers=auth).text
    for p in roots.values():
        assert str(p) not in text
        assert p.name not in text


def test_api_docs_disabled(client):
    for path in ("/docs", "/redoc", "/openapi.json"):
        assert client.get(path).status_code == 404
