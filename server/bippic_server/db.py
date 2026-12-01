"""SQLite storage for everything except the encrypted blobs (those are files on disk).

Nothing here is readable without the phones' keys: every *_enc / *_nonce column is
ciphertext made on a phone. The server only knows ids, sizes, owners and times.
"""
import sqlite3
import threading
import time
from pathlib import Path

SCHEMA = """
CREATE TABLE IF NOT EXISTS people (
    id          INTEGER PRIMARY KEY,
    name        TEXT NOT NULL,              -- shown to the family (chosen by the admin)
    created_at  INTEGER NOT NULL,
    seq         INTEGER NOT NULL DEFAULT 0  -- last change number, for /sync
);
CREATE TABLE IF NOT EXISTS devices (
    id           INTEGER PRIMARY KEY,
    person_id    INTEGER NOT NULL REFERENCES people(id),
    name         TEXT NOT NULL,
    token_hash   TEXT NOT NULL UNIQUE,      -- SHA-256 of a 32-byte random token
    created_at   INTEGER NOT NULL,
    last_seen_at INTEGER,
    revoked      INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS pairing_codes (
    code_hash   TEXT PRIMARY KEY,
    person_id   INTEGER NOT NULL REFERENCES people(id),
    expires_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS keys (           -- one row per person, all made on the phone
    person_id              INTEGER PRIMARY KEY REFERENCES people(id),
    master_key_enc         BLOB NOT NULL,   -- secretbox(MK, Argon2id(passphrase))
    master_key_nonce       BLOB NOT NULL,
    kek_salt               BLOB NOT NULL,
    kek_ops_limit          INTEGER NOT NULL,
    kek_mem_limit          INTEGER NOT NULL,
    recovery_master_key_enc   BLOB NOT NULL, -- secretbox(MK, recovery key)
    recovery_master_key_nonce BLOB NOT NULL,
    public_key             BLOB NOT NULL,   -- X25519, for sharing
    private_key_enc        BLOB NOT NULL,   -- secretbox(private key, MK)
    private_key_nonce      BLOB NOT NULL,
    created_at             INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS albums (
    id          INTEGER PRIMARY KEY,
    owner_id    INTEGER NOT NULL REFERENCES people(id),
    key_enc     BLOB NOT NULL,              -- secretbox(CK, MK)
    key_nonce   BLOB NOT NULL,
    meta_enc    BLOB NOT NULL,              -- secretbox(name, cover..., CK)
    meta_nonce  BLOB NOT NULL,
    deleted     INTEGER NOT NULL DEFAULT 0,
    seq         INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS objects (        -- encrypted blobs on disk
    id          TEXT PRIMARY KEY,           -- random hex, also the file name
    owner_id    INTEGER NOT NULL REFERENCES people(id),
    size        INTEGER NOT NULL DEFAULT 0,
    parts       INTEGER NOT NULL DEFAULT 0,
    complete    INTEGER NOT NULL DEFAULT 0,
    created_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS files (
    id            INTEGER PRIMARY KEY,
    owner_id      INTEGER NOT NULL REFERENCES people(id),
    album_id      INTEGER NOT NULL REFERENCES albums(id),
    content_id    TEXT REFERENCES objects(id),   -- NULL once deleted for good
    thumb_id      TEXT REFERENCES objects(id),
    key_enc       BLOB NOT NULL,            -- secretbox(FK, CK)
    key_nonce     BLOB NOT NULL,
    meta_enc      BLOB NOT NULL,            -- secretbox(date, GPS, name..., FK)
    meta_nonce    BLOB NOT NULL,
    dedup_hash    TEXT NOT NULL,            -- keyed BLAKE2b made on the phone
    favourite     INTEGER NOT NULL DEFAULT 0,
    trashed_at    INTEGER,
    deleted       INTEGER NOT NULL DEFAULT 0,
    seq           INTEGER NOT NULL,
    updated_at    INTEGER NOT NULL,
    UNIQUE(owner_id, dedup_hash)
);
CREATE TABLE IF NOT EXISTS members (       -- the family (accounts live in Immich + Pocket ID)
    immich_id   TEXT PRIMARY KEY,
    email       TEXT NOT NULL,
    name        TEXT NOT NULL,
    role        TEXT NOT NULL,              -- admin | adult | kid
    pocket_id   TEXT,
    status      TEXT NOT NULL,              -- active | removed
    created_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS invites (
    id          INTEGER PRIMARY KEY,
    code_hash   TEXT NOT NULL UNIQUE,
    inviter_id  TEXT NOT NULL,
    name        TEXT NOT NULL,
    role        TEXT NOT NULL,
    approved    INTEGER NOT NULL,           -- 1: made by the admin, no approval needed
    expires_at  INTEGER NOT NULL,
    used        INTEGER NOT NULL,
    created_at  INTEGER NOT NULL,
    videos      INTEGER NOT NULL DEFAULT 0  -- 1: a circle invite (photos + BipPlay videos, see bipplay_invite.py)
);
CREATE TABLE IF NOT EXISTS join_requests (
    id          INTEGER PRIMARY KEY,
    invite_id   INTEGER NOT NULL REFERENCES invites(id),
    name        TEXT NOT NULL,
    email       TEXT NOT NULL,
    role        TEXT NOT NULL,
    status      TEXT NOT NULL,              -- pending | approved | refused
    poll_hash   TEXT NOT NULL,
    immich_id   TEXT,
    pocket_id   TEXT,
    setup_done  INTEGER NOT NULL DEFAULT 0,  -- passkey made or password chosen (once)
    linked_existing INTEGER NOT NULL DEFAULT 0,  -- approved onto a photo account that existed before
    decided_by  TEXT,
    decided_at  INTEGER,
    created_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS tv_pairs (     -- a TV waiting for someone to link their profile
    code_hash   TEXT PRIMARY KEY,
    secret_hash TEXT NOT NULL,
    tv_name     TEXT NOT NULL,
    api_key     TEXT,                       -- read-only Immich key made by the phone; deleted once delivered
    name        TEXT,
    user_id     TEXT,
    role        TEXT,
    expires_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS kid_devices (  -- phones signed in with a kid's sign-in QR code (no email, no password)
    id          INTEGER PRIMARY KEY,
    immich_id   TEXT NOT NULL,              -- the kid's photo account
    key_id      TEXT,                       -- Immich's id of that phone's API key (to delete it)
    key_hash    TEXT NOT NULL UNIQUE,       -- SHA-256 of the key (the key itself is only on the phone)
    name        TEXT NOT NULL,              -- the phone's model, as it said
    created_at  INTEGER NOT NULL,
    revoked_at  INTEGER
);
CREATE INDEX IF NOT EXISTS files_sync ON files(owner_id, seq);
CREATE INDEX IF NOT EXISTS albums_sync ON albums(owner_id, seq);
"""


