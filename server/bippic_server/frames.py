"""Photo frames ("Grandparents mode", owner 2026-12-01): a TV or an old tablet that shows the family's photos.

A family member (adult or admin) adds a frame from their phone: a name ("Grandma's TV"), what it shows ("Family
photos", i.e. what the family TV may show, and/or chosen albums) and night hours (the frame dims and stops). The
frame is then linked once:

- a tablet: BipPic on it, "This tablet is a photo frame", scans the frame's QR code (bippic://frame?s=…&c=…);
- a TV: BipPic TV shows its usual link code; the phone links it *as this frame* (POST /family/frames/{id}/tv/{code}).

Either way the device gets a frame-only key: "frame-" + 32 random bytes, handed over once, only its SHA-256 kept
here. One device per frame (linking again replaces the old one). That key opens /family/frameapp/... and nothing
else: every family route answers 403 to it (family.py checks before asking Immich, so it never reaches Immich),
the TV routes don't know it, and Remove deletes it at once.

What a frame may show is always a subset of what the family TV may show (tvfeed.py's allowed_ids: automatic
exceptions, "Not on the family TV" hides, periods, people), photos only. Albums only narrow it; they never add a
photo the TV may not show. Every picture is proxied and checked here, like the TV's.

A frame can tap/press a big heart on a photo: the family sees "Grandma's TV loved this" in the photo's details and
a quiet count on the Family tab (no notification). The routes live under /family, so the existing Cloudflare and
home-network routes already carry them.
"""
from __future__ import annotations

import hashlib
import random
import re
import secrets
import threading
import time
import urllib.parse
from datetime import datetime
from typing import Optional

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.responses import Response
from pydantic import BaseModel, Field

from .db import Database, now

SCHEMA = """
CREATE TABLE IF NOT EXISTS frames (
    id          INTEGER PRIMARY KEY,
    name        TEXT NOT NULL,              -- "Grandma's TV"
    created_by  TEXT NOT NULL,              -- Immich id of the adult or admin who added it
    created_at  INTEGER NOT NULL,
    place       TEXT NOT NULL DEFAULT 'home',   -- home (this home's network) | away (another house)
    family      INTEGER NOT NULL DEFAULT 1, -- shows the family photos (what the family TV may show)
    night_from  INTEGER,                    -- minutes after midnight, frame's own time; NULL = no night hours
    night_to    INTEGER,
    key_hash    TEXT UNIQUE,                -- SHA-256 of the linked device's frame key (NULL: not linked)
    device      TEXT,                       -- "tablet" | "tv", and the model it said
    linked_at   INTEGER,
    last_seen   INTEGER
);
CREATE TABLE IF NOT EXISTS frame_albums (
    frame_id    INTEGER NOT NULL REFERENCES frames(id) ON DELETE CASCADE,
    album_id    TEXT NOT NULL,
    name        TEXT NOT NULL,
    PRIMARY KEY (frame_id, album_id)
);
CREATE TABLE IF NOT EXISTS frame_album_assets (    -- refreshed with the key of whoever chose the album
    frame_id    INTEGER NOT NULL REFERENCES frames(id) ON DELETE CASCADE,
    album_id    TEXT NOT NULL,
    asset_id    TEXT NOT NULL,
    PRIMARY KEY (frame_id, album_id, asset_id)
);
CREATE TABLE IF NOT EXISTS frame_codes (           -- one-time link codes for a tablet (only the hash)
    code_hash   TEXT PRIMARY KEY,
    frame_id    INTEGER NOT NULL REFERENCES frames(id) ON DELETE CASCADE,
    expires_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS frame_hearts (          -- "Grandma's TV loved this" (kept if the frame is removed)
    id          INTEGER PRIMARY KEY,
    frame_id    INTEGER NOT NULL,
    frame_name  TEXT NOT NULL,
    asset_id    TEXT NOT NULL,
    owner       TEXT,                       -- whose photo (Immich id), for "loved 2 of your photos"
    at          INTEGER NOT NULL,
    UNIQUE (frame_id, asset_id)
);
CREATE TABLE IF NOT EXISTS frame_seen (            -- the Family tab's quiet badge: hearts seen up to
    immich_id   TEXT PRIMARY KEY,
    at          INTEGER NOT NULL
);
"""

