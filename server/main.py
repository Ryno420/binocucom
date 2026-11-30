"""Uvicorn entry point: `python -m uvicorn main:app --host 127.0.0.1 --port 4545` from server/.

The launcher (scripts/run_server.ps1) waits for this file to exist before starting,
because it lives on Google Drive, which mounts only after the user logs in.
"""

from binocucom.app import create_app

app = create_app()
