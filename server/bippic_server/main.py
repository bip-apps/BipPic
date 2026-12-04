"""BipPic home server.

Stores what the phones send: encrypted blobs and encrypted keys/metadata. It can't read
any of it (see docs/DESIGN.md). It knows people, devices, sizes, times and ownership.

Run: uvicorn --factory bippic_server.main:build_app  (env: BIPPIC_ADMIN_TOKEN, BIPPIC_DATA)
"""
import base64
import binascii
import hashlib
import hmac
import os
import re
import secrets
import shutil
import threading
import time
from pathlib import Path
from typing import Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel, Field

from .db import Database, now
from .family import FamilyConfig, family_router, tls_fingerprint
from .bipplay_invite import BipPlay, bipplay_router
from .family_videos import family_videos_router
from .public_get import public_get_router
from .circles import circles_enabled
from .share_gateway import share_router
from .friends import friends_router
from .privacy import privacy_router
from .web import WebMiddleware, web_router
from .maps import MapMaker

VERSION = (Path(__file__).parent / "VERSION").read_text().strip()

MAX_PART = 16 * 1024 * 1024          # one upload part (the phone sends 4 MiB + overhead)
MAX_PARTS = 20_000                   # 20 000 x 16 MiB: far above any phone video
MAX_BLOB_FIELD = 64 * 1024           # an encrypted key / metadata JSON (base64-decoded)
TRASH_DAYS = 30
ABANDONED_UPLOAD_DAYS = 7
PAIRING_MINUTES = 10
CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"   # no 0/O, 1/I/L
OBJECT_ID = re.compile(r"^[0-9a-f]{32}$")


# ---------- helpers ----------

def sha256(text: str) -> str:
    return hashlib.sha256(text.encode()).hexdigest()


def b64(data: Optional[bytes]) -> Optional[str]:
    return None if data is None else base64.b64encode(data).decode()


def unb64(value: str, field: str, exact: Optional[int] = None) -> bytes:
    try:
        raw = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError):
        raise HTTPException(422, f"{field}: not base64")
    if exact is not None and len(raw) != exact:
        raise HTTPException(422, f"{field}: must be {exact} bytes")
    if not raw or len(raw) > MAX_BLOB_FIELD:
        raise HTTPException(422, f"{field}: bad length")
    return raw


class Sealed(BaseModel):
    """Ciphertext + nonce made by libsodium secretbox on the phone (base64)."""
    enc: str = Field(max_length=MAX_BLOB_FIELD * 2)
    nonce: str = Field(max_length=64)

    def raw(self, field: str) -> tuple[bytes, bytes]:
        return unb64(self.enc, f"{field}.enc"), unb64(self.nonce, f"{field}.nonce", 24)


# ---------- request bodies ----------

class NewPerson(BaseModel):
    name: str = Field(min_length=1, max_length=40)


class PairRequest(BaseModel):
    code: str = Field(min_length=4, max_length=16)
    device_name: str = Field(min_length=1, max_length=60)


class KeyAttributes(BaseModel):
    master_key: Sealed
    kek_salt: str
    kek_ops_limit: int = Field(ge=1, le=1_000)
    kek_mem_limit: int = Field(ge=8 * 1024 * 1024, le=4 * 1024 * 1024 * 1024)
    recovery_master_key: Sealed
    public_key: str
    private_key: Sealed


class NewAlbum(BaseModel):
    key: Sealed
    meta: Sealed


class AlbumUpdate(BaseModel):
    meta: Sealed


class NewFile(BaseModel):
    album_id: int
    content_id: str
    thumb_id: str
    key: Sealed
    meta: Sealed
    dedup_hash: str = Field(pattern=r"^[0-9a-f]{64}$")


class FileUpdate(BaseModel):
    favourite: Optional[bool] = None
    meta: Optional[Sealed] = None
    album_id: Optional[int] = None   # moving needs the file key wrapped for the new album
    key: Optional[Sealed] = None


class CompleteUpload(BaseModel):
    parts: int = Field(ge=1, le=MAX_PARTS)


# ---------- app ----------

