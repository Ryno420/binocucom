"""Turning a phone drop into write-once files in <project>/inbox/.

Rules (PLAN.md, "Core design rules"):
- Filenames are generated here; the client only supplies an extension, checked against an allowlist.
- Attachments are written first, the .md last. Each file goes to inbox/.staging/ and is moved into
  place with os.replace, so nothing half-written ever appears in inbox/. The .md is the commit marker.
- A file in inbox/ is never modified after it appears.
- The ledger records the plan before any file is written, so a crash mid-drop can be cleaned up.
- Voice notes (meta "transcribe"): attachments land right away, but the .md is held until the transcript
  is ready or HOLD_SECONDS pass. A transcript that arrives later goes in a new <base>.transcript.md.
"""

from __future__ import annotations

import json
import os
import re
import shutil
import threading
import time
import unicodedata
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import BinaryIO

from .config import Project, ServerConfig
from .ledger import Ledger, LedgerRow

MAX_REQUEST_BYTES = 100 * 1024 * 1024
MAX_FILES = 10
MAX_TEXT_CHARS = 100_000
MAX_TAGS = 10

ALLOWED_EXTENSIONS = {"png", "jpg", "jpeg", "webp", "gif", "m4a", "mp4", "pdf", "txt", "zip"}
DROP_TYPES = {"note", "bug", "idea", "ref", "link"}
TAG_RE = re.compile(r"^[a-z0-9-]{1,24}$")
SLUG_MAX = 40
STAGING = ".staging"
DONE = "done"
GDIGNORE = ".gdignore"
VOICE_EXTENSION = "m4a"
HOLD_SECONDS = 180

# One drop is written at a time: name reservation and the ledger stay simple and race-free.
_write_lock = threading.Lock()


class DropError(Exception):
    """A problem the phone should see. retryable=False means: don't send this drop again as-is."""

    def __init__(self, status: int, code: str, message: str):
        super().__init__(message)
        self.status, self.code, self.message = status, code, message


def bad(code: str, message: str) -> DropError:
    return DropError(422, code, message)


@dataclass(frozen=True)
class DropMeta:
    client_drop_id: str
    project: str
    created: datetime
    type: str
    tags: list[str]
    text: str
    transcribe: bool = False
    source: str = "binocucom-phone"  # set by the server (never by the client): phone or web


@dataclass(frozen=True)
class Upload:
    """An attachment as received: its extension (validated) and a readable spooled file."""
    ext: str
    original_name: str
    file: BinaryIO


def parse_meta(raw: str) -> DropMeta:
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        raise bad("bad_meta", "meta must be a JSON object") from None
    if not isinstance(data, dict):
        raise bad("bad_meta", "meta must be a JSON object")

    try:
        drop_id = str(uuid.UUID(str(data.get("client_drop_id", ""))))
    except ValueError:
        raise bad("bad_id", "client_drop_id must be a UUID") from None

    project = data.get("project")
    if not isinstance(project, str) or not project:
        raise bad("bad_project", "project is required")

    created_raw = data.get("created")
    try:
        created = datetime.fromisoformat(str(created_raw))
    except ValueError:
        raise bad("bad_created", "created must be an ISO 8601 timestamp with a UTC offset") from None
    if created.tzinfo is None:
        raise bad("bad_created", "created must include a UTC offset")
    if not 2020 <= created.year <= 2100:
        raise bad("bad_created", "created is out of range")

    drop_type = data.get("type", "note")
    if drop_type not in DROP_TYPES:
        raise bad("bad_type", f"type must be one of {sorted(DROP_TYPES)}")

    tags = data.get("tags", [])
    if not isinstance(tags, list) or len(tags) > MAX_TAGS or not all(
        isinstance(t, str) and TAG_RE.match(t) for t in tags
    ):
        raise bad("bad_tags", "tags must be up to 10 strings of a-z, 0-9 or '-'")
    tags = list(dict.fromkeys(tags))  # dedupe, keep order

    text = data.get("text", "")
    if not isinstance(text, str):
        raise bad("bad_text", "text must be a string")
    text = text.replace("\r\n", "\n").replace("\r", "\n").replace("\x00", "")
    if len(text) > MAX_TEXT_CHARS:
        raise bad("text_too_long", f"text is over {MAX_TEXT_CHARS} characters")

    transcribe = data.get("transcribe", False)
    if not isinstance(transcribe, bool):
        raise bad("bad_transcribe", "transcribe must be true or false")

    return DropMeta(drop_id, project, created, drop_type, tags, text, transcribe)


