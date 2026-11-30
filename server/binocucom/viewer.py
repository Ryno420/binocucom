"""Reading a stored drop back, for the web page's drop viewer. Read-only: never writes or moves anything.

Only files the ledger says this server wrote are ever served, looked up by their stored name in the
project's inbox/ or inbox/done/ (where agents file them). Nothing a request sends is used as a path.
"""

from __future__ import annotations

import json
from pathlib import Path

from .drops import DONE, transcript_name
from .ledger import LedgerRow

MAX_MD_BYTES = 512 * 1024  # drop text is capped at 100k characters; this leaves room for the header

# What each allowed attachment is served as. Everything shows inline except zip.
MEDIA_TYPES = {
    "png": "image/png",
    "jpg": "image/jpeg",
    "jpeg": "image/jpeg",
    "webp": "image/webp",
    "gif": "image/gif",
    "m4a": "audio/mp4",
    "mp4": "video/mp4",
    "pdf": "application/pdf",
    "txt": "text/plain; charset=utf-8",
    "zip": "application/zip",
}
KINDS = {"png": "image", "jpg": "image", "jpeg": "image", "webp": "image", "gif": "image",
         "m4a": "audio", "mp4": "video", "pdf": "pdf", "txt": "text", "zip": "file"}


def locate(inbox: Path, name: str) -> Path | None:
    """The file in inbox/ or inbox/done/, or None if it's gone (deleted, or not synced yet)."""
    for path in (inbox / name, inbox / DONE / name):
        try:
            if path.is_file():
                return path
        except OSError:
            return None
    return None


def split_frontmatter(text: str) -> tuple[dict, str]:
    """Our own .md format: '---', 'key: <JSON or bare value>' lines, '---', body."""
    text = text.replace("\r\n", "\n")
    if not text.startswith("---\n"):
        return {}, text
    end = text.find("\n---\n", 4)
    if end < 0:
        return {}, text
    fields: dict = {}
    for line in text[4:end].split("\n"):
        key, sep, value = line.partition(":")
        if not sep:
            continue
        value = value.strip()
        try:
            fields[key.strip()] = json.loads(value)
        except ValueError:
            fields[key.strip()] = value
    return fields, text[end + 5:].strip("\n")


def _read_md(path: Path | None) -> tuple[dict, str] | None:
    if path is None:
        return None
    try:
        if path.stat().st_size > MAX_MD_BYTES:
            return {}, "(This drop's file is too big to show here. Open it on the PC.)"
        return split_frontmatter(path.read_text(encoding="utf-8", errors="replace"))
    except OSError:
        return None


def _extension(name: str) -> str:
    return name.rsplit(".", 1)[-1].lower() if "." in name else ""


def detail(row: LedgerRow) -> dict:
    """Everything the viewer shows for one drop. Files that are gone are listed as not available."""
    inbox = row.md_path.parent
    md_found = locate(inbox, row.md_path.name)
    md = _read_md(md_found)
    fields, text = md if md is not None else ({}, "")
    if md is None and row.job:  # a voice note whose .md is still waiting for its transcript
        fields = {"type": row.job.get("type"), "tags": row.job.get("tags", []), "created": row.job.get("created"),
                  "usage": row.job.get("usage")}
        text = row.job.get("text", "")

    late = _read_md(locate(inbox, transcript_name(row.md_path.name)))

    attachments = []
    for path in row.attachment_paths:
        found = locate(inbox, path.name)
        try:
            size = found.stat().st_size if found else None
        except OSError:
            size = None
        ext = _extension(path.name)
        attachments.append({
            "name": path.name,
            "kind": KINDS.get(ext, "file"),
            "size": size,
            "available": found is not None,
        })

    tags = fields.get("tags")
    return {
        "client_drop_id": row.client_drop_id,
        "project": row.project,
        "file": row.md_path.name,
        "received_at": row.received_at,
        "transcription_status": row.transcription_status,
        "available": md is not None,
        "filed": md_found is not None and md_found.parent.name == DONE,  # an agent moved it to done/
        "created": fields.get("created") if isinstance(fields.get("created"), str) else None,
        "type": fields.get("type") if isinstance(fields.get("type"), str) else None,
        "tags": [t for t in tags if isinstance(t, str)] if isinstance(tags, list) else [],
        "usage": fields.get("usage") if isinstance(fields.get("usage"), str) else None,
        "source": fields.get("source") if isinstance(fields.get("source"), str) else None,
        "text": text,
        "late_transcript": late[1] if late is not None else None,
        "attachments": attachments,
    }


def attachment(row: LedgerRow, name: str) -> tuple[Path, str, str] | None:
    """(path, media type, 'inline' | 'attachment') for one of this drop's files, or None."""
    if name not in {p.name for p in row.attachment_paths}:
        return None
    ext = _extension(name)
    media = MEDIA_TYPES.get(ext)
    path = locate(row.md_path.parent, name)
    if media is None or path is None:
        return None
    return path, media, "attachment" if ext == "zip" else "inline"
