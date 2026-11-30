"""Links a TV from the server itself, for the install helper (no QR code needed).

    python -m bippic_server.tvlink "Living room"     -> prints a new TV token on stdout

The helper hands the token straight to the BipPic TV app over adb (home network only); it is
never shown or logged. The admin can rename or unlink any TV from the phone (Family → TVs).
"""
import os
import sys
from pathlib import Path

from .db import Database
from .tvfeed import SCHEMA, link_tv_device


def main() -> None:
    name = (sys.argv[1] if len(sys.argv) > 1 else "TV").strip()[:40] or "TV"
    db = Database(Path(os.environ.get("BIPPIC_DATA", "/data")) / "bippic.db")
    with db.lock:
        db.conn.executescript(SCHEMA)
    sys.stdout.write(link_tv_device(db, name, "server"))


if __name__ == "__main__":
    main()