def create_app(data_dir: Path, admin_token: str, family: Optional[FamilyConfig] = None,
               bipplay: Optional[tuple[str, str] | BipPlay] = None) -> FastAPI:
    """[bipplay]: (BipPlay server's internal address, its invite-page token), or the link itself (tests),
    for /join/bipplay/… and circle invites."""
    if len(admin_token) < 32:
        raise RuntimeError("BIPPIC_ADMIN_TOKEN must be at least 32 characters")
    admin_hash = sha256(admin_token)
    db = Database(data_dir / "bippic.db")
    objects_dir = data_dir / "objects"
    uploads_dir = data_dir / "uploads"
    objects_dir.mkdir(parents=True, exist_ok=True)
    uploads_dir.mkdir(parents=True, exist_ok=True)

    # Wrong pairing codes: after 5 in a row, pairing pauses for a minute (codes are 8 letters
    # and live 10 minutes, so guessing is hopeless).
    pair_guard = {"fails": 0, "until": 0.0}
    pair_lock = threading.Lock()

    app = FastAPI(title="BipPic", version=VERSION, docs_url=None, redoc_url=None, openapi_url=None)
    app.state.db = db
    # The web viewer's headers and its forwarding to allowed routes (web.py); the service is set up below.
    web_ref: list = []
    app.add_middleware(WebMiddleware, service_ref=web_ref)
    if bipplay is not None:
        videos = bipplay if isinstance(bipplay, BipPlay) else BipPlay(*bipplay)
        if len(videos.token) < 32:
            raise RuntimeError("BIPPIC_BIPPLAY_INVITE_TOKEN must be at least 32 characters")
        app.include_router(bipplay_router(videos))
        if family is not None:
            family.videos = videos          # "Photos and videos" invites (one QR code for both apps)
    # The "for friends" download page (clean builds only, from <data>/app/public).
    app.include_router(public_get_router(data_dir / "app" / "public"))
    if family is not None:
        fam = family_router(db, family)
        app.include_router(fam)
        app.state.tv = fam.tv_service
        app.state.digest = fam.digest_service
        if bipplay is not None:
            # "Our videos" in BipPlay: the family TV set's videos, for BipPlay's server only (private
            # network + the shared token; refused through any proxy, see family_videos.py).
            app.include_router(family_videos_router(fam.tv_service, videos.token))
        if family.circles:
            # Circles (public apps): links for people outside the family, /circles and /s/<token>.
            shares = share_router(db, family, fam.member_dep, data_dir / "shares", background=family.circles_background)
            app.include_router(shares)
            app.state.shares = shares
            # Friends (circles step 2): a gateway for people invited as Friends (/friends/..., /family/friends).
            # Their copies are sealed with a key derived from the admin token (never in the data folder).
            friends = friends_router(db, family, fam.member_dep, data_dir / "friends", admin_token,
                                     background=family.circles_background)
            app.include_router(friends)
            app.state.friends = friends
        # Privacy check (both builds): one read-only summary of "where do I stand?" (privacy.py).
        app.include_router(privacy_router(db, family, fam.member_dep))
        # The web viewer (both builds): /web, for relatives with no Android phone (web.py). Family data only.
        web = web_router(db, family, fam.web_hooks, admin_token)
        app.include_router(web)
        app.state.web = web.web_service
        web_ref.append(web.web_service)

    def object_path(oid: str) -> Path:
        return objects_dir / oid[:2] / oid

    # ----- auth -----

    def bearer(authorization: Optional[str]) -> str:
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(401, "missing token")
        return authorization[7:].strip()

    def admin(authorization: Optional[str] = Header(None)) -> None:
        if not hmac.compare_digest(sha256(bearer(authorization)), admin_hash):
            raise HTTPException(401, "bad token")

    def device(authorization: Optional[str] = Header(None)) -> dict:
        token_hash = sha256(bearer(authorization))
        row = db.r.execute(
            "SELECT id, person_id FROM devices WHERE token_hash = ? AND revoked = 0", (token_hash,)
        ).fetchone()
        if row is None:
            raise HTTPException(401, "bad token")
        db.r.execute("UPDATE devices SET last_seen_at = ? WHERE id = ?", (now(), row["id"]))
        return {"device_id": row["id"], "person_id": row["person_id"]}

    def new_pairing_code(c, person_id: int) -> dict:
        code = "".join(secrets.choice(CODE_ALPHABET) for _ in range(8))
        expires = now() + PAIRING_MINUTES * 60
        c.execute("DELETE FROM pairing_codes WHERE person_id = ? OR expires_at < ?", (person_id, now()))
        c.execute("INSERT INTO pairing_codes VALUES (?, ?, ?)", (sha256(code), person_id, expires))
        return {"pairing_code": code, "expires_at": expires}

    # ----- health -----

    @app.get("/health")
    def health():
        return {"status": "ok", "version": VERSION}

    # ----- admin: people and pairing codes -----

    @app.post("/admin/people", dependencies=[Depends(admin)])
    def create_person(body: NewPerson):
        with db.tx() as c:
            pid = c.execute("INSERT INTO people (name, created_at) VALUES (?, ?)",
                            (body.name.strip(), now())).lastrowid
            return {"person_id": pid, **new_pairing_code(c, pid)}

    @app.get("/admin/people", dependencies=[Depends(admin)])
    def list_people():
        rows = db.r.execute(
            "SELECT p.id, p.name, COUNT(d.id) AS devices FROM people p "
            "LEFT JOIN devices d ON d.person_id = p.id AND d.revoked = 0 GROUP BY p.id").fetchall()
        return [dict(r) for r in rows]

    @app.post("/admin/people/{person_id}/pairing-code", dependencies=[Depends(admin)])
    def pairing_code(person_id: int):
        with db.tx() as c:
            if c.execute("SELECT 1 FROM people WHERE id = ?", (person_id,)).fetchone() is None:
                raise HTTPException(404, "no such person")
            return new_pairing_code(c, person_id)

    # ----- pairing a device -----

    @app.post("/pair")
    def pair(body: PairRequest):
        with pair_lock:
            if time.monotonic() < pair_guard["until"]:
                raise HTTPException(429, "too many wrong codes, wait a minute")
        code = body.code.strip().upper().replace(" ", "").replace("-", "")
        with db.tx() as c:
            row = c.execute("SELECT person_id FROM pairing_codes WHERE code_hash = ? AND expires_at >= ?",
                            (sha256(code), now())).fetchone()
            if row is None:
                with pair_lock:
                    pair_guard["fails"] += 1
                    if pair_guard["fails"] >= 5:
                        pair_guard["fails"], pair_guard["until"] = 0, time.monotonic() + 60
                raise HTTPException(403, "wrong or expired code")
            c.execute("DELETE FROM pairing_codes WHERE code_hash = ?", (sha256(code),))   # one use
            token = secrets.token_urlsafe(32)
            did = c.execute(
                "INSERT INTO devices (person_id, name, token_hash, created_at) VALUES (?, ?, ?, ?)",
                (row["person_id"], body.device_name.strip(), sha256(token), now())).lastrowid
        with pair_lock:
            pair_guard["fails"] = 0
        return {"token": token, "person_id": row["person_id"], "device_id": did}

    # ----- me, devices -----

    @app.get("/me")
    def me(d: dict = Depends(device)):
        pid = d["person_id"]
        person = db.r.execute("SELECT id, name FROM people WHERE id = ?", (pid,)).fetchone()
        devices = db.r.execute(
            "SELECT id, name, created_at, last_seen_at FROM devices WHERE person_id = ? AND revoked = 0",
            (pid,)).fetchall()
        used = db.r.execute("SELECT COALESCE(SUM(size), 0) FROM objects WHERE owner_id = ? AND complete = 1",
                               (pid,)).fetchone()[0]
        count = db.r.execute("SELECT COUNT(*) FROM files WHERE owner_id = ? AND deleted = 0",
                                (pid,)).fetchone()[0]
        has_keys = db.r.execute("SELECT 1 FROM keys WHERE person_id = ?", (pid,)).fetchone() is not None
        return {"person_id": pid, "name": person["name"], "device_id": d["device_id"],
                "devices": [dict(r) for r in devices], "bytes_used": used, "files": count,
                "keys_set": has_keys, "server_version": VERSION}

    @app.delete("/devices/{device_id}")
    def revoke_device(device_id: int, d: dict = Depends(device)):
        with db.tx() as c:
            n = c.execute("UPDATE devices SET revoked = 1 WHERE id = ? AND person_id = ?",
                          (device_id, d["person_id"])).rowcount
        if n == 0:
            raise HTTPException(404, "no such device")
        return {"ok": True}

    # ----- keys (set once, by the person's first phone) -----

    @app.put("/keys")
    def set_keys(body: KeyAttributes, d: dict = Depends(device)):
        mk, mk_n = body.master_key.raw("master_key")
        rmk, rmk_n = body.recovery_master_key.raw("recovery_master_key")
        pk, pk_n = body.private_key.raw("private_key")
        salt = unb64(body.kek_salt, "kek_salt", 16)
        public = unb64(body.public_key, "public_key", 32)
        with db.tx() as c:
            if c.execute("SELECT 1 FROM keys WHERE person_id = ?", (d["person_id"],)).fetchone():
                raise HTTPException(409, "keys already set")
            c.execute("INSERT INTO keys VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                      (d["person_id"], mk, mk_n, salt, body.kek_ops_limit, body.kek_mem_limit,
                       rmk, rmk_n, public, pk, pk_n, now()))
        return {"ok": True}

    @app.get("/keys")
    def get_keys(d: dict = Depends(device)):
        r = db.r.execute("SELECT * FROM keys WHERE person_id = ?", (d["person_id"],)).fetchone()
        if r is None:
            raise HTTPException(404, "no keys yet")
        return {
            "master_key": {"enc": b64(r["master_key_enc"]), "nonce": b64(r["master_key_nonce"])},
            "kek_salt": b64(r["kek_salt"]), "kek_ops_limit": r["kek_ops_limit"],
            "kek_mem_limit": r["kek_mem_limit"],
            "recovery_master_key": {"enc": b64(r["recovery_master_key_enc"]),
                                    "nonce": b64(r["recovery_master_key_nonce"])},
            "public_key": b64(r["public_key"]),
            "private_key": {"enc": b64(r["private_key_enc"]), "nonce": b64(r["private_key_nonce"])},
        }

    @app.get("/people/{person_id}/public-key")
    def public_key(person_id: int, d: dict = Depends(device)):
        r = db.r.execute("SELECT public_key FROM keys WHERE person_id = ?", (person_id,)).fetchone()
        if r is None:
            raise HTTPException(404, "no key")
        return {"person_id": person_id, "public_key": b64(r["public_key"])}

    # ----- albums -----

    def own_album(c, album_id: int, pid: int):
        r = c.execute("SELECT * FROM albums WHERE id = ? AND owner_id = ? AND deleted = 0",
                      (album_id, pid)).fetchone()
        if r is None:
            raise HTTPException(404, "no such album")
        return r

    @app.post("/albums")
    def create_album(body: NewAlbum, d: dict = Depends(device)):
        key, key_n = body.key.raw("key")
        meta, meta_n = body.meta.raw("meta")
        with db.tx() as c:
            seq = db.next_seq(c, d["person_id"])
            aid = c.execute(
                "INSERT INTO albums (owner_id, key_enc, key_nonce, meta_enc, meta_nonce, seq, updated_at) "
                "VALUES (?,?,?,?,?,?,?)", (d["person_id"], key, key_n, meta, meta_n, seq, now())).lastrowid
        return {"id": aid, "seq": seq}

    @app.patch("/albums/{album_id}")
    def update_album(album_id: int, body: AlbumUpdate, d: dict = Depends(device)):
        meta, meta_n = body.meta.raw("meta")
        with db.tx() as c:
            own_album(c, album_id, d["person_id"])
            seq = db.next_seq(c, d["person_id"])
            c.execute("UPDATE albums SET meta_enc = ?, meta_nonce = ?, seq = ?, updated_at = ? WHERE id = ?",
                      (meta, meta_n, seq, now(), album_id))
        return {"id": album_id, "seq": seq}

    @app.delete("/albums/{album_id}")
    def delete_album(album_id: int, d: dict = Depends(device)):
        with db.tx() as c:
            own_album(c, album_id, d["person_id"])
            if c.execute("SELECT 1 FROM files WHERE album_id = ? AND deleted = 0", (album_id,)).fetchone():
                raise HTTPException(409, "album is not empty")
            seq = db.next_seq(c, d["person_id"])
            c.execute("UPDATE albums SET deleted = 1, seq = ?, updated_at = ? WHERE id = ?",
                      (seq, now(), album_id))
        return {"id": album_id, "seq": seq}

    # ----- uploads: encrypted blobs, in parts that can be resent -----

    def own_object(c, oid: str, pid: int):
        if not OBJECT_ID.match(oid):
            raise HTTPException(404, "no such upload")
        r = c.execute("SELECT * FROM objects WHERE id = ? AND owner_id = ?", (oid, pid)).fetchone()
        if r is None:
            raise HTTPException(404, "no such upload")
        return r

    @app.post("/uploads")
    def start_upload(d: dict = Depends(device)):
        oid = secrets.token_hex(16)
        with db.tx() as c:
            c.execute("INSERT INTO objects (id, owner_id, created_at) VALUES (?, ?, ?)",
                      (oid, d["person_id"], now()))
        (uploads_dir / oid).mkdir()
        return {"id": oid, "max_part_bytes": MAX_PART}

    @app.get("/uploads/{oid}")
    def upload_status(oid: str, d: dict = Depends(device)):
        r = own_object(db.r, oid, d["person_id"])
        parts = [] if r["complete"] else sorted(
            int(p.name) for p in (uploads_dir / oid).iterdir() if not p.name.endswith(".tmp"))
        return {"id": oid, "complete": bool(r["complete"]), "parts_received": parts, "size": r["size"]}

    @app.put("/uploads/{oid}/parts/{n}")
    async def upload_part(oid: str, n: int, request: Request, d: dict = Depends(device)):
        r = own_object(db.r, oid, d["person_id"])
        if r["complete"]:
            raise HTTPException(409, "upload already complete")
        if not 0 <= n < MAX_PARTS:
            raise HTTPException(422, "bad part number")
        declared = request.headers.get("content-length")
        if declared is not None and int(declared) > MAX_PART:
            raise HTTPException(413, "part too large")
        tmp = uploads_dir / oid / f"{n:06d}.tmp"
        size = 0
        with open(tmp, "wb") as f:
            async for chunk in request.stream():
                size += len(chunk)
                if size > MAX_PART:
                    f.close()
                    tmp.unlink(missing_ok=True)
                    raise HTTPException(413, "part too large")
                f.write(chunk)
        if size == 0:
            tmp.unlink(missing_ok=True)
            raise HTTPException(422, "empty part")
        os.replace(tmp, uploads_dir / oid / f"{n:06d}")   # a resent part replaces the old one
        return {"part": n, "size": size}

    @app.post("/uploads/{oid}/complete")
    def complete_upload(oid: str, body: CompleteUpload, d: dict = Depends(device)):
        with db.tx() as c:
            r = own_object(c, oid, d["person_id"])
            if r["complete"]:
                return {"id": oid, "size": r["size"]}
            part_dir = uploads_dir / oid
            have = sorted(int(p.name) for p in part_dir.iterdir() if not p.name.endswith(".tmp"))
            if have != list(range(body.parts)):
                missing = sorted(set(range(body.parts)) - set(have))
                raise HTTPException(409, {"error": "parts missing", "missing": missing[:100]})
            dest = object_path(oid)
            dest.parent.mkdir(exist_ok=True)
            tmp = dest.with_suffix(".tmp")
            with open(tmp, "wb") as out:
                for n in have:
                    with open(part_dir / f"{n:06d}", "rb") as part:
                        shutil.copyfileobj(part, out, 1024 * 1024)
                out.flush()
                os.fsync(out.fileno())
            os.replace(tmp, dest)
            size = dest.stat().st_size
            c.execute("UPDATE objects SET complete = 1, size = ?, parts = ? WHERE id = ?",
                      (size, body.parts, oid))
        shutil.rmtree(part_dir, ignore_errors=True)
        return {"id": oid, "size": size}

    # ----- files -----

    def own_file(c, file_id: int, pid: int):
        r = c.execute("SELECT * FROM files WHERE id = ? AND owner_id = ? AND deleted = 0",
                      (file_id, pid)).fetchone()
        if r is None:
            raise HTTPException(404, "no such file")
        return r

    @app.post("/files")
    def create_file(body: NewFile, d: dict = Depends(device)):
        pid = d["person_id"]
        key, key_n = body.key.raw("key")
        meta, meta_n = body.meta.raw("meta")
        if body.content_id == body.thumb_id:
            raise HTTPException(422, "content and thumbnail must be different uploads")
        with db.tx() as c:
            own_album(c, body.album_id, pid)
            for oid in (body.content_id, body.thumb_id):
                if not own_object(c, oid, pid)["complete"]:
                    raise HTTPException(409, f"upload {oid} not complete")
                if c.execute("SELECT 1 FROM files WHERE content_id = ? OR thumb_id = ?", (oid, oid)).fetchone():
                    raise HTTPException(409, f"upload {oid} already used")
            dup = c.execute("SELECT id FROM files WHERE owner_id = ? AND dedup_hash = ?",
                            (pid, body.dedup_hash)).fetchone()
            if dup:
                raise HTTPException(409, {"error": "already backed up", "file_id": dup["id"]})
            seq = db.next_seq(c, pid)
            fid = c.execute(
                "INSERT INTO files (owner_id, album_id, content_id, thumb_id, key_enc, key_nonce, meta_enc, "
                "meta_nonce, dedup_hash, seq, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                (pid, body.album_id, body.content_id, body.thumb_id, key, key_n, meta, meta_n,
                 body.dedup_hash, seq, now())).lastrowid
        return {"id": fid, "seq": seq}

    @app.get("/files/exists")
    def file_exists(dedup_hash: str, d: dict = Depends(device)):
        r = db.r.execute("SELECT id FROM files WHERE owner_id = ? AND dedup_hash = ?",
                            (d["person_id"], dedup_hash)).fetchone()
        return {"exists": r is not None, "file_id": r["id"] if r else None}

    @app.patch("/files/{file_id}")
    def update_file(file_id: int, body: FileUpdate, d: dict = Depends(device)):
        pid = d["person_id"]
        if (body.album_id is None) != (body.key is None):
            raise HTTPException(422, "moving to another album needs album_id and key together")
        with db.tx() as c:
            own_file(c, file_id, pid)
            sets, args = [], []
            if body.favourite is not None:
                sets.append("favourite = ?"); args.append(int(body.favourite))
            if body.meta is not None:
                meta, meta_n = body.meta.raw("meta")
                sets += ["meta_enc = ?", "meta_nonce = ?"]; args += [meta, meta_n]
            if body.album_id is not None:
                own_album(c, body.album_id, pid)
                key, key_n = body.key.raw("key")
                sets += ["album_id = ?", "key_enc = ?", "key_nonce = ?"]; args += [body.album_id, key, key_n]
            if not sets:
                raise HTTPException(422, "nothing to change")
            seq = db.next_seq(c, pid)
            c.execute(f"UPDATE files SET {', '.join(sets)}, seq = ?, updated_at = ? WHERE id = ?",
                      (*args, seq, now(), file_id))
        return {"id": file_id, "seq": seq}

    def set_trash(file_id: int, pid: int, trashed: bool):
        with db.tx() as c:
            own_file(c, file_id, pid)
            seq = db.next_seq(c, pid)
            c.execute("UPDATE files SET trashed_at = ?, seq = ?, updated_at = ? WHERE id = ?",
                      (now() if trashed else None, seq, now(), file_id))
        return {"id": file_id, "seq": seq}

    @app.post("/files/{file_id}/trash")
    def trash(file_id: int, d: dict = Depends(device)):
        return set_trash(file_id, d["person_id"], True)

    @app.post("/files/{file_id}/restore")
    def restore(file_id: int, d: dict = Depends(device)):
        return set_trash(file_id, d["person_id"], False)

    def erase(c, row) -> int:
        """Delete a file's blobs for good; keep a tombstone so other phones learn of it."""
        seq = db.next_seq(c, row["owner_id"])
        c.execute("UPDATE files SET deleted = 1, key_enc = x'00', meta_enc = x'00', content_id = NULL, thumb_id = NULL, seq = ?, updated_at = ? "
                  "WHERE id = ?", (seq, now(), row["id"]))
        for oid in (row["content_id"], row["thumb_id"]):
            c.execute("DELETE FROM objects WHERE id = ?", (oid,))
            object_path(oid).unlink(missing_ok=True)
        return seq

    @app.delete("/files/{file_id}")
    def delete_file(file_id: int, d: dict = Depends(device)):
        with db.tx() as c:
            row = own_file(c, file_id, d["person_id"])
            if row["trashed_at"] is None:
                raise HTTPException(409, "move it to the trash first")
            seq = erase(c, row)
        return {"id": file_id, "seq": seq}

    def send_object(oid: str, range_header: Optional[str]) -> Response:
        path = object_path(oid)
        if not path.exists():
            raise HTTPException(404, "missing on disk")
        size = path.stat().st_size
        start, end = 0, size - 1
        status = 200
        if range_header:
            m = re.fullmatch(r"bytes=(\d*)-(\d*)", range_header.strip())
            if not m or (m.group(1) == "" and m.group(2) == ""):
                raise HTTPException(416, "bad range")
            if m.group(1) == "":                      # last N bytes
                start = max(0, size - int(m.group(2)))
            else:
                start = int(m.group(1))
                if m.group(2):
                    end = min(int(m.group(2)), size - 1)
            if start >= size or start > end:
                return Response(status_code=416, headers={"Content-Range": f"bytes */{size}"})
            status = 206

        def body():
            with open(path, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(1024 * 1024, left))
                    if not chunk:
                        break
                    left -= len(chunk)
                    yield chunk

        headers = {"Accept-Ranges": "bytes", "Content-Length": str(end - start + 1),
                   "Cache-Control": "private, max-age=31536000, immutable"}
        if status == 206:
            headers["Content-Range"] = f"bytes {start}-{end}/{size}"
        return StreamingResponse(body(), status_code=status, headers=headers,
                                 media_type="application/octet-stream")

    @app.get("/files/{file_id}/content")
    def content(file_id: int, d: dict = Depends(device), byte_range: Optional[str] = Header(None, alias="Range")):
        return send_object(own_file(db.r, file_id, d["person_id"])["content_id"], byte_range)

    @app.get("/files/{file_id}/thumbnail")
    def thumbnail(file_id: int, d: dict = Depends(device)):
        return send_object(own_file(db.r, file_id, d["person_id"])["thumb_id"], None)

    # ----- sync: everything that changed since the phone's cursor -----

    def purge(pid: int) -> None:
        """Trash older than 30 days, and uploads abandoned for a week."""
        with db.tx() as c:
            for row in c.execute("SELECT * FROM files WHERE owner_id = ? AND deleted = 0 AND trashed_at < ?",
                                 (pid, now() - TRASH_DAYS * 86400)).fetchall():
                erase(c, row)
            old = c.execute("SELECT id FROM objects WHERE owner_id = ? AND complete = 0 AND created_at < ?",
                            (pid, now() - ABANDONED_UPLOAD_DAYS * 86400)).fetchall()
            for r in old:
                c.execute("DELETE FROM objects WHERE id = ?", (r["id"],))
                shutil.rmtree(uploads_dir / r["id"], ignore_errors=True)

    @app.get("/sync")
    def sync(since: int = 0, limit: int = 500, d: dict = Depends(device)):
        pid = d["person_id"]
        limit = max(1, min(limit, 2000))
        purge(pid)
        albums = db.r.execute(
            "SELECT * FROM albums WHERE owner_id = ? AND seq > ? ORDER BY seq LIMIT ?",
            (pid, since, limit)).fetchall()
        files = db.r.execute(
            "SELECT * FROM files WHERE owner_id = ? AND seq > ? ORDER BY seq LIMIT ?",
            (pid, since, limit)).fetchall()
        changes = sorted([("album", r) for r in albums] + [("file", r) for r in files],
                         key=lambda x: x[1]["seq"])[:limit]
        out_albums, out_files = [], []
        for kind, r in changes:
            if kind == "album":
                out_albums.append({"id": r["id"], "seq": r["seq"], "deleted": bool(r["deleted"])} if r["deleted"]
                                  else {"id": r["id"], "seq": r["seq"], "deleted": False,
                                        "key": {"enc": b64(r["key_enc"]), "nonce": b64(r["key_nonce"])},
                                        "meta": {"enc": b64(r["meta_enc"]), "nonce": b64(r["meta_nonce"])},
                                        "updated_at": r["updated_at"]})
            else:
                out_files.append({"id": r["id"], "seq": r["seq"], "deleted": True} if r["deleted"]
                                 else {"id": r["id"], "seq": r["seq"], "deleted": False,
                                       "album_id": r["album_id"],
                                       "key": {"enc": b64(r["key_enc"]), "nonce": b64(r["key_nonce"])},
                                       "meta": {"enc": b64(r["meta_enc"]), "nonce": b64(r["meta_nonce"])},
                                       "size": db.r.execute("SELECT size FROM objects WHERE id = ?",
                                                               (r["content_id"],)).fetchone()[0],
                                       "favourite": bool(r["favourite"]), "trashed_at": r["trashed_at"],
                                       "updated_at": r["updated_at"]})
        cursor = changes[-1][1]["seq"] if changes else since
        latest = db.r.execute("SELECT seq FROM people WHERE id = ?", (pid,)).fetchone()[0]
        return {"albums": out_albums, "files": out_files, "cursor": cursor, "more": cursor < latest}

    return app


