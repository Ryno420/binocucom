# Binocucom server API (v0.5.0)

Base URL: `https://your-pc.your-tailnet.ts.net` (via `tailscale serve`). Every call except bare `/health` needs
`Authorization: Bearer <token>`. JSON in UTF-8. Server code: `server/binocucom/`.

## Errors

Error bodies are `{"detail": {"code": "<code>", "message": "<human text>"}}` (FastAPI's own 401/422 may use a
plain `detail` string or list; treat any non-object `detail` as "unknown"). The phone decides by **status code**:

| Status | Meaning | Outbox action |
|---|---|---|
| 200 / 201 | Stored (200 = this `client_drop_id` was already stored; same body) | mark `sent`, delete private copies |
| 401 | Token wrong or missing | **pause the whole outbox**, show "pair again". Not a per-drop failure |
| 400, 404, 411, 413, 415, 422 | This drop can never succeed as sent | `failed_permanent` + show `message` |
| 408, 409, 425, 429, 5xx, 503, network error, timeout | Try again later | keep `pending`, retry with backoff |

503 codes: `drive_not_ready` (project folder not mounted yet), `write_failed` (disk/Drive error).

## GET /health
No token: `{"ok": true}`. Valid token: adds `version`, `projects` (id -> mounted), `transcriptions_waiting`, and
`whisper`: `not_installed` | `model_missing` | `ready` | `cuda` | `cpu` (the last two while the model is
loaded). Wrong token: 401.

## GET /projects
`{"projects": [{"id", "name", "default_usage", "available", "has_builds"}]}`. The phone replaces its list
with this one (server is truth).

## POST /drops
`multipart/form-data`, **with `Content-Length`** (411 without; OkHttp sets it when every part has a known
length, so build file parts from files, not streams). Max 100 MB total (413), max 10 files.

Parts:
- `meta` (text field, JSON, max 1 MB):
  ```json
  {
    "client_drop_id": "6c8f3b2e-9b2a-4c14-9a4e-5d8f0f9d1b20",
    "project": "deadfit",
    "created": "2026-11-28T20:15:00-05:00",
    "type": "bug",
    "tags": ["bug", "ui"],
    "text": "Mini-player bar clips near the bezel",
    "transcribe": false
  }
  ```
  - `transcribe` (default `false`): `true` for a voice note recorded in the app. Its `.m4a` files are
    transcribed on the PC (see "Voice notes"). Shared audio files are not.
  - `client_drop_id`: UUID made **once, when the drop is captured**, stored in Room, reused on every retry.
  - `created`: capture time, ISO 8601 **with offset** (use `OffsetDateTime.now()`), not send time.
  - `type`: `note` | `bug` | `idea` | `ref` | `link` (default `note`).
  - `tags`: up to 10 of `[a-z0-9-]{1,24}`.
  - `text`: up to 100,000 chars. A drop needs text or at least one file.
- `files` (0-10 file parts): the part's filename must end in an allowed extension:
  `png jpg jpeg webp gif m4a mp4 pdf txt zip` (415 otherwise). Only the extension is used; the server picks
  the stored name. The original name is kept in frontmatter as `original_names`.

Response (201 first time, 200 on repeat):
```json
{
  "client_drop_id": "6c8f3b2e-...",
  "project": "deadfit",
  "file": "2026-11-28_201500_mini-player-bar-clips-near-the-bezel_6c8f.md",
  "attachments": ["2026-11-28_201500_mini-player-bar-clips-near-the-bezel_6c8f.png"],
  "received_at": "2026-11-28T20:15:04-05:00"
}
```

## GET /drops/recent?project=<id>&limit=20
`{"drops": [<the POST response> + "transcription_status": null]}`, newest first. `limit` 1-100.
Unknown project: 404. `transcription_status`: `null` (not a voice note), `pending`, `done`, `failed`.

## Voice notes
The POST answers as soon as the audio is saved. The `.md` is written **once**:
- transcript ready within 3 minutes: `.md` has `transcription_status: done` and a `## Transcript` section;
- otherwise (slow, or no speech engine installed): `.md` has `transcription_status: pending`, and the
  transcript arrives later as `<base>.transcript.md` (frontmatter `transcript_of: "<base>.md"`);
- after 3 failed attempts: `failed` (in whichever of the two files is still to be written).

The PC keeps a private audio copy in `%LOCALAPPDATA%\Binocucom\audio_jobs\` until it's done, so agents
moving files to `done/` doesn't break a pending job.

## GET /builds
`{"builds": [{"project", "project_name", "filename", "version", "size", "modified", "sha256"}]}`, newest first.
Top-level `.apk` files only, newest 5 per project, files changed in the last 30 s are skipped. `version` comes
from the filename (may be `null`). `sha256` is `null` until that file has been downloaded once.

## GET /builds/{project}/{filename}
The APK (`Content-Length`, range requests supported). Only names that `/builds` lists: otherwise 404
`unknown_build`. 503 `drive_not_ready` if the project folder isn't mounted.

## What lands on disk
`<project>/inbox/<file>.md` plus attachments sharing its base name (`<base>.png`, `<base>_2.pdf`, ...).
Attachments are written first, the `.md` last; nothing in `inbox/` is ever rewritten. `inbox/.staging/` (temp
parts) and `inbox/.gdignore` are the server's; agents ignore them.

## WS /remote/ws
WebSocket trackpad & keyboard bridge (`Authorization: Bearer <token>` on handshake; rejected with close `1008` if missing or invalid).
Close codes: `1008` bad/missing token; `4403` remote control is switched off on the PC (kill switch, also closes
an open session within about a second); `4408` closed after 2 hours with no input (pings don't count).
Kill switch (run on parzival, from `server/` with the venv python): `python -m binocucom.token_cli remote-off` /
`remote-on` / `remote-status` (flag file `<state_dir>/remote_off`). Sessions are logged (open / end / idle / off).
Security note: this route gives the token holder full mouse and keyboard on the logged-in desktop (not the lock
screen). Lost phone: `remote-off`, then `rotate`.
Text JSON frames (max 2048 bytes):
- `{"t":"m","dx":int,"dy":int}` — relative mouse move (clamped `±500`)
- `{"t":"c","b":"left"|"right"|"middle"}` — click (down + up)
- `{"t":"d","b":"left"|"right"|"middle"}` — button down
- `{"t":"u","b":"left"|"right"|"middle"}` — button up (all held buttons auto-release on disconnect)
- `{"t":"s","dx":int,"dy":int}` — scroll wheel (`dy` vertical, `dx` horizontal, Windows wheel units, clamped `±1200`)
- `{"t":"txt","s":str}` — Unicode text entry (`1..512` chars; `\n` -> Return, `\t` -> Tab, otherwise UTF-16 `KEYEVENTF_UNICODE`)
- `{"t":"k","k":str,"m"?:[str]}` — key tap (`enter`, `backspace`, `tab`, `escape`, `space`, `delete`, `home`, `end`, `pageup`, `pagedown`, `left`, `up`, `right`, `down`, `win`, `vol_up`, `vol_down`, `vol_mute`, `play_pause`, `a`-`z`, `0`-`9`, `f1`-`f12`) with optional modifiers (`ctrl`, `shift`, `alt`, `win`)
- `{"t":"p"}` — ping; server replies `{"t":"p"}`
