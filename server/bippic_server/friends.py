"""Friends: the second circle (circles step 2, owner 2026-12-01; public apps only, BIPPIC_CIRCLES).

"For family can share anything, for friends some restrictions, for others more restrictions; the apps know
what to share." The rules are circles.py's Friends preset (2048 px, town as a caption only, no GPS, no camera
details, no faces or names of people, date kept, view only unless the owner allows downloads, comments, optional
expiry); this module only serves what that preset allows.

Who is a friend: someone an adult or the admin invited as "Friend" (the usual invite QR code, approved by the
admin like an adult's invite). A friend is NOT an Immich user and has no access to the family library at all:
their phone scans the invite and gets its own random key from this server (like a kid's phone, but not an
Immich key: a BipPic-only key, 32 random bytes, only its SHA-256 kept here). With that key a phone can only call
the friend gateway below (/friends/me, /friends/albums...): every family route answers 403 for it, and it is
never sent to Immich. Removing a friend revokes their phones at once (checked on every request, no cache).

What a friend sees: only shares marked "Friends" (an album, or chosen photos) by an adult or the admin, made
for "All friends" or for chosen friends, as cleaned copies (circles.clean_image with the Friends preset) made
here from the sharer's OWN photos (with the sharer's own Immich key, at share time; photos only: videos need
re-encoding, see PLAN.md step 3). Copies are encrypted at rest (libsodium secretbox) with a random key per share,
itself sealed with a key derived from the server's admin token (BIPPIC_ADMIN_TOKEN, kept in .env and never in
the data folder or its backups). Captions: the date taken, and the town (Immich's own offline place name:
city, country), never GPS. The sharer's first name only; other friends are never named ("A friend").

Likes and short comments are kept here (no Immich), deleted with the share. The sharer sees who viewed (friend's
name, how often, last time), the comments and the likes; Stop, Stop all, Update (an album's new photos).
"""
from __future__ import annotations

import hashlib
import json
import re
import secrets
import shutil
import threading
from pathlib import Path
from typing import Optional, Union

import httpx
import nacl.encoding
import nacl.exceptions
import nacl.hash
import nacl.secret
import nacl.utils
from fastapi import APIRouter, Depends, Header, HTTPException, Query
from fastapi.responses import Response
from pydantic import BaseModel, Field

from . import circles
from .db import Database, now

MAX_PHOTOS = 500                        # one share (an album may be big; copies are made in the background)
MAX_DOWNLOAD = 60 * 1024 * 1024         # one original fetched from Immich
COMMENT_MAX = 280
COMMENTS_PER_SHARE = 1000
KEEP_ENDED_DAYS = 30
ASSET_ID = re.compile(r"^[0-9a-fA-F-]{36}$")
FRIEND_ID = re.compile(r"^f-[0-9a-f]{16}$")
LIVE = ("preparing", "active")
NOT_A_FRIEND = "Friends see only what's shared with them."