def build_app() -> FastAPI:
    """For uvicorn: `uvicorn --factory bippic_server.main:build_app`."""
    env = os.environ
    family = None
    if env.get("BIPPIC_IMMICH_ADMIN_KEY") and env.get("BIPPIC_POCKETID_API_KEY"):
        missing = [k for k in ("BIPPIC_PUBLIC_URL", "BIPPIC_POCKETID_PUBLIC_URL") if not env.get(k, "").startswith("https://")]
        if missing:
            raise RuntimeError(f"Set {' and '.join(missing)} in .env (your https:// addresses, see SETUP.md step 7)")
        apk = Path(env.get("BIPPIC_DATA", "/data")) / "app" / "BipPic.apk"
        family = FamilyConfig(
            immich_url=env.get("BIPPIC_IMMICH_URL", "http://immich_server:2283"),
            immich_admin_key=env["BIPPIC_IMMICH_ADMIN_KEY"],
            pocket_url=env.get("BIPPIC_POCKETID_URL", "http://pocket-id:1411"),
            pocket_api_key=env["BIPPIC_POCKETID_API_KEY"],
            # Required (no built-in default: a server must never point at someone else's addresses).
            pocket_public_url=env["BIPPIC_POCKETID_PUBLIC_URL"].rstrip("/"),
            public_url=env["BIPPIC_PUBLIC_URL"].rstrip("/"),
            admin_email=env.get("BIPPIC_ADMIN_EMAIL", ""),
            apk_path=apk,
            maps=MapMaker(Path(env.get("BIPPIC_DATA", "/data")) / "maptiles"),
            # "Home Wi-Fi only" server: the certificate fingerprint put in the invites' app links.
            tls_fingerprint=tls_fingerprint(env.get("BIPPIC_TLS_FINGERPRINT")),
            # Circles: on in the public apps' servers, off in the household's own (BIPPIC_CIRCLES, see circles.py).
            circles=circles_enabled(env),
        )
    # BipPlay family invites (optional): its private server's internal address + a shared token.
    bipplay = (env.get("BIPPIC_BIPPLAY_URL", "http://bipplay-server:8787"), env["BIPPIC_BIPPLAY_INVITE_TOKEN"])         if env.get("BIPPIC_BIPPLAY_INVITE_TOKEN") else None
    return create_app(Path(env.get("BIPPIC_DATA", "/data")), env.get("BIPPIC_ADMIN_TOKEN", ""), family, bipplay)