def extension_of(filename: str | None) -> str:
    name = (filename or "").strip()
    ext = name.rsplit(".", 1)[-1].lower() if "." in name else ""
    if ext not in ALLOWED_EXTENSIONS:
        raise DropError(415, "bad_extension", f"file type '.{ext}' is not allowed")
    return ext


def slugify(text: str) -> str:
    ascii_text = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode()
    slug = re.sub(r"[^a-z0-9]+", "-", ascii_text.lower()).strip("-")
    if len(slug) > SLUG_MAX:
        cut = slug[:SLUG_MAX]
        slug = cut.rsplit("-", 1)[0] if "-" in cut[SLUG_MAX // 2:] else cut
    return slug.strip("-")


def drop_slug(meta: DropMeta, uploads: list[Upload]) -> str:
    first_words = " ".join(meta.text.split()[:8])
    candidates = [first_words] + [Path(u.original_name).stem for u in uploads] + [meta.type]
    for c in candidates:
        s = slugify(c)
        if s:
            return s
    return "drop"


def _yaml_str(value: str) -> str:
    # JSON strings are valid YAML double-quoted scalars and escape every control character.
    return json.dumps(value, ensure_ascii=False)


def _yaml_list(values: list[str]) -> str:
    return "[" + ", ".join(_yaml_str(v) for v in values) + "]"


def render_markdown(meta: DropMeta, project_id: str, usage: str | None, received: str,
                    attachments: list[str], original_names: list[str],
                    transcription_status: str | None = None, transcript: str | None = None,
                    transcript_file: str | None = None) -> str:
    lines = [
        "---",
        f"id: {meta.client_drop_id}",
        f"created: {meta.created.isoformat()}",
        f"received: {received}",
        f"project: {project_id}",
        f"type: {meta.type}",
        f"tags: {_yaml_list(meta.tags)}",
    ]
    if attachments:
        lines.append(f"attachments: {_yaml_list(attachments)}")
        lines.append(f"original_names: {_yaml_list(original_names)}")
    if usage:
        lines.append(f"usage: {usage}")
    if transcription_status:
        lines.append(f"transcription_status: {transcription_status}")
    lines.append(f"source: {meta.source}")
    lines.append("---")

    sections = []
    body = meta.text.strip("\n")
    if body:
        sections.append(body)
    if transcript is not None:
        sections.append(f"## Transcript\n\n{transcript}")
    elif transcription_status == "pending" and transcript_file:
        sections.append(f"_Transcript not ready yet. It will arrive as `{transcript_file}`._")
    elif transcription_status == "failed":
        sections.append("_Transcription failed. Listen to the attached audio._")
    return "\n".join(lines) + "\n\n" + ("\n\n".join(sections) + "\n" if sections else "")


def _taken(name: str, inbox: Path) -> bool:
    # A name already handled by an agent (moved to done/) must not be reused, or the next
    # move would collide and Drive would make a "(1)" copy.
    return (inbox / name).exists() or (inbox / DONE / name).exists()


def plan_names(meta: DropMeta, uploads: list[Upload], inbox: Path) -> tuple[str, list[str]]:
    stamp = meta.created.strftime("%Y-%m-%d_%H%M%S")
    stem = f"{stamp}_{drop_slug(meta, uploads)}_{meta.client_drop_id.replace('-', '')[:4]}"
    n = 1
    while True:
        base = stem if n == 1 else f"{stem}-{n}"
        md = f"{base}.md"
        atts = [f"{base}.{u.ext}" if i == 0 else f"{base}_{i + 1}.{u.ext}" for i, u in enumerate(uploads)]
        if not any(_taken(x, inbox) for x in [md, *atts]):
            return md, atts
        n += 1


def _fsync(path: Path) -> None:
    try:
        fd = os.open(path, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    except OSError:
        pass  # some virtual file systems (Drive) don't support fsync on read-only handles


def _publish(staged: Path, final: Path) -> None:
    _fsync(staged)
    os.replace(staged, final)


def prepare_inbox(project: Project) -> Path:
    if not project.is_mounted():
        raise DropError(503, "drive_not_ready", f"project '{project.id}' isn't available right now")
    inbox = project.inbox_dir
    (inbox / STAGING).mkdir(parents=True, exist_ok=True)
    gd = inbox / GDIGNORE
    if not gd.exists():
        gd.write_bytes(b"")
    return inbox


def job_dir(jobs_dir: Path, drop_id: str) -> Path:
    """Private copy of a voice note's audio, off Drive, so agents moving files can't break the job."""
    return jobs_dir / drop_id


def _cleanup(row_md: Path, row_atts: list[Path], drop_id: str, jobs_dir: Path | None = None) -> None:
    """Remove a half-finished drop: its published attachments (the .md isn't there) and staging parts."""
    if jobs_dir is not None:
        shutil.rmtree(job_dir(jobs_dir, drop_id), ignore_errors=True)
    for p in row_atts:
        try:
            p.unlink(missing_ok=True)
        except OSError:
            pass
    staging = row_md.parent / STAGING
    if staging.is_dir():
        for part in staging.glob(f"{drop_id}*"):
            try:
                part.unlink(missing_ok=True)
            except OSError:
                pass


def recover(ledger: Ledger, jobs_dir: Path | None = None) -> int:
    """At startup: finish drops whose .md made it, undo the rest. Returns how many were handled."""
    rows = ledger.unfinished()
    for row in rows:
        if row.md_path.exists():
            ledger.mark_stored(row.client_drop_id)
        else:
            _cleanup(row.md_path, row.attachment_paths, row.client_drop_id, jobs_dir)
            ledger.forget(row.client_drop_id)
    return len(rows)


def _write_md(inbox: Path, drop_id: str, final: Path, content: str) -> None:
    part = inbox / STAGING / f"{drop_id}.md.part"
    part.write_text(content, encoding="utf-8", newline="\n")
    _publish(part, final)


def store_drop(config: ServerConfig, ledger: Ledger, meta: DropMeta, uploads: list[Upload],
               jobs_dir: Path, now: datetime | None = None) -> tuple[dict, bool]:
    """Write the drop. Returns (response body, created). created=False means a repeat of a stored drop."""
    project = config.get(meta.project)
    if project is None:
        raise DropError(404, "unknown_project", f"no project '{meta.project}'")
    if not meta.text.strip() and not uploads:
        raise bad("empty_drop", "a drop needs text or at least one file")

    with _write_lock:
        existing = ledger.get(meta.client_drop_id)
        if existing is not None:
            if existing.status == "stored":
                return existing.response, False
            # A previous attempt died mid-write without a restart: clean it and redo.
            _cleanup(existing.md_path, existing.attachment_paths, existing.client_drop_id, jobs_dir)
            ledger.forget(existing.client_drop_id)

        inbox = prepare_inbox(project)
        md_name, att_names = plan_names(meta, uploads, inbox)
        md_path = inbox / md_name
        att_paths = [inbox / n for n in att_names]
        received = (now or datetime.now(timezone.utc)).astimezone()
        response = {
            "client_drop_id": meta.client_drop_id,
            "project": project.id,
            "file": md_name,
            "attachments": att_names,
            "received_at": received.isoformat(timespec="seconds"),
        }
        originals = [u.original_name for u in uploads]
        audio = [i for i, u in enumerate(uploads) if u.ext == VOICE_EXTENSION] if meta.transcribe else []
        job = None
        if audio:
            job = {
                "created": meta.created.isoformat(),
                "type": meta.type,
                "tags": meta.tags,
                "text": meta.text,
                "usage": project.default_usage,
                "original_names": originals,
                "audio": [att_names[i] for i in audio],
                "source": meta.source,
            }
        ledger.begin(meta.client_drop_id, project.id, md_path, att_paths, response, response["received_at"], job)

        staging = inbox / STAGING
        try:
            for i, (upload, final) in enumerate(zip(uploads, att_paths)):
                part = staging / f"{meta.client_drop_id}_{i}.part"
                upload.file.seek(0)
                with open(part, "wb") as out:
                    shutil.copyfileobj(upload.file, out, length=1024 * 1024)
                _publish(part, final)

            if audio:
                private = job_dir(jobs_dir, meta.client_drop_id)
                private.mkdir(parents=True, exist_ok=True)
                for i in audio:
                    uploads[i].file.seek(0)
                    with open(private / att_names[i], "wb") as out:
                        shutil.copyfileobj(uploads[i].file, out, length=1024 * 1024)
            else:
                _write_md(inbox, meta.client_drop_id, md_path, render_markdown(
                    meta, project.id, project.default_usage, response["received_at"], att_names, originals))
        except OSError as e:
            _cleanup(md_path, att_paths, meta.client_drop_id, jobs_dir)
            try:
                md_path.unlink(missing_ok=True)
            except OSError:
                pass
            ledger.forget(meta.client_drop_id)
            raise DropError(503, "write_failed", f"couldn't write to the project folder: {e.strerror or e}") from e

        if audio:
            ledger.mark_held(meta.client_drop_id, time.time() + HOLD_SECONDS)
        else:
            ledger.mark_stored(meta.client_drop_id)
        return response, True


def transcript_name(md_name: str) -> str:
    return md_name.removesuffix(".md") + ".transcript.md"


def _exists_in_inbox_or_done(inbox: Path, name: str) -> bool:
    return (inbox / name).exists() or (inbox / DONE / name).exists()


def publish_voice(ledger: Ledger, drop_id: str, transcript: str | None, status: str) -> None:
    """Write a held voice note's .md (once), or the late transcript as its own file.

    status is 'pending' (publish without a transcript), 'done', or 'failed'. Raises OSError if the
    project folder can't be written; nothing is marked published in that case.
    """
    with _write_lock:
        row = ledger.get(drop_id)
        if row is None or row.job is None:
            return
        inbox = row.md_path.parent
        if not inbox.is_dir():
            raise OSError(f"inbox not available: {inbox}")
        (inbox / STAGING).mkdir(exist_ok=True)

        job = row.job
        meta = DropMeta(drop_id, row.project, datetime.fromisoformat(job["created"]),
                        job["type"], job["tags"], job["text"], True,
                        job.get("source", "binocucom-phone"))  # jobs from before 0.7.0 have none
        names = [p.name for p in row.attachment_paths]
        later = transcript_name(row.md_path.name)
        published = row.md_published or _exists_in_inbox_or_done(inbox, row.md_path.name)

        if not published:
            _write_md(inbox, drop_id, row.md_path, render_markdown(
                meta, row.project, job["usage"], row.received_at, names, job["original_names"],
                transcription_status=status, transcript=transcript, transcript_file=later))
        elif status != "pending" and not _exists_in_inbox_or_done(inbox, later):
            body = (f"## Transcript\n\n{transcript}" if transcript is not None
                    else "_Transcription failed. Listen to the attached audio._")
            header = "\n".join([
                "---",
                f"id: {drop_id}",
                f"project: {row.project}",
                f"transcript_of: {_yaml_str(row.md_path.name)}",
                f"audio: {_yaml_list(job['audio'])}",
                f"transcription_status: {status}",
                f"source: {meta.source}",
                "---",
            ])
            _write_md(inbox, drop_id, inbox / later, f"{header}\n\n{body}\n")
        ledger.mark_published(drop_id, status)


def recent_item(row: LedgerRow) -> dict:
    return {**row.response, "transcription_status": row.transcription_status}