SCHEMA = """
CREATE TABLE IF NOT EXISTS friends (       -- people outside the family who see what's shared with Friends
    id          TEXT PRIMARY KEY,           -- 'f-' + 16 hex; never an Immich account
    name        TEXT NOT NULL,              -- as the person who invited them typed it
    invited_by  TEXT NOT NULL,              -- Immich id of that adult or admin
    status      TEXT NOT NULL,              -- active | removed
    created_at  INTEGER NOT NULL,
    removed_at  INTEGER
);
CREATE TABLE IF NOT EXISTS friend_devices (  -- a friend's phones: a BipPic-only key each (not an Immich key)
    id          INTEGER PRIMARY KEY,
    friend_id   TEXT NOT NULL,
    key_hash    TEXT NOT NULL UNIQUE,       -- SHA-256 of the key (the key itself is only on the phone)
    name        TEXT NOT NULL,
    created_at  INTEGER NOT NULL,
    revoked_at  INTEGER
);
CREATE TABLE IF NOT EXISTS friend_shares (
    id          INTEGER PRIMARY KEY,
    owner_id    TEXT NOT NULL,              -- Immich id of the adult or admin who shared
    title       TEXT NOT NULL,
    album_id    TEXT,                       -- an album marked "Shared with friends" (Update adds its new photos)
    policy      TEXT NOT NULL,              -- JSON of circles.Policy (Friends preset, maybe stricter)
    everyone    INTEGER NOT NULL,           -- 1: all friends; 0: only those in friend_share_to
    key_box     BLOB NOT NULL,              -- the copies' random key, sealed with the server's friends key
    count       INTEGER NOT NULL DEFAULT 0,
    left_out    INTEGER NOT NULL DEFAULT 0,
    state       TEXT NOT NULL,              -- preparing | active | stopped | expired | failed
    expires_at  INTEGER,                    -- NULL: until stopped
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL,
    ended_at    INTEGER
);
CREATE TABLE IF NOT EXISTS friend_share_to (
    share_id    INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    PRIMARY KEY (share_id, friend_id)
);
CREATE TABLE IF NOT EXISTS friend_items (
    share_id    INTEGER NOT NULL,
    n           INTEGER NOT NULL,
    asset_id    TEXT NOT NULL,              -- for the sharer only (never shown to a friend)
    width       INTEGER NOT NULL,
    height      INTEGER NOT NULL,
    taken       TEXT,                       -- YYYY-MM-DD
    place       TEXT,                       -- "Town, Country" from Immich's own place names; never coordinates
    PRIMARY KEY (share_id, n)
);
CREATE TABLE IF NOT EXISTS friend_views (
    share_id    INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    first_at    INTEGER NOT NULL,
    last_at     INTEGER NOT NULL,
    count       INTEGER NOT NULL,
    PRIMARY KEY (share_id, friend_id)
);
CREATE TABLE IF NOT EXISTS friend_likes (
    share_id    INTEGER NOT NULL,
    n           INTEGER NOT NULL,
    friend_id   TEXT NOT NULL,
    at          INTEGER NOT NULL,
    PRIMARY KEY (share_id, n, friend_id)
);
CREATE TABLE IF NOT EXISTS friend_comments (
    id          INTEGER PRIMARY KEY,
    share_id    INTEGER NOT NULL,
    author      TEXT NOT NULL,              -- a friend id, or the sharer's Immich id
    by_friend   INTEGER NOT NULL,
    text        TEXT NOT NULL,
    at          INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS friend_comments_by ON friend_comments(share_id, at);
"""


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def first_name(name: str) -> str:
    return (name or "").strip().split(" ")[0][:40] or "Someone"


def init(conn) -> None:
    conn.executescript(SCHEMA)


# ---------- friends and their phones (used by family.py's invites and approvals) ----------

def add_friend(c, name: str, invited_by: str) -> str:
    fid = "f-" + secrets.token_hex(8)
    c.execute("INSERT INTO friends (id, name, invited_by, status, created_at) VALUES (?,?,?,'active',?)",
              (fid, name.strip()[:40] or "Friend", invited_by, now()))
    return fid


def active_friend(c, fid: str):
    return c.execute("SELECT * FROM friends WHERE id = ? AND status = 'active'", (fid,)).fetchone()


def add_device(c, fid: str, device: str) -> dict:
    """Signs one phone in as this friend: a new random key, handed over once (only its hash kept)."""
    friend = active_friend(c, fid)
    if friend is None:
        raise HTTPException(404, "This friend was removed.")
    device = re.sub(r"[\x00-\x1f]", "", device or "").strip()[:60] or "phone"
    key = "friend-" + secrets.token_urlsafe(32)
    c.execute("INSERT INTO friend_devices (friend_id, key_hash, name, created_at) VALUES (?,?,?,?)",
              (fid, _h(key), device, now()))
    inviter = c.execute("SELECT name FROM members WHERE immich_id = ?", (friend["invited_by"],)).fetchone()
    return {"status": "signed_in", "friend_key": key, "friend_id": fid, "name": friend["name"],
            "from": first_name(inviter["name"] if inviter else "")}


def is_friend_key(db: Database, key: str) -> bool:
    return db.r.execute("SELECT 1 FROM friend_devices WHERE key_hash = ?", (_h(key),)).fetchone() is not None


# ---------- the API ----------

class FriendShareIn(BaseModel):
    asset_ids: list[str] = Field(default_factory=list, max_length=MAX_PHOTOS)
    album_id: Optional[str] = Field(default=None, max_length=40)
    title: str = Field(default="", max_length=60)
    # "all": every friend (also those who join later); or a list of friend ids.
    to: Union[str, list[str]] = "all"
    expiry_days: Optional[int] = None
    download: bool = False
    overrides: dict = Field(default_factory=dict)      # only stricter than the Friends preset (e.g. {"max_px": 1280})


class CommentIn(BaseModel):
    text: str = Field(min_length=1, max_length=COMMENT_MAX)