KEY_PREFIX = "frame-"
NOT_FOR_FRAMES = "A photo frame only shows photos."
CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"   # no 0/O, 1/I/L
CODE_HOURS = 24                    # set up at the grandparents' house, maybe the next day
RECENT = 60                        # newest first...
MEMORIES = 80                      # ...then memories mixed in (on this day, and older ones)
UUID = re.compile(r"^[0-9a-fA-F-]{36}$")
REMOTE_NOTE = ("A frame at another house needs Tailscale on that device, or your server's own internet address.")


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def init(conn) -> None:
    conn.executescript(SCHEMA)


def is_frame_key(db: Database, key: str) -> bool:
    """A frame's key (also an old, removed one: the prefix alone says it's not a person)."""
    return key.startswith(KEY_PREFIX) or db.r.execute(
        "SELECT 1 FROM frames WHERE key_hash = ?", (_h(key),)).fetchone() is not None


def _hhmm(m: Optional[int]) -> Optional[str]:
    return None if m is None else f"{m // 60:02d}:{m % 60:02d}"


def night_of(row) -> Optional[dict]:
    if row["night_from"] is None or row["night_to"] is None:
        return None
    return {"from": _hhmm(row["night_from"]), "to": _hhmm(row["night_to"]),
            "from_min": row["night_from"], "to_min": row["night_to"]}


def is_night(minute: int, start: Optional[int], end: Optional[int]) -> bool:
    """[minute] (0..1439) inside the night hours [start, end): may span midnight (22:00-07:00)."""
    if start is None or end is None or start == end:
        return False
    return start <= minute < end if start < end else (minute >= start or minute < end)


class FrameIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    place: str = Field(default="home", pattern="^(home|away)$")
    family: bool = True
    albums: list[str] = Field(default_factory=list, max_length=20)
    night_from: Optional[int] = Field(default=None, ge=0, le=1439)
    night_to: Optional[int] = Field(default=None, ge=0, le=1439)


class FrameChange(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=40)
    place: Optional[str] = Field(default=None, pattern="^(home|away)$")
    family: Optional[bool] = None
    albums: Optional[list[str]] = Field(default=None, max_length=20)
    # Night hours: both, or "no_night": true to turn them off.
    night_from: Optional[int] = Field(default=None, ge=0, le=1439)
    night_to: Optional[int] = Field(default=None, ge=0, le=1439)
    no_night: bool = False


class FrameLinkIn(BaseModel):
    code: str = Field(min_length=6, max_length=20)
    device: str = Field(default="tablet", max_length=60)


