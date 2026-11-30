"""FastAPI app factory. API contract for the phone: server/API.md."""

from __future__ import annotations

import asyncio
import logging
import time
import uuid
from contextlib import asynccontextmanager
from dataclasses import replace
from pathlib import Path

from fastapi import Depends, FastAPI, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse
from starlette.background import BackgroundTask
from starlette.concurrency import run_in_threadpool
from starlette.datastructures import UploadFile

from . import __version__, builds, remote, viewer, web
from .auth import TokenStore, check_token, check_ws_token, require_token, via_web
from .config import ServerConfig, load_config, state_dir
from .drops import (
    MAX_FILES,
    MAX_REQUEST_BYTES,
    DropError,
    Upload,
    extension_of,
    parse_meta,
    recent_item,
    recover,
    store_drop,
)
from .ledger import Ledger
from .transcribe import Engine, Transcriber, WhisperEngine

log = logging.getLogger("binocucom")

# The meta field is JSON with at most 100k characters of text; 1 MB covers it with room to spare.
MAX_META_BYTES = 1024 * 1024


def _error(status: int, code: str, message: str) -> JSONResponse:
    return JSONResponse(status_code=status, content={"detail": {"code": code, "message": message}})


def create_app(config: ServerConfig | None = None, state: Path | None = None,
               engine: Engine | None = None, mouse: remote.MouseDriver | None = None,
               remote_idle_seconds: float = remote.REMOTE_IDLE_SECONDS) -> FastAPI:
    config = config or load_config()
    state = state or state_dir()
    state.mkdir(parents=True, exist_ok=True)

    tokens = TokenStore(state)
    tokens.ensure()
    ledger = Ledger(state / "ledger.db")
    jobs_dir = state / "audio_jobs"
    recovered = recover(ledger, jobs_dir)
    if recovered:
        log.warning("recovered %d unfinished drop(s) from the last run", recovered)
    transcriber = Transcriber(ledger, engine or WhisperEngine(), jobs_dir)
    hashes = builds.HashCache()
    mouse_driver = mouse or remote.default_mouse_driver()
    remote_switch = remote.RemoteSwitch(state)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        # Worker threads run only under a real server (and tests that ask for them).
        transcriber.start()
        try:
            yield
        finally:
            transcriber.stop()

    app = FastAPI(
        lifespan=lifespan,
        title="Binocucom",
        version=__version__,
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
    )
    app.state.config = config
    app.state.tokens = tokens
    app.state.ledger = ledger
    app.state.state_dir = state
    app.state.transcriber = transcriber

    @app.exception_handler(DropError)
    async def drop_error(_: Request, exc: DropError) -> JSONResponse:
        return _error(exc.status, exc.code, exc.message)

    @app.get("/health")
    def health(request: Request) -> dict:
        # Unauthenticated callers only learn the server is up.
        if not check_token(request, required=False):
            return {"ok": True}
        return {
            "ok": True,
            "version": __version__,
            "whisper": transcriber.engine.status(),
            "transcriptions_waiting": len(ledger.pending_transcriptions()),
            "projects": {p.id: p.is_mounted() for p in config.projects},
        }

    @app.get("/projects", dependencies=[Depends(require_token)])
    def projects() -> dict:
        # Paths stay on the server; the phone only needs ids, names, and flags.
        return {
            "projects": [
                {
                    "id": p.id,
                    "name": p.name,
                    "default_usage": p.default_usage,
                    "available": p.is_mounted(),
                    "has_builds": p.builds is not None,
                }
                for p in config.projects
            ]
        }

    @app.post("/drops", dependencies=[Depends(require_token)])
    async def post_drop(request: Request) -> JSONResponse:
        length = request.headers.get("content-length")
        if length is None:
            return _error(411, "length_required", "send the request with a Content-Length")
        if not length.isdigit() or int(length) > MAX_REQUEST_BYTES:
            return _error(413, "too_large", "drops are limited to 100 MB")

        form_cm = request.form(max_files=MAX_FILES, max_fields=4, max_part_size=MAX_META_BYTES)
        try:
            form = await form_cm.__aenter__()
        except Exception as e:  # malformed multipart, too many parts, oversized field
            return _error(400, "bad_form", f"couldn't read the upload: {e}")

        try:  # the uploaded temp files are closed on the way out, whatever happens
            meta_raw = form.get("meta")
            if not isinstance(meta_raw, str):
                return _error(422, "bad_meta", "missing 'meta' field")
            meta = parse_meta(meta_raw)
            if via_web(request):
                meta = replace(meta, source="binocucom-web")

            uploads: list[Upload] = []
            for item in form.getlist("files"):
                if not isinstance(item, UploadFile):
                    return _error(422, "bad_files", "'files' must be file parts")
                uploads.append(Upload(extension_of(item.filename), item.filename or "", item.file))

            body, created = await run_in_threadpool(store_drop, config, ledger, meta, uploads, jobs_dir)
        finally:
            await form_cm.__aexit__(None, None, None)
        if created:
            transcriber.wake()
            log.info("drop %s -> %s/%s (+%d files)", meta.client_drop_id, body["project"],
                     body["file"], len(body["attachments"]))
        return JSONResponse(status_code=201 if created else 200, content=body)

    @app.get("/builds", dependencies=[Depends(require_token)])
    def list_builds() -> dict:
        return {"builds": builds.listing(config, hashes)}

    @app.get("/builds/{project_id}/{filename}", dependencies=[Depends(require_token)])
    def download_build(project_id: str, filename: str) -> FileResponse:
        project = config.get(project_id)
        if project is None:
            raise DropError(404, "unknown_project", f"no project '{project_id}'")
        if not project.is_mounted():
            raise DropError(503, "drive_not_ready", f"project '{project.id}' isn't available right now")
        apk = builds.find(project, filename)
        if apk is None:
            raise DropError(404, "unknown_build", "that build isn't available any more; refresh the list")
        log.info("download %s/%s", project.id, filename)
        return FileResponse(
            apk.path,
            media_type="application/vnd.android.package-archive",
            filename=apk.path.name,
            background=BackgroundTask(hashes.compute, apk),
        )

    @app.get("/drops/recent", dependencies=[Depends(require_token)])
    def recent(project: str | None = None, limit: int = Query(20, ge=1, le=100)) -> dict:
        if project is not None and config.get(project) is None:
            raise DropError(404, "unknown_project", f"no project '{project}'")
        return {"drops": [recent_item(r) for r in ledger.recent(project, limit)]}

    def stored_drop(drop_id: str):
        """The ledger row for a stored drop whose project is still configured and mounted."""
        try:
            drop_id = str(uuid.UUID(drop_id))
        except ValueError:
            raise DropError(404, "unknown_drop", "no such drop") from None
        row = ledger.get(drop_id)
        if row is None or row.status != "stored":
            raise DropError(404, "unknown_drop", "no such drop")
        project = config.get(row.project)
        if project is None:
            raise DropError(404, "unknown_project", f"project '{row.project}' isn't on the PC's list any more")
        if not project.is_mounted():
            raise DropError(503, "drive_not_ready", f"project '{project.id}' isn't available right now")
        return row

    @app.get("/drops/{drop_id}", dependencies=[Depends(require_token)])
    def drop_detail(drop_id: str) -> dict:
        return viewer.detail(stored_drop(drop_id))

    @app.get("/drops/{drop_id}/files/{name}", dependencies=[Depends(require_token)])
    def drop_file(drop_id: str, name: str) -> FileResponse:
        found = viewer.attachment(stored_drop(drop_id), name)
        if found is None:
            raise DropError(404, "unknown_file", "that file isn't part of this drop, or it was moved or deleted")
        path, media, disposition = found
        return FileResponse(path, media_type=media, filename=path.name, content_disposition_type=disposition,
                            headers={"Cache-Control": "private, no-cache"})

    @app.websocket("/remote/ws")
    async def remote_ws(websocket: WebSocket) -> None:
        if not check_ws_token(websocket):
            await websocket.close(code=1008)
            return
        await websocket.accept()
        if not remote_switch.enabled():
            await websocket.close(code=remote.CLOSE_REMOTE_OFF, reason="remote control is off on the PC")
            return
        log.info("remote control session opened")
        held: set[str] = set()
        last_input = time.monotonic()
        last_switch_check = last_input
        try:
            while True:
                wait = remote_idle_seconds - (time.monotonic() - last_input)
                if wait <= 0:
                    log.info("remote control session closed after %d s idle", remote_idle_seconds)
                    await websocket.close(code=remote.CLOSE_IDLE, reason="idle")
                    return
                try:
                    raw = await asyncio.wait_for(websocket.receive_text(), timeout=wait)
                except TimeoutError:
                    continue
                now = time.monotonic()
                if now - last_switch_check >= 1.0:
                    last_switch_check = now
                    if not remote_switch.enabled():
                        log.info("remote control switched off; closing session")
                        await websocket.close(code=remote.CLOSE_REMOTE_OFF,
                                              reason="remote control is off on the PC")
                        return
                if remote.is_ping(raw):
                    await websocket.send_text('{"t":"p"}')
                    continue
                last_input = now
                remote.dispatch_frame(raw, mouse_driver, held)
        except WebSocketDisconnect:
            pass
        finally:
            remote.release_held(mouse_driver, held)
            log.info("remote control session ended")

    web.install(app, tokens)  # last: it mounts the browser page at /
    return app