def friends_router(db: Database, cfg, member_dep, folder: Path, secret: str, background: bool = True) -> APIRouter:
    r = APIRouter()
    with db.lock:
        init(db.conn)
    folder.mkdir(parents=True, exist_ok=True)
    master = nacl.hash.blake2b(secret.encode(), digest_size=32, key=b"bippic friends copies v1",
                               encoder=nacl.encoding.RawEncoder)
    sealer = nacl.secret.SecretBox(master)

    def share_dir(sid: int) -> Path:
        return folder / str(sid)

    def box_of(row) -> nacl.secret.SecretBox:
        return nacl.secret.SecretBox(sealer.decrypt(bytes(row["key_box"])))

    def end(c, sid: int, why: str) -> None:
        """A share ends: friends can't see it any more, its copies, likes and comments are deleted. The row
        (and who viewed it) stays in the sharer's list for a while."""
        c.execute("UPDATE friend_shares SET state = ?, ended_at = ? WHERE id = ?", (why, now(), sid))
        for t in ("friend_items", "friend_likes", "friend_comments"):
            c.execute(f"DELETE FROM {t} WHERE share_id = ?", (sid,))
        shutil.rmtree(share_dir(sid), ignore_errors=True)

    def sweep() -> None:
        with db.tx() as c:
            for row in c.execute(f"SELECT id FROM friend_shares WHERE state IN {LIVE} AND expires_at IS NOT NULL "
                                 "AND expires_at <= ?", (now(),)).fetchall():
                end(c, row["id"], "expired")
            # The sharer left the family: their shares end too.
            for row in c.execute(f"SELECT s.id FROM friend_shares s LEFT JOIN members m ON m.immich_id = s.owner_id "
                                 f"WHERE s.state IN {LIVE} AND (m.status IS NULL OR m.status != 'active')").fetchall():
                end(c, row["id"], "stopped")
            for row in c.execute("SELECT id FROM friend_shares WHERE ended_at IS NOT NULL AND ended_at < ?",
                                 (now() - KEEP_ENDED_DAYS * 86400,)).fetchall():
                for t in ("friend_share_to", "friend_views"):
                    c.execute(f"DELETE FROM {t} WHERE share_id = ?", (row["id"],))
                c.execute("DELETE FROM friend_shares WHERE id = ?", (row["id"],))

    # A restart forgets the sharer's key: shares still being prepared can't be finished.
    with db.tx() as c:
        for row in c.execute("SELECT id FROM friend_shares WHERE state = 'preparing'").fetchall():
            end(c, row["id"], "failed")
    live = {str(x["id"]) for x in db.r.execute(f"SELECT id FROM friend_shares WHERE state IN {LIVE}").fetchall()}
    for d in folder.iterdir():
        if d.is_dir() and d.name not in live:
            shutil.rmtree(d, ignore_errors=True)

    # ----- who is calling: a friend's phone -----

    def friend(x_api_key: Optional[str] = Header(None)) -> dict:
        """A friend's phone (its BipPic-only key), checked on every request: removed = refused at once."""
        if not x_api_key or len(x_api_key) > 200:
            raise HTTPException(401, "missing key")
        row = db.r.execute("SELECT f.*, d.id AS device_id FROM friend_devices d JOIN friends f ON f.id = d.friend_id "
                           "WHERE d.key_hash = ? AND d.revoked_at IS NULL AND f.status = 'active'",
                           (_h(x_api_key),)).fetchone()
        if row is None:
            raise HTTPException(401, "This phone isn't signed in as a friend any more.")
        return dict(row)

    def adult(m: dict = Depends(member_dep)) -> dict:
        if m["role"] == "kid":
            raise HTTPException(403, circles.ASK_A_PARENT)
        return m

    # ----- making a share (adults and the admin) -----

    def immich_get(key: str, path: str) -> httpx.Response:
        return cfg.client.get(cfg.immich_url + path, headers={"x-api-key": key})

    def album_assets(key: str, album_id: str) -> list[dict]:
        """The album's photos and videos, as the sharer sees them (Immich's metadata search, with exif)."""
        out, page = [], 1
        while page and len(out) <= MAX_PHOTOS:
            resp = cfg.client.post(cfg.immich_url + "/api/search/metadata", headers={"x-api-key": key},
                                   json={"albumIds": [album_id], "size": 250, "page": page, "withExif": True})
            if resp.status_code != 200:
                raise HTTPException(404 if resp.status_code in (400, 403, 404) else 502, "No such album")
            a = resp.json().get("assets") or {}
            out += a.get("items") or []
            nxt = a.get("nextPage")
            page = int(nxt) if nxt and str(nxt).isdigit() else 0
        return out

    def caption(a: dict) -> tuple[Optional[str], Optional[str]]:
        """(date taken YYYY-MM-DD, "Town, Country"): Immich's own fields, never coordinates."""
        exif = a.get("exifInfo") or {}
        when = exif.get("dateTimeOriginal") or a.get("localDateTime") or a.get("fileCreatedAt") or ""
        taken = when[:10] if re.match(r"\d{4}-\d{2}-\d{2}", str(when)) else None
        city, state, country = (str(exif.get(k) or "").strip()[:60] for k in ("city", "state", "country"))
        place = ", ".join(x for x in (city or state, country) if x) or None
        return taken, place

    def pick(m: dict, key: str, body: FriendShareIn) -> tuple[list[dict], int, int]:
        """(the sharer's own photos to copy, videos left out, others' photos left out). Chosen photos must all be
        the sharer's own (403 otherwise); in an album, other people's photos are left out and counted."""
        photos, videos, theirs = [], 0, 0
        if body.album_id:
            if not ASSET_ID.match(body.album_id):
                raise HTTPException(422, "Not an album id")
            for a in album_assets(key, body.album_id):
                if a.get("ownerId") != m["immich_id"]:
                    theirs += 1
                elif a.get("type") != "IMAGE":
                    videos += 1
                else:
                    photos.append(a)
            return photos[:MAX_PHOTOS], videos, theirs
        ids = list(dict.fromkeys(body.asset_ids))
        if not ids:
            raise HTTPException(422, "Choose photos or an album")
        if any(not ASSET_ID.match(a) for a in ids):
            raise HTTPException(422, "Not a photo id")
        for aid in ids:
            resp = immich_get(key, f"/api/assets/{aid}")
            a = resp.json() if resp.status_code == 200 else None
            if a is None or a.get("ownerId") != m["immich_id"]:
                theirs += 1
            elif a.get("type") != "IMAGE":
                videos += 1
            else:
                photos.append(a)
        if theirs:
            raise HTTPException(403, "Only your own photos can be shared with friends. "
                                     f"{theirs} of these {'is' if theirs == 1 else 'are'} someone else's.")
        return photos, videos, 0

    def copy_of(key: str, aid: str, policy: circles.Policy) -> tuple[bytes, int, int]:
        """The cleaned copy: from the original when it is a picture this server can read (sharper than Immich's
        1440 px preview), else from the preview (HEIC without a decoder, too big, not available)."""
        try:
            resp = immich_get(key, f"/api/assets/{aid}/original")
            if resp.status_code == 200 and len(resp.content) <= MAX_DOWNLOAD:
                return circles.clean_image(resp.content, policy)
        except (circles.CleanError, httpx.HTTPError):
            pass
        resp = immich_get(key, f"/api/assets/{aid}/thumbnail?size=preview")
        if resp.status_code != 200 or len(resp.content) > MAX_DOWNLOAD:
            raise circles.CleanError("not available")
        return circles.clean_image(resp.content, policy)

    def prepare(sid: int, key: str, photos: list[dict], policy: circles.Policy, start: int = 0) -> None:
        """Makes the encrypted copies, numbered from [start] (an Update adds after the existing ones)."""
        row = db.r.execute("SELECT key_box FROM friend_shares WHERE id = ?", (sid,)).fetchone()
        box = box_of(row)
        d = share_dir(sid)
        d.mkdir(parents=True, exist_ok=True)
        items, left_out = [], 0
        for a in photos:
            try:
                jpeg, w, h = copy_of(key, a["id"], policy)
            except (circles.CleanError, httpx.HTTPError):
                left_out += 1
                continue
            n = start + len(items)
            (d / f"{n}.jpg.enc").write_bytes(box.encrypt(jpeg))
            taken, place = caption(a)
            items.append((sid, n, a["id"], w, h, taken if policy.date else None, place if policy.gps != "none" else None))
        with db.tx() as c:
            row = c.execute("SELECT state FROM friend_shares WHERE id = ?", (sid,)).fetchone()
            if row is None or row["state"] not in LIVE:              # stopped meanwhile
                shutil.rmtree(d, ignore_errors=True)
                return
            c.executemany("INSERT INTO friend_items (share_id, n, asset_id, width, height, taken, place) "
                          "VALUES (?,?,?,?,?,?,?)", items)
            total = c.execute("SELECT COUNT(*) FROM friend_items WHERE share_id = ?", (sid,)).fetchone()[0]
            c.execute("UPDATE friend_shares SET count = ?, left_out = left_out + ?, updated_at = ? WHERE id = ?",
                      (total, left_out, now(), sid))
            if total:
                c.execute("UPDATE friend_shares SET state = 'active' WHERE id = ?", (sid,))
            else:
                end(c, sid, "failed")

    def run(*args) -> None:
        if background:
            threading.Thread(target=prepare, args=args, daemon=True).start()
        else:
            prepare(*args)

    def audience(c, to) -> tuple[int, list[str]]:
        if to == "all":
            return 1, []
        if not isinstance(to, list) or not to or len(to) > 500 or any(not FRIEND_ID.match(str(f)) for f in to):
            raise HTTPException(422, 'to: "all", or the friends to share with')
        ids = list(dict.fromkeys(to))
        known = {x["id"] for x in c.execute(f"SELECT id FROM friends WHERE status = 'active' AND id IN "
                                            f"({','.join('?' * len(ids))})", ids).fetchall()}
        if known != set(ids):
            raise HTTPException(422, "One of these friends isn't a friend any more")
        return 0, ids

    @r.post("/friends/shares")
    def create(body: FriendShareIn, m: dict = Depends(adult), x_api_key: Optional[str] = Header(None)):
        try:
            policy = circles.resolve(circles.FRIENDS, {**body.overrides, "expiry_days": body.expiry_days,
                                                       "download": body.download}, kid=m["role"] == "kid")
        except circles.PolicyError as e:
            raise HTTPException(403 if e.kid else 422, str(e))
        with db.tx() as c:
            everyone, to = audience(c, body.to)
        photos, videos, theirs = pick(m, x_api_key, body)
        if not photos:
            raise HTTPException(422, "Nothing to share: friends get your own photos only, no videos for now.")
        title = re.sub(r"[\x00-\x1f]", "", body.title).strip()[:60]
        expires = now() + policy.expiry_days * 86400 if policy.expiry_days else None
        with db.tx() as c:
            sid = c.execute("INSERT INTO friend_shares (owner_id, title, album_id, policy, everyone, key_box, count, "
                            "left_out, state, expires_at, created_at, updated_at) VALUES (?,?,?,?,?,?,?,0,'preparing',?,?,?)",
                            (m["immich_id"], title, body.album_id, json.dumps(policy.as_dict()), everyone,
                             sealer.encrypt(nacl.utils.random(32)), len(photos), expires, now(), now())).lastrowid
            c.executemany("INSERT INTO friend_share_to (share_id, friend_id) VALUES (?,?)", [(sid, f) for f in to])
        run(sid, x_api_key, photos, policy)
        row = db.r.execute("SELECT state FROM friend_shares WHERE id = ?", (sid,)).fetchone()
        return {"id": sid, "count": len(photos), "videos_left_out": videos, "not_yours_left_out": theirs,
                "expires_at": expires, "policy": policy.as_dict(), "state": row["state"]}

    # ----- the sharer's list, activity, update, stop -----

    def visible(m: dict) -> tuple[str, tuple]:
        """Each adult sees their own shares; the admin sees the family's."""
        return ("", ()) if m["role"] == "admin" else (" AND s.owner_id = ?", (m["immich_id"],))

    def own(c, sid: int, m: dict):
        where, args = visible(m)
        row = c.execute("SELECT s.* FROM friend_shares s WHERE s.id = ?" + where, (sid, *args)).fetchone()
        if row is None:
            raise HTTPException(404, "No such share")
        return row

    def views_of(c, sid: int) -> list[dict]:
        rows = c.execute("SELECT v.*, f.name FROM friend_views v LEFT JOIN friends f ON f.id = v.friend_id "
                         "WHERE v.share_id = ? ORDER BY v.last_at DESC", (sid,)).fetchall()
        return [{"friend_id": x["friend_id"], "name": x["name"] or "A friend", "count": x["count"],
                 "first_at": x["first_at"], "last_at": x["last_at"]} for x in rows]

    @r.get("/friends/shares")
    def mine(m: dict = Depends(adult)):
        sweep()
        where, args = visible(m)
        with db.tx() as c:
            rows = c.execute("SELECT s.*, m.name AS by_name, (SELECT asset_id FROM friend_items i WHERE i.share_id = s.id "
                             "ORDER BY n LIMIT 1) AS cover, (SELECT COUNT(*) FROM friend_likes l WHERE l.share_id = s.id) "
                             "AS likes, (SELECT COUNT(*) FROM friend_comments k WHERE k.share_id = s.id) AS comments "
                             "FROM friend_shares s LEFT JOIN members m ON m.immich_id = s.owner_id WHERE 1=1" + where +
                             " ORDER BY s.created_at DESC", args).fetchall()
            out = []
            for s in rows:
                to = [{"id": x["id"], "name": x["name"]} for x in c.execute(
                    "SELECT f.id, f.name FROM friend_share_to t JOIN friends f ON f.id = t.friend_id "
                    "WHERE t.share_id = ? AND f.status = 'active' ORDER BY f.name", (s["id"],)).fetchall()]
                out.append({"id": s["id"], "title": s["title"], "album": s["album_id"] is not None, "count": s["count"],
                            "left_out": s["left_out"], "state": s["state"], "live": s["state"] in LIVE,
                            "created_at": s["created_at"], "updated_at": s["updated_at"], "expires_at": s["expires_at"],
                            "ended_at": s["ended_at"], "everyone": bool(s["everyone"]), "to": to,
                            "policy": json.loads(s["policy"]), "views": views_of(c, s["id"]), "likes": s["likes"],
                            "comments": s["comments"], "by": s["by_name"] or "", "cover": s["cover"]})
        return out

    @r.get("/friends/shares/{sid}/activity")
    def activity(sid: int, m: dict = Depends(adult)):
        with db.tx() as c:
            own(c, sid, m)
            return {"views": views_of(c, sid), "comments": comments_of(c, sid, viewer=None),
                    "likes": [{"n": x["n"], "count": x["k"]} for x in c.execute(
                        "SELECT n, COUNT(*) AS k FROM friend_likes WHERE share_id = ? GROUP BY n ORDER BY n", (sid,)).fetchall()]}

    @r.post("/friends/shares/{sid}/comments")
    def owner_comment(sid: int, body: CommentIn, m: dict = Depends(adult)):
        with db.tx() as c:
            row = own(c, sid, m)
            if row["state"] not in LIVE:
                raise HTTPException(404, "No such share")
            add_comment(c, sid, m["immich_id"], False, body.text)
        return {"ok": True}

    @r.post("/friends/shares/{sid}/update")
    def update(sid: int, m: dict = Depends(adult), x_api_key: Optional[str] = Header(None)):
        """An album shared with friends: its new photos (the sharer's own) are added, removed ones go."""
        with db.tx() as c:
            row = own(c, sid, m)
        if row["state"] != "active" or not row["album_id"] or row["owner_id"] != m["immich_id"]:
            raise HTTPException(409, "Only the person who shared an album can update it")
        photos, _, _ = pick(m, x_api_key, FriendShareIn(album_id=row["album_id"]))
        now_ids = {a["id"] for a in photos}
        with db.tx() as c:
            have = {x["asset_id"]: x["n"] for x in c.execute("SELECT asset_id, n FROM friend_items WHERE share_id = ?",
                                                              (sid,)).fetchall()}
            gone = [n for aid, n in have.items() if aid not in now_ids]
            for n in gone:
                c.execute("DELETE FROM friend_items WHERE share_id = ? AND n = ?", (sid, n))
                c.execute("DELETE FROM friend_likes WHERE share_id = ? AND n = ?", (sid, n))
                (share_dir(sid) / f"{n}.jpg.enc").unlink(missing_ok=True)
            start = (c.execute("SELECT MAX(n) FROM friend_items WHERE share_id = ?", (sid,)).fetchone()[0] or 0) + 1 \
                if have else 0
            total = c.execute("SELECT COUNT(*) FROM friend_items WHERE share_id = ?", (sid,)).fetchone()[0]
            c.execute("UPDATE friend_shares SET count = ?, updated_at = ? WHERE id = ?", (total, now(), sid))
        new = [a for a in photos if a["id"] not in have]
        policy = circles.Policy(**json.loads(row["policy"]))
        if new:
            run(sid, x_api_key, new, policy, start)
        return {"added": len(new), "removed": len(gone)}

    @r.delete("/friends/shares/{sid}")
    def stop(sid: int, m: dict = Depends(adult)):
        with db.tx() as c:
            row = own(c, sid, m)
            if row["state"] in LIVE:
                end(c, sid, "stopped")
        return {"ok": True}

    @r.post("/friends/shares/stop-all")
    def stop_all(m: dict = Depends(adult)):
        where, args = visible(m)
        with db.tx() as c:
            rows = c.execute(f"SELECT s.id FROM friend_shares s WHERE s.state IN {LIVE}" + where, args).fetchall()
            for x in rows:
                end(c, x["id"], "stopped")
        return {"ok": True, "stopped": len(rows)}

    # ----- the family's friends (adults and the admin) -----

    @r.get("/family/friends")
    def friends_list(m: dict = Depends(adult)):
        rows = db.r.execute("SELECT f.*, m.name AS inviter, (SELECT COUNT(*) FROM friend_devices d WHERE d.friend_id = f.id "
                            "AND d.revoked_at IS NULL) AS phones FROM friends f LEFT JOIN members m ON m.immich_id = f.invited_by "
                            "WHERE f.status = 'active' ORDER BY f.name").fetchall()
        return [{"id": x["id"], "name": x["name"], "invited_by": x["inviter"] or "", "since": x["created_at"],
                 "phones": x["phones"], "can_remove": m["role"] == "admin" or x["invited_by"] == m["immich_id"]}
                for x in rows]

    @r.delete("/family/friends/{fid}")
    def remove_friend(fid: str, m: dict = Depends(adult)):
        """Removes a friend: their phones are signed out at once, they leave every share, their likes and
        comments are deleted. The admin, or whoever invited them."""
        with db.tx() as c:
            f = active_friend(c, fid)
            if f is None:
                raise HTTPException(404, "No such friend")
            if m["role"] != "admin" and f["invited_by"] != m["immich_id"]:
                raise HTTPException(403, "Only the family admin or the person who invited them can remove a friend")
            c.execute("UPDATE friends SET status = 'removed', removed_at = ? WHERE id = ?", (now(), fid))
            c.execute("UPDATE friend_devices SET revoked_at = ? WHERE friend_id = ? AND revoked_at IS NULL", (now(), fid))
            for t in ("friend_share_to", "friend_likes", "friend_views"):
                c.execute(f"DELETE FROM {t} WHERE friend_id = ?", (fid,))
            c.execute("DELETE FROM friend_comments WHERE author = ? AND by_friend = 1", (fid,))
        return {"ok": True}

    # ----- a friend's own view: "Shared with you" -----

    def for_friend(f: dict) -> tuple[str, tuple]:
        return (f" AND s.state = 'active' AND (s.everyone = 1 OR EXISTS (SELECT 1 FROM friend_share_to t "
                f"WHERE t.share_id = s.id AND t.friend_id = ?))", (f["id"],))

    def shared(c, sid: int, f: dict):
        where, args = for_friend(f)
        row = c.execute("SELECT s.*, m.name AS by_name, (SELECT MIN(n) FROM friend_items i WHERE i.share_id = s.id) AS cover "
                        "FROM friend_shares s JOIN members m ON m.immich_id = s.owner_id "
                        "AND m.status = 'active' WHERE s.id = ?" + where, (sid, *args)).fetchone()
        if row is None:
            raise HTTPException(404, "Not shared with you")
        return row

    def comments_of(c, sid: int, viewer: Optional[dict]) -> list[dict]:
        """For a friend ([viewer]): their own are "You", the sharer by first name, other friends "A friend".
        For the sharer (None): friends by name."""
        rows = c.execute("SELECT k.*, f.name AS fname, m.name AS mname FROM friend_comments k "
                         "LEFT JOIN friends f ON k.by_friend = 1 AND f.id = k.author "
                         "LEFT JOIN members m ON k.by_friend = 0 AND m.immich_id = k.author "
                         "WHERE k.share_id = ? ORDER BY k.at, k.id", (sid,)).fetchall()
        out = []
        for x in rows:
            if viewer is None:
                who = x["fname"] or "A friend" if x["by_friend"] else first_name(x["mname"] or "")
            elif x["by_friend"]:
                who = "You" if x["author"] == viewer["id"] else "A friend"
            else:
                who = first_name(x["mname"] or "")
            out.append({"id": x["id"], "by": who, "friend": bool(x["by_friend"]), "text": x["text"], "at": x["at"]})
        return out

    def add_comment(c, sid: int, author: str, by_friend: bool, text: str) -> None:
        text = re.sub(r"[\x00-\x08\x0b-\x1f\x7f]", "", text).strip()[:COMMENT_MAX]
        if not text:
            raise HTTPException(422, "Write something")
        if c.execute("SELECT COUNT(*) FROM friend_comments WHERE share_id = ?", (sid,)).fetchone()[0] >= COMMENTS_PER_SHARE:
            raise HTTPException(429, "Too many comments here")
        c.execute("INSERT INTO friend_comments (share_id, author, by_friend, text, at) VALUES (?,?,?,?,?)",
                  (sid, author, 1 if by_friend else 0, text, now()))

    def album_out(s, f: dict) -> dict:
        p = json.loads(s["policy"])
        return {"id": s["id"], "title": s["title"], "from": first_name(s["by_name"] or ""), "count": s["count"],
                "created_at": s["created_at"], "updated_at": s["updated_at"], "expires_at": s["expires_at"],
                "download": bool(p.get("download")), "comments": bool(p.get("comments")), "cover": s["cover"]}

    @r.get("/friends/me")
    def me(f: dict = Depends(friend)):
        inviter = db.r.execute("SELECT name FROM members WHERE immich_id = ?", (f["invited_by"],)).fetchone()
        return {"name": f["name"], "from": first_name(inviter["name"] if inviter else ""), "role": "friend"}

    @r.get("/friends/albums")
    def albums(f: dict = Depends(friend)):
        sweep()
        where, args = for_friend(f)
        rows = db.r.execute("SELECT s.*, m.name AS by_name, (SELECT MIN(n) FROM friend_items i WHERE i.share_id = s.id) "
                            "AS cover FROM friend_shares s JOIN members m ON m.immich_id = s.owner_id "
                            "AND m.status = 'active' WHERE 1=1" + where + " ORDER BY s.updated_at DESC", args).fetchall()
        return [album_out(s, f) for s in rows]

    @r.get("/friends/albums/{sid}")
    def album(sid: int, f: dict = Depends(friend)):
        """One share's photos (with their date and town), its likes and comments. Counts as a view."""
        sweep()
        with db.tx() as c:
            s = shared(c, sid, f)
            c.execute("INSERT INTO friend_views (share_id, friend_id, first_at, last_at, count) VALUES (?,?,?,?,1) "
                      "ON CONFLICT(share_id, friend_id) DO UPDATE SET last_at = excluded.last_at, count = count + 1",
                      (sid, f["id"], now(), now()))
            likes = {x["n"]: x["k"] for x in c.execute("SELECT n, COUNT(*) AS k FROM friend_likes WHERE share_id = ? "
                                                      "GROUP BY n", (sid,)).fetchall()}
            mine_ = {x["n"] for x in c.execute("SELECT n FROM friend_likes WHERE share_id = ? AND friend_id = ?",
                                               (sid, f["id"])).fetchall()}
            items = c.execute("SELECT n, width, height, taken, place FROM friend_items WHERE share_id = ? ORDER BY n",
                              (sid,)).fetchall()
            comments = comments_of(c, sid, f)
        return album_out(s, f) | {
            "items": [{"n": x["n"], "width": x["width"], "height": x["height"], "date": x["taken"], "place": x["place"],
                       "likes": likes.get(x["n"], 0), "liked": x["n"] in mine_} for x in items],
            "comments": comments}

    @r.get("/friends/albums/{sid}/p/{n}.jpg")
    def photo(sid: int, n: int, download: bool = Query(False), f: dict = Depends(friend)):
        """One cleaned copy, decrypted in memory. [download]: only when the sharer allowed downloads."""
        with db.tx() as c:
            s = shared(c, sid, f)
            if c.execute("SELECT 1 FROM friend_items WHERE share_id = ? AND n = ?", (sid, n)).fetchone() is None:
                raise HTTPException(404, "No such photo")
        if download and not json.loads(s["policy"]).get("download"):
            raise HTTPException(403, "View only: the person who shared these didn't allow downloads.")
        path = share_dir(sid) / f"{n}.jpg.enc"
        try:
            data = box_of(s).decrypt(path.read_bytes())
        except (OSError, nacl.exceptions.CryptoError):
            raise HTTPException(404, "No such photo")
        disp = f'attachment; filename="photo-{sid}-{n}.jpg"' if download else "inline"
        return Response(data, media_type="image/jpeg", headers={"Content-Disposition": disp, "Cache-Control": "no-store, private",
                                                                "X-Content-Type-Options": "nosniff"})

    @r.post("/friends/albums/{sid}/p/{n}/like")
    def like(sid: int, n: int, f: dict = Depends(friend)):
        """Toggles this friend's like on one photo."""
        with db.tx() as c:
            shared(c, sid, f)
            if c.execute("SELECT 1 FROM friend_items WHERE share_id = ? AND n = ?", (sid, n)).fetchone() is None:
                raise HTTPException(404, "No such photo")
            if c.execute("DELETE FROM friend_likes WHERE share_id = ? AND n = ? AND friend_id = ?", (sid, n, f["id"])).rowcount:
                liked = False
            else:
                c.execute("INSERT INTO friend_likes (share_id, n, friend_id, at) VALUES (?,?,?,?)", (sid, n, f["id"], now()))
                liked = True
            count = c.execute("SELECT COUNT(*) FROM friend_likes WHERE share_id = ? AND n = ?", (sid, n)).fetchone()[0]
        return {"liked": liked, "likes": count}

    @r.post("/friends/albums/{sid}/comments")
    def comment(sid: int, body: CommentIn, f: dict = Depends(friend)):
        with db.tx() as c:
            s = shared(c, sid, f)
            if not json.loads(s["policy"]).get("comments"):
                raise HTTPException(403, "No comments here")
            add_comment(c, sid, f["id"], True, body.text)
        return {"ok": True}

    r.sweep = sweep
    return r
