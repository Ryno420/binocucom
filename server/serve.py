"""Production entry point used by the launcher: logs to <state_dir>/logs (off Drive), localhost only.

`tailscale serve` publishes 127.0.0.1:4545 on the tailnet with HTTPS. Never bind 0.0.0.0.
"""

from __future__ import annotations

import logging
import os
from logging.handlers import RotatingFileHandler

from binocucom.config import state_dir

HOST = "127.0.0.1"


def main() -> None:
    logs = state_dir() / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    handler = RotatingFileHandler(logs / "server.log", maxBytes=5_000_000, backupCount=3, encoding="utf-8")
    logging.basicConfig(
        level=logging.INFO,
        handlers=[handler],
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )

    import uvicorn

    port = int(os.environ.get("BINOCUCOM_PORT", "4545"))
    logging.getLogger("binocucom").info("starting on %s:%d", HOST, port)
    try:
        uvicorn.run("main:app", host=HOST, port=port, log_config=None, access_log=False)
    except BaseException:
        logging.getLogger("binocucom").exception("server stopped with an error")
        raise


if __name__ == "__main__":
    main()