def frames_router(db: Database, cfg, member_dep, tv) -> APIRouter:
    """[tv]: tvfeed.TvService (what the family TV may show, and its Immich key for pictures)."""
    r = APIRouter()
    with db.lock:
        init(db.conn)
    hits: dict[str, list[float]] = {}
    lock = threading.Lock()

    def limit(key: str, n: int = 10) -> None:
        with lock:
            recent = [t for t in hits.get(key, []) if time.monotonic() - t < 3600]
            if len(recent) >= n:
                raise HTTPException(429, "Too many tries, wait an hour")
            hits[key] = recent + [time.monotonic()]

    def clean(s: str, n: int = 40) -> str:
        return re.sub(r"[\x00-\x1f]", "", s or "").strip()[:n]

    # ---------------- who is calling ----------------

    def adult(m: dict = Depends(member_dep)) -> dict:
        if m["role"] == "kid":
            raise HTTPException(403, "Ask a parent to set up a photo frame.")
        return m

    def frame(x_api_key: Optional[str] = Header(None)) -> dict:
        """The frame device itself: its key, checked on every request (removed = refused at once)."""
        if not x_api_key or not x_api_key.startswith(KEY_PREFIX) or len(x_api_key) > 200:
            raise HTTPException(401, "This frame isn't linked any more.")
        row = db.r.execute("SELECT * FROM frames WHERE key_hash = ?", (_h(x_api_key),)).fetchone()
        if row is None:
            raise HTTPException(401, "This frame isn't linked any more.")
        with db.tx() as c:
            c.execute("UPDATE frames SET last_seen = ? WHERE id = ?", (now(), row["id"]))
        return dict(row)

    def own(c, fid: int, m: dict):
        """A frame the caller may change: they added it, or they are the admin."""
        row = c.execute("SELECT * FROM frames WHERE id = ?", (fid,)).fetchone()
        if row is None or (row["created_by"] != m["immich_id"] and m["role"] != "admin"):
            raise HTTPException(404, "No such photo frame")
        return row

    # ---------------- albums (read with the key of whoever chooses them) ----------------

    def immich(key: str, method: str, path: str, **kw):
        return cfg.client.request(method, cfg.immich_url + path, headers={"x-api-key": key}, **kw)

    def album(key: str, album_id: str) -> tuple[str, set[str]]:
        if not UUID.match(album_id):
            raise HTTPException(422, "Not an album")
        a = immich(key, "GET", f"/api/albums/{album_id}?withoutAssets=true")
        if a.status_code != 200:
            raise HTTPException(404, "You can't see that album")
        name = clean((a.json() or {}).get("albumName") or "Album", 60)
        ids: set[str] = set()
        page = 1
        for _ in range(10):
            s = immich(key, "POST", "/api/search/metadata", json={"albumIds": [album_id], "size": 1000, "page": page})
            if s.status_code != 200:
                break
            assets = (s.json() or {}).get("assets") or {}
            ids |= {x["id"] for x in assets.get("items", []) if x.get("id")}
            if not assets.get("nextPage"):
                break
            page = int(assets["nextPage"])
        return name, ids

    def set_albums(c, fid: int, resolved: dict[str, tuple[str, set[str]]]) -> None:
        c.execute("DELETE FROM frame_albums WHERE frame_id = ?", (fid,))
        c.execute("DELETE FROM frame_album_assets WHERE frame_id = ?", (fid,))
        for aid, (name, ids) in resolved.items():
            c.execute("INSERT INTO frame_albums VALUES (?,?,?)", (fid, aid, name))
            c.executemany("INSERT OR IGNORE INTO frame_album_assets VALUES (?,?,?)", [(fid, aid, x) for x in ids])

    # ---------------- what a frame may show ----------------

    def shown(f: dict) -> set[str]:
        """Photos only, always within what the family TV may show; albums narrow, never widen."""
        ok = tv.allowed_ids()
        photos = {x["id"] for x in db.r.execute("SELECT id FROM tv_assets WHERE video = 0").fetchall()} & ok
        out: set[str] = set(photos) if f["family"] else set()
        albums = {x["asset_id"] for x in db.r.execute(
            "SELECT asset_id FROM frame_album_assets WHERE frame_id = ?", (f["id"],)).fetchall()}
        return out | (albums & photos)

    def item(row, loved: set[str], memory: bool = False) -> dict:
        return {"id": row["id"], "taken": row["taken"], "city": row["city"], "ratio": row["ratio"],
                "memory": memory, "loved": row["id"] in loved}

    def feed(f: dict) -> dict:
        ok = shown(f)
        rows = [x for x in db.r.execute("SELECT id, taken, city, ratio FROM tv_assets ORDER BY taken DESC").fetchall()
                if x["id"] in ok]
        loved = {x["asset_id"] for x in db.r.execute("SELECT asset_id FROM frame_hearts WHERE frame_id = ?",
                                                    (f["id"],)).fetchall()}
        recent = rows[:RECENT]
        taken_recent = {x["id"] for x in recent}
        today = datetime.now()
        on_day = [x for x in rows if x["id"] not in taken_recent and _same_day(x["taken"], today)
                  and datetime.fromtimestamp(x["taken"] / 1000).year < today.year]
        day_ids = {x["id"] for x in on_day}
        older = [x for x in rows if x["id"] not in taken_recent and x["id"] not in day_ids]
        # Older photos change once a day (the same mix all day, a new one tomorrow), per frame.
        rnd = random.Random(today.toordinal() * 1009 + f["id"])
        pick = rnd.sample(older, min(len(older), max(0, MEMORIES - min(len(on_day), 30))))
        memories = on_day[:30] + pick
        return {"name": f["name"], "night": night_of(f), "total": len(rows),
                "recent": [item(x, loved) for x in recent],
                "memories": [item(x, loved, memory=True) for x in memories]}

    # ---------------- for family members (adults and the admin) ----------------

    def describe(row, names: dict) -> dict:
        albums = [{"id": a["album_id"], "name": a["name"]} for a in db.r.execute(
            "SELECT album_id, name FROM frame_albums WHERE frame_id = ? ORDER BY name", (row["id"],)).fetchall()]
        return {"id": row["id"], "name": row["name"], "place": row["place"], "family": bool(row["family"]),
                "albums": albums, "night": night_of(row), "linked": row["key_hash"] is not None,
                "device": row["device"], "last_seen": row["last_seen"], "added_by": names.get(row["created_by"], ""),
                "mine": None}

    def reach() -> dict:
        from .privacy import DOMAIN, access_of
        access = access_of(cfg.public_url)
        return {"access": access, "remote": access == DOMAIN, "note": None if access == DOMAIN else REMOTE_NOTE}

    def new_code(c, fid: int) -> dict:
        code = "".join(secrets.choice(CODE_ALPHABET) for _ in range(10))
        expires = now() + CODE_HOURS * 3600
        c.execute("DELETE FROM frame_codes WHERE frame_id = ? OR expires_at < ?", (fid, now()))
        c.execute("INSERT INTO frame_codes VALUES (?,?,?)", (_h(code), fid, expires))
        base = cfg.public_url.rstrip("/")
        link = f"bippic://frame?s={urllib.parse.quote(base, safe='')}&c={code}"
        from .family import pin_applies
        if getattr(cfg, "tls_fingerprint", None) and pin_applies(base):
            link += f"&fp={cfg.tls_fingerprint}"
        return {"code": code, "link": link, "expires_at": expires}

    @r.get("/family/frames")
    def list_frames(m: dict = Depends(adult)):
        names = {x["immich_id"]: (x["name"] or "").split(" ")[0] for x in db.r.execute("SELECT immich_id, name FROM members").fetchall()}
        rows = db.r.execute("SELECT * FROM frames ORDER BY name").fetchall()
        out = []
        for x in rows:
            d = describe(x, names)
            d["mine"] = x["created_by"] == m["immich_id"] or m["role"] == "admin"   # may change or remove it
            out.append(d)
        return {"frames": out, "reach": reach()}

    @r.post("/family/frames")
    def add_frame(body: FrameIn, m: dict = Depends(adult), x_api_key: Optional[str] = Header(None)):
        if (body.night_from is None) != (body.night_to is None) or (body.night_from is not None and body.night_from == body.night_to):
            raise HTTPException(422, "Night hours need a start and a different end")
        albums = list(dict.fromkeys(body.albums))
        if not body.family and not albums:
            raise HTTPException(422, "Choose what the frame shows: family photos, or an album")
        if db.r.execute("SELECT COUNT(*) FROM frames").fetchone()[0] >= 20:
            raise HTTPException(409, "That's a lot of photo frames: remove one first")
        resolved = {a: album(x_api_key, a) for a in albums}
        with db.tx() as c:
            fid = c.execute("INSERT INTO frames (name, created_by, created_at, place, family, night_from, night_to) "
                            "VALUES (?,?,?,?,?,?,?)", (clean(body.name), m["immich_id"], now(), body.place, int(body.family),
                                                       body.night_from, body.night_to)).lastrowid
            set_albums(c, fid, resolved)
            code = new_code(c, fid)
        return {"id": fid, "name": clean(body.name), **code, "reach": reach()}

    @r.put("/family/frames/{fid}")
    def change_frame(fid: int, body: FrameChange, m: dict = Depends(adult), x_api_key: Optional[str] = Header(None)):
        with db.tx() as c:
            row = own(c, fid, m)
        family = row["family"] if body.family is None else int(body.family)
        resolved = None
        if body.albums is not None:
            resolved = {a: album(x_api_key, a) for a in dict.fromkeys(body.albums)}
        has_albums = bool(resolved) if resolved is not None else db.r.execute(
            "SELECT 1 FROM frame_albums WHERE frame_id = ?", (fid,)).fetchone() is not None
        if not family and not has_albums:
            raise HTTPException(422, "Choose what the frame shows: family photos, or an album")
        nf, nt = row["night_from"], row["night_to"]
        if body.no_night:
            nf = nt = None
        elif body.night_from is not None or body.night_to is not None:
            if body.night_from is None or body.night_to is None or body.night_from == body.night_to:
                raise HTTPException(422, "Night hours need a start and a different end")
            nf, nt = body.night_from, body.night_to
        with db.tx() as c:
            c.execute("UPDATE frames SET name = ?, place = ?, family = ?, night_from = ?, night_to = ? WHERE id = ?",
                      (clean(body.name) if body.name else row["name"], body.place or row["place"], family, nf, nt, fid))
            if resolved is not None:
                set_albums(c, fid, resolved)
        return {"ok": True}

    @r.post("/family/frames/{fid}/code")
    def frame_code(fid: int, m: dict = Depends(adult)):
        """A new QR code for this frame (a new tablet, or the first one's code ran out)."""
        with db.tx() as c:
            own(c, fid, m)
            return new_code(c, fid)

    @r.post("/family/frames/{fid}/tv/{tv_code}")
    def link_tv(fid: int, tv_code: str, m: dict = Depends(adult)):
        """BipPic TV shows its link code; this links that TV as this frame (not as a family TV)."""
        code = tv_code.strip().upper().replace("-", "").replace(" ", "")
        with db.tx() as c:
            row = own(c, fid, m)
            pair = c.execute("SELECT * FROM tv_pairs WHERE code_hash = ? AND expires_at >= ?", (_h(code), now())).fetchone()
            if pair is None or pair["api_key"]:
                raise HTTPException(404, "This TV code is not valid any more. Show a new one on the TV.")
            key = KEY_PREFIX + secrets.token_urlsafe(32)
            c.execute("UPDATE frames SET key_hash = ?, device = ?, linked_at = ?, last_seen = NULL WHERE id = ?",
                      (_h(key), "tv · " + clean(pair["tv_name"], 50), now(), fid))
            # Handed to the TV once through its own pairing (family.py's tv_pair_status), then forgotten.
            c.execute("UPDATE tv_pairs SET api_key = ?, name = ?, user_id = ?, role = 'frame' WHERE code_hash = ?",
                      (key, row["name"], m["immich_id"], _h(code)))
        return {"ok": True, "frame": row["name"]}

    @r.delete("/family/frames/{fid}")
    def remove_frame(fid: int, m: dict = Depends(adult)):
        """Removed: its key stops working at once (the next request gets 401 and the frame goes blank)."""
        with db.tx() as c:
            own(c, fid, m)
            c.execute("DELETE FROM frame_codes WHERE frame_id = ?", (fid,))
            c.execute("DELETE FROM frame_album_assets WHERE frame_id = ?", (fid,))
            c.execute("DELETE FROM frame_albums WHERE frame_id = ?", (fid,))
            c.execute("DELETE FROM frames WHERE id = ?", (fid,))
        return {"ok": True}

    @r.post("/family/frames/refresh")
    def refresh(m: dict = Depends(adult), x_api_key: Optional[str] = Header(None)):
        """The albums of the frames this person added: their new photos (the phone calls this now and then)."""
        rows = db.r.execute("SELECT a.frame_id, a.album_id FROM frame_albums a JOIN frames f ON f.id = a.frame_id "
                            "WHERE f.created_by = ?", (m["immich_id"],)).fetchall()
        n = 0
        for x in rows:
            try:
                name, ids = album(x_api_key, x["album_id"])
            except HTTPException:
                continue                       # no longer theirs to see: kept as it was
            with db.tx() as c:
                c.execute("UPDATE frame_albums SET name = ? WHERE frame_id = ? AND album_id = ?", (name, x["frame_id"], x["album_id"]))
                c.execute("DELETE FROM frame_album_assets WHERE frame_id = ? AND album_id = ?", (x["frame_id"], x["album_id"]))
                c.executemany("INSERT OR IGNORE INTO frame_album_assets VALUES (?,?,?)",
                              [(x["frame_id"], x["album_id"], i) for i in ids])
            n += 1
        return {"albums": n}

    # ---- hearts, seen by the family (every member; no notifications) ----

    @r.get("/family/frames/hearts")
    def my_hearts(m: dict = Depends(member_dep)):
        """Hearts on my photos these last 60 days, newest first, and how many are new since I last looked."""
        rows = db.r.execute(
            "SELECT h.asset_id, h.frame_name, h.at, a.taken, a.city FROM frame_hearts h LEFT JOIN tv_assets a ON a.id = h.asset_id "
            "WHERE h.owner = ? AND h.at > ? ORDER BY h.at DESC LIMIT 200", (m["immich_id"], now() - 60 * 86400)).fetchall()
        seen = db.r.execute("SELECT at FROM frame_seen WHERE immich_id = ?", (m["immich_id"],)).fetchone()
        since = seen["at"] if seen else 0
        return {"hearts": [{"asset_id": x["asset_id"], "frame": x["frame_name"], "at": x["at"], "taken": x["taken"] or 0,
                            "city": x["city"]} for x in rows],
                "new": sum(1 for x in rows if x["at"] > since)}

    @r.post("/family/frames/hearts/seen")
    def hearts_seen(m: dict = Depends(member_dep)):
        with db.tx() as c:
            c.execute("INSERT OR REPLACE INTO frame_seen VALUES (?, ?)", (m["immich_id"], now()))
        return {"ok": True}

    @r.get("/family/frames/hearts/{asset_id}")
    def photo_hearts(asset_id: str, m: dict = Depends(member_dep)):
        """Who loved this photo on a frame: "Grandma's TV loved this"."""
        if not UUID.match(asset_id):
            raise HTTPException(404, "not found")
        rows = db.r.execute("SELECT frame_name, at FROM frame_hearts WHERE asset_id = ? ORDER BY at DESC", (asset_id,)).fetchall()
        return [{"frame": x["frame_name"], "at": x["at"]} for x in rows]

    # ---------------- for the frame itself ----------------

    @r.post("/family/frameapp/link")
    def link(body: FrameLinkIn, request: Request):
        """A tablet scanned its frame QR code: used once; this device gets its frame key (only its hash kept)."""
        limit("frame:" + (request.client.host if request.client else "?"))
        code = body.code.strip().upper().replace("-", "").replace(" ", "")
        device = clean(body.device, 50) or "tablet"
        key = KEY_PREFIX + secrets.token_urlsafe(32)
        with db.tx() as c:
            row = c.execute("SELECT f.* FROM frame_codes k JOIN frames f ON f.id = k.frame_id "
                            "WHERE k.code_hash = ? AND k.expires_at >= ?", (_h(code), now())).fetchone()
            if row is None:
                raise HTTPException(404, "This frame code is not valid any more. Ask for a new one.")
            c.execute("DELETE FROM frame_codes WHERE frame_id = ?", (row["id"],))
            c.execute("UPDATE frames SET key_hash = ?, device = ?, linked_at = ?, last_seen = ? WHERE id = ?",
                      (_h(key), "tablet · " + device, now(), now(), row["id"]))
        return {"frame_key": key, "name": row["name"], "night": night_of(row)}

    @r.get("/family/frameapp/feed")
    def frame_feed(f: dict = Depends(frame)):
        return feed(f)

    @r.get("/family/frameapp/photo/{asset_id}")
    def frame_photo(asset_id: str, f: dict = Depends(frame)):
        if not UUID.match(asset_id) or asset_id not in shown(f):
            raise HTTPException(404, "not on this frame")
        resp = tv.immich("GET", f"/api/assets/{asset_id}/thumbnail?size=preview")
        if resp.status_code != 200:
            raise HTTPException(resp.status_code, "photo unavailable")
        return Response(resp.content, media_type=resp.headers.get("content-type", "image/jpeg"),
                        headers={"Cache-Control": "private, max-age=86400"})

    @r.post("/family/frameapp/heart/{asset_id}")
    def heart(asset_id: str, f: dict = Depends(frame)):
        """The big heart: only on a photo this frame may show. Pressed again later: the newest time is kept."""
        if not UUID.match(asset_id) or asset_id not in shown(f):
            raise HTTPException(404, "not on this frame")
        owner = db.r.execute("SELECT owner FROM tv_assets WHERE id = ?", (asset_id,)).fetchone()
        with db.tx() as c:
            c.execute("INSERT INTO frame_hearts (frame_id, frame_name, asset_id, owner, at) VALUES (?,?,?,?,?) "
                      "ON CONFLICT(frame_id, asset_id) DO UPDATE SET at = excluded.at, frame_name = excluded.frame_name",
                      (f["id"], f["name"], asset_id, owner["owner"] if owner else None, now()))
        return {"ok": True}

    return r


def frame_names(db: Database) -> list[str]:
    """For the Privacy check: the family's photo frames, by name."""
    try:
        return [x["name"] for x in db.r.execute("SELECT name FROM frames ORDER BY name").fetchall()]
    except Exception:
        return []


def _same_day(ms: int, today: datetime) -> bool:
    d = datetime.fromtimestamp(ms / 1000)
    return d.month == today.month and abs(d.day - today.day) <= 1
