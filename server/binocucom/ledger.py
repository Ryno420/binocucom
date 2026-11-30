"""SQLite ledger of drops: idempotency by client_drop_id, crash recovery, transcription queue.

Lives in <state_dir>/ledger.db, never on Drive (SQLite on a sync folder corrupts).
Agents move files from inbox/ to inbox/done/, so the inbox itself can't be used to dedupe.

Schema 1 (M1): drops without voice.
Schema 2 (M2): adds job, hold_until, md_published, attempts for held voice notes.
"""

from __future__ import annotations

import json
import sqlite3
from contextlib import closing
from dataclasses import dataclass
from pathlib import Path

SCHEMA_VERSION = 2

_TABLE = """
CREATE TABLE IF NOT EXISTS drops (
    client_drop_id TEXT PRIMARY KEY,
    project        TEXT NOT NULL,
    status         TEXT NOT NULL,          -- 'writing' | 'stored'
    md_path        TEXT NOT NULL,          -- planned/final absolute path of the .md
    attachment_paths TEXT NOT NULL,        -- JSON list of planned/final absolute paths
    response       TEXT NOT NULL,          -- JSON body returned to the phone
    received_at    TEXT NOT NULL,
    transcription_status TEXT,             -- NULL (not voice) | 'pending' | 'done' | 'failed'
    job            TEXT,                   -- voice notes: JSON needed to write the .md later
    hold_until     REAL,                   -- voice notes: publish the .md by this time (unix seconds)
    md_published   INTEGER NOT NULL DEFAULT 1,
    attempts       INTEGER NOT NULL DEFAULT 0
)
"""
_INDEX = "CREATE INDEX IF NOT EXISTS drops_received ON drops (received_at)"

# Columns added after schema 1, in order.
_V2_COLUMNS = {
    "job": "TEXT",
    "hold_until": "REAL",
    "md_published": "INTEGER NOT NULL DEFAULT 1",
    "attempts": "INTEGER NOT NULL DEFAULT 0",
}


@dataclass(frozen=True)
class LedgerRow:
    client_drop_id: str
    project: str
    status: str
    md_path: Path
    attachment_paths: list[Path]
    response: dict
    received_at: str
    transcription_status: str | None
    job: dict | None
    hold_until: float | None
    md_published: bool
    attempts: int


class Ledger:
    def __init__(self, path: Path):
        self.path = path
        path.parent.mkdir(parents=True, exist_ok=True)
        with closing(self._connect()) as db:
            version = db.execute("PRAGMA user_version").fetchone()[0]
            if version > SCHEMA_VERSION:
                raise RuntimeError(f"{path} is from a newer server (schema {version})")
            db.execute("PRAGMA journal_mode=WAL")
            with db:
                db.execute(_TABLE)
                db.execute(_INDEX)
                # Upgrade in place. Checking each column makes a half-finished upgrade safe to rerun.
                have = {r["name"] for r in db.execute("PRAGMA table_info(drops)")}
                for column, definition in _V2_COLUMNS.items():
                    if column not in have:
                        db.execute(f"ALTER TABLE drops ADD COLUMN {column} {definition}")
                db.execute(f"PRAGMA user_version={SCHEMA_VERSION}")

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        return db

    @staticmethod
    def _row(r: sqlite3.Row) -> LedgerRow:
        return LedgerRow(
            client_drop_id=r["client_drop_id"],
            project=r["project"],
            status=r["status"],
            md_path=Path(r["md_path"]),
            attachment_paths=[Path(p) for p in json.loads(r["attachment_paths"])],
            response=json.loads(r["response"]),
            received_at=r["received_at"],
            transcription_status=r["transcription_status"],
            job=json.loads(r["job"]) if r["job"] else None,
            hold_until=r["hold_until"],
            md_published=bool(r["md_published"]),
            attempts=r["attempts"],
        )

    def _query(self, sql: str, args: tuple | list = ()) -> list[LedgerRow]:
        with closing(self._connect()) as db:
            return [self._row(r) for r in db.execute(sql, args).fetchall()]

    def _execute(self, sql: str, args: tuple | list = ()) -> None:
        with closing(self._connect()) as db, db:
            db.execute(sql, args)

    def get(self, client_drop_id: str) -> LedgerRow | None:
        rows = self._query("SELECT * FROM drops WHERE client_drop_id = ?", (client_drop_id,))
        return rows[0] if rows else None

    def begin(self, client_drop_id: str, project: str, md_path: Path,
              attachment_paths: list[Path], response: dict, received_at: str,
              job: dict | None = None) -> None:
        """Record the plan before touching the inbox, so a crash can be cleaned up."""
        self._execute(
            "INSERT INTO drops (client_drop_id, project, status, md_path, attachment_paths,"
            " response, received_at, job) VALUES (?, ?, 'writing', ?, ?, ?, ?, ?)",
            (client_drop_id, project, str(md_path), json.dumps([str(p) for p in attachment_paths]),
             json.dumps(response), received_at, json.dumps(job) if job else None),
        )

    def mark_stored(self, client_drop_id: str) -> None:
        self._execute("UPDATE drops SET status = 'stored' WHERE client_drop_id = ?", (client_drop_id,))

    def mark_held(self, client_drop_id: str, hold_until: float) -> None:
        """A voice note's files are safe; its .md comes after transcription (or at hold_until)."""
        self._execute(
            "UPDATE drops SET status = 'stored', transcription_status = 'pending', hold_until = ?,"
            " md_published = 0 WHERE client_drop_id = ?",
            (hold_until, client_drop_id),
        )

    def mark_published(self, client_drop_id: str, transcription_status: str) -> None:
        self._execute(
            "UPDATE drops SET md_published = 1, transcription_status = ? WHERE client_drop_id = ?",
            (transcription_status, client_drop_id),
        )

    def bump_attempts(self, client_drop_id: str) -> int:
        with closing(self._connect()) as db, db:
            db.execute("UPDATE drops SET attempts = attempts + 1 WHERE client_drop_id = ?", (client_drop_id,))
            r = db.execute("SELECT attempts FROM drops WHERE client_drop_id = ?", (client_drop_id,)).fetchone()
        return r[0] if r else 0

    def forget(self, client_drop_id: str) -> None:
        self._execute("DELETE FROM drops WHERE client_drop_id = ?", (client_drop_id,))

    def unfinished(self) -> list[LedgerRow]:
        return self._query("SELECT * FROM drops WHERE status = 'writing'")

    def pending_transcriptions(self) -> list[LedgerRow]:
        """Oldest first."""
        return self._query(
            "SELECT * FROM drops WHERE status = 'stored' AND transcription_status = 'pending'"
            " ORDER BY received_at, rowid"
        )

    def recent(self, project: str | None, limit: int) -> list[LedgerRow]:
        sql = "SELECT * FROM drops WHERE status = 'stored'"
        args: list = []
        if project is not None:
            sql += " AND project = ?"
            args.append(project)
        sql += " ORDER BY received_at DESC, rowid DESC LIMIT ?"
        args.append(limit)
        return self._query(sql, args)