class Database:
    def __init__(self, path: Path):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.conn.row_factory = sqlite3.Row
        self.conn.execute("PRAGMA journal_mode=WAL")
        self.conn.execute("PRAGMA foreign_keys=ON")
        self.conn.executescript(SCHEMA)
        # Columns added after the first release (CREATE TABLE IF NOT EXISTS doesn't add them).
        cols = {r[1] for r in self.conn.execute("PRAGMA table_info(join_requests)")}
        if "linked_existing" not in cols:
            self.conn.execute("ALTER TABLE join_requests ADD COLUMN linked_existing INTEGER NOT NULL DEFAULT 0")
        if "videos" not in {r[1] for r in self.conn.execute("PRAGMA table_info(invites)")}:
            self.conn.execute("ALTER TABLE invites ADD COLUMN videos INTEGER NOT NULL DEFAULT 0")
        # Kids with no email (sign-in QR codes, see family.py): flags on invites, requests and members.
        for table, col, decl in (("invites", "kid_qr", "INTEGER NOT NULL DEFAULT 0"), ("invites", "kid_id", "TEXT"),
                                 ("join_requests", "qr_only", "INTEGER NOT NULL DEFAULT 0"),
                                 ("members", "qr_only", "INTEGER NOT NULL DEFAULT 0")):
            if col not in {r[1] for r in self.conn.execute(f"PRAGMA table_info({table})")}:
                self.conn.execute(f"ALTER TABLE {table} ADD COLUMN {col} {decl}")
        self.lock = threading.RLock()
        self.r = _Reader(self)

    def tx(self):
        """`with db.tx() as c:` runs one transaction, one at a time."""
        return _Tx(self)

    @staticmethod
    def next_seq(c: sqlite3.Connection, person_id: int) -> int:
        c.execute("UPDATE people SET seq = seq + 1 WHERE id = ?", (person_id,))
        return c.execute("SELECT seq FROM people WHERE id = ?", (person_id,)).fetchone()[0]


class _Rows:
    def __init__(self, rows: list):
        self.rows = rows

    def fetchone(self):
        return self.rows[0] if self.rows else None

    def fetchall(self) -> list:
        return self.rows


class _Reader:
    """`db.r.execute(...)`: a read outside a transaction, never mixed into another thread's one."""

    def __init__(self, db: "Database"):
        self.db = db

    def execute(self, sql: str, args: tuple = ()) -> _Rows:
        with self.db.lock:
            return _Rows(self.db.conn.execute(sql, args).fetchall())


class _Tx:
    def __init__(self, db: Database):
        self.db = db

    def __enter__(self) -> sqlite3.Connection:
        self.db.lock.acquire()
        self.db.conn.execute("BEGIN IMMEDIATE")
        return self.db.conn

    def __exit__(self, exc_type, exc, tb):
        try:
            self.db.conn.execute("COMMIT" if exc_type is None else "ROLLBACK")
        finally:
            self.db.lock.release()
        return False


def now() -> int:
    return int(time.time())
