"""The family TV: "everything, except…".

One Immich account, "Family TV", receives read-only partner sharing from every family member (on
by default, each can opt out from their phone). This module:

- creates that account and its read-only key (server-side only, never sent to a TV),
- indexes what it can see (timeline incl. partners) every few minutes,
- applies the exceptions: automatic (screenshots, documents, blurry shots, duplicates and bursts:
  only the best one is kept) and manual (photos, albums, people, periods hidden from a phone),
- serves the TVs only what is allowed, proxying every image itself: a hidden photo can never
  reach a TV, whatever the TV asks for,
- carries "Show on TV" from a phone to a chosen TV.

TVs authenticate with a device token (X-TV-Token) issued when a family member links them.
"""
import hashlib
import io
import json
import logging
import random
import re
import secrets
import threading
import time
from collections import defaultdict
from datetime import datetime, timezone
from typing import Optional

import httpx
from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel, Field

from .db import Database, now

log = logging.getLogger("bippic.tv")

SCHEMA = """
CREATE TABLE IF NOT EXISTS tv_kv (k TEXT PRIMARY KEY, v TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS tv_devices (
    id          INTEGER PRIMARY KEY,
    name        TEXT NOT NULL,
    token_hash  TEXT NOT NULL UNIQUE,
    linked_by   TEXT NOT NULL,
    created_at  INTEGER NOT NULL,
    last_seen   INTEGER
);
CREATE TABLE IF NOT EXISTS tv_assets (     -- what the Family TV account can see
    id          TEXT PRIMARY KEY,
    owner       TEXT NOT NULL,
    taken       INTEGER NOT NULL,
    video       INTEGER NOT NULL,
    city        TEXT,
    ratio       REAL NOT NULL,
    filename    TEXT,
    mime        TEXT,
    make        TEXT,
    dup         TEXT,                       -- Immich duplicate group
    size        INTEGER,
    sharp       REAL,                       -- sharpness (variance of the Laplacian on the thumbnail)
    auto        TEXT,                       -- why it is left out automatically (null = shown)
    seen_at     INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS tv_assets_taken ON tv_assets(taken DESC);
CREATE TABLE IF NOT EXISTS tv_rules (       -- exceptions set from a phone
    id          INTEGER PRIMARY KEY,
    owner       TEXT NOT NULL,              -- the member who set it
    kind        TEXT NOT NULL,              -- asset | album | person | range
    value       TEXT NOT NULL,
    label       TEXT NOT NULL,
    created_at  INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS tv_hidden (      -- assets hidden by a rule (album/person rules refreshed by the phone)
    asset_id    TEXT NOT NULL,
    rule_id     INTEGER NOT NULL REFERENCES tv_rules(id) ON DELETE CASCADE,
    PRIMARY KEY (asset_id, rule_id)
);
CREATE TABLE IF NOT EXISTS tv_forced (asset_id TEXT PRIMARY KEY);   -- "show anyway" over an automatic exception
CREATE TABLE IF NOT EXISTS tv_cast (
    id          INTEGER PRIMARY KEY,
    tv_id       INTEGER NOT NULL,
    asset_ids   TEXT NOT NULL,
    mode        TEXT NOT NULL,
    sender      TEXT NOT NULL,
    created_at  INTEGER NOT NULL,
    delivered   INTEGER NOT NULL DEFAULT 0
);
"""

TV_PERMISSIONS = ["asset.read", "asset.view", "asset.download", "timeline.read", "album.read",
                  "memory.read", "partner.read", "partner.update", "user.read"]
SCREENSHOT = re.compile(r"(screenshot|screen_shot|screen shot|capture d.?écran|scrnshot)", re.I)
DOCUMENT_QUERIES = ["a photo of a receipt", "a scanned document with text", "an identity card or passport",
                    "a screenshot of a phone screen", "a whiteboard or paper with handwriting"]


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


class CastIn(BaseModel):
    tv_id: int
    asset_ids: list[str] = Field(min_length=1, max_length=500)
    mode: str = Field(default="photo", pattern="^(photo|slideshow)$")


class HideIn(BaseModel):
    asset_ids: list[str] = Field(default_factory=list, max_length=20000)
    kind: str = Field(default="asset", pattern="^(asset|album|person|range)$")
    value: str = Field(default="", max_length=200)
    label: str = Field(default="", max_length=120)


class IdsIn(BaseModel):
    asset_ids: list[str] = Field(min_length=1, max_length=20000)


class TvService:
    def __init__(self, db: Database, cfg, member_dep):
        self.db, self.cfg, self.member = db, cfg, member_dep
        with db.lock:
            db.conn.executescript(SCHEMA)
            # Where each photo was taken (for the TV's maps), added 2026-11-25.
            have = {r[1] for r in db.conn.execute("PRAGMA table_info(tv_assets)").fetchall()}
            # A video's length in seconds (for BipPlay's "Our videos"), added 2026-12-02; 0 = unknown.
            for col, kind in (("lat", "REAL"), ("lon", "REAL"), ("country", "TEXT"), ("geo", "INTEGER NOT NULL DEFAULT 0"),
                              ("dur", "INTEGER")):
                if col not in have:
                    db.conn.execute(f"ALTER TABLE tv_assets ADD COLUMN {col} {kind}")
            db.conn.commit()
        self.maps = getattr(cfg, "maps", None)
        self.http: httpx.Client = cfg.client
        self.lock = threading.Lock()
        self._stop = threading.Event()
        self._allowed: Optional[tuple[float, set]] = None
        self._feed: Optional[tuple[float, set, dict]] = None
        # People and favourites (owner, 2026-11-30): kept in memory only, rebuilt by the background
        # sync, so the server never stores who is in which photo. Each TV request only reads them.
        self._people: list[dict] = []            # [{"id", "name", "assets": set}] named, not hidden
        self._people_at = 0.0
        self._favorites: set[str] = set()
        self._faces: dict[str, tuple[str, bytes]] = {}   # person id -> (photo it was cut from, JPEG)
        self.people_min = 8                      # a person gets a tile with at least this many TV photos
        self.people_max = 12
        # The weekly digest's highlights (digest.py sets it): the TV's "This week" row. Given the allowed set,
        # returns ids from it only.
        self.week_pick = None

    def invalidate(self) -> None:
        """Something changed what the TV may show (hide, unhide, a new index)."""
        self._allowed = None
        self._feed = None

    # ---------------- the Family TV Immich account ----------------

    def kv(self, k: str) -> Optional[str]:
        r = self.db.r.execute("SELECT v FROM tv_kv WHERE k = ?", (k,)).fetchone()
        return r["v"] if r else None

    def set_kv(self, k: str, v: str) -> None:
        with self.db.tx() as c:
            c.execute("INSERT OR REPLACE INTO tv_kv VALUES (?, ?)", (k, v))

    def ensure_account(self) -> Optional[str]:
        """Creates "Family TV" in Immich (once) and keeps its read-only API key on the server."""
        if self.kv("key") and self.kv("user_id"):
            return self.kv("user_id")
        email = self.kv("email") or f"family-tv-{secrets.token_hex(3)}@bippic.home"
        password = self.kv("password") or secrets.token_urlsafe(32)
        self.set_kv("email", email); self.set_kv("password", password)
        base, admin = self.cfg.immich_url, {"x-api-key": self.cfg.immich_admin_key}
        if not self.kv("user_id"):
            r = self.http.post(base + "/api/admin/users", headers=admin, json={
                "email": email, "name": "Family TV", "password": password, "shouldChangePassword": False, "notify": False})
            if r.status_code >= 400:
                log.warning("could not create the Family TV account: %s %s", r.status_code, r.text[:200])
                return None
            self.set_kv("user_id", r.json()["id"])
        login = self.http.post(base + "/api/auth/login", json={"email": email, "password": password})
        if login.status_code >= 400:
            log.warning("Family TV login failed: %s", login.status_code)
            return None
        token = login.json()["accessToken"]
        k = self.http.post(base + "/api/api-keys", headers={"Authorization": f"Bearer {token}"},
                           json={"name": "BipPic family TV (server)", "permissions": TV_PERMISSIONS})
        if k.status_code >= 400:
            log.warning("Family TV key failed: %s %s", k.status_code, k.text[:200])
            return None
        self.set_kv("key", k.json()["secret"])
        self.http.post(base + "/api/auth/logout", headers={"Authorization": f"Bearer {token}"})
        return self.kv("user_id")

    def immich(self, method: str, path: str, **kw) -> httpx.Response:
        return self.http.request(method, self.cfg.immich_url + path, headers={"x-api-key": self.kv("key") or ""}, **kw)

    def immich_admin(self, method: str, path: str, **kw) -> httpx.Response:
        """With the server's admin key: only for the family's named people (Immich keeps faces per
        account, and the Family TV account owns no photos, so it has no people of its own)."""
        return self.http.request(method, self.cfg.immich_url + path, headers={"x-api-key": self.cfg.immich_admin_key}, **kw)

    # ---------------- indexing (background) ----------------

    def sync_once(self) -> None:
        if not self.ensure_account():
            return
        # Partners who share with the TV: make their photos part of its timeline.
        r = self.immich("GET", "/api/partners?direction=shared-with")
        if r.status_code == 200:
            for p in r.json():
                if not p.get("inTimeline"):
                    self.immich("PUT", f"/api/partners/{p['id']}", json={"inTimeline": True})
        buckets = self.immich("GET", "/api/timeline/buckets?visibility=timeline&withPartners=true")
        if buckets.status_code != 200:
            return
        stamp = now()
        for b in buckets.json():
            o = self.immich("GET", f"/api/timeline/bucket?visibility=timeline&withPartners=true&timeBucket={b['timeBucket']}").json()
            ids = o.get("id", [])
            with self.db.tx() as c:
                for i, aid in enumerate(ids):
                    taken = _ts(o["fileCreatedAt"][i])
                    city = (o.get("city") or [None] * len(ids))[i]
                    c.execute("""INSERT INTO tv_assets (id, owner, taken, video, city, ratio, seen_at) VALUES (?,?,?,?,?,?,?)
                                 ON CONFLICT(id) DO UPDATE SET taken = excluded.taken, city = excluded.city, seen_at = excluded.seen_at""",
                              (aid, o["ownerId"][i], taken, 0 if o["isImage"][i] else 1, city or None,
                               float(o.get("ratio", [1] * len(ids))[i] or 1), stamp))
        with self.db.tx() as c:   # gone from the server (deleted, unshared): forget
            c.execute("DELETE FROM tv_assets WHERE seen_at < ?", (stamp,))
        self._details()
        self._documents()
        self._sharpness()
        self._decide()
        self._index_favorites()
        self._index_people()
        self.invalidate()

    def _search_ids(self, call, query: dict, pages: int) -> set[str]:
        """Asset ids from Immich's metadata search (POST /api/search/metadata), a few pages at most."""
        out: set[str] = set()
        page = 1
        for _ in range(pages):
            r = call("POST", "/api/search/metadata", json={**query, "size": 1000, "page": page})
            if r.status_code != 200:
                break
            assets = (r.json() or {}).get("assets") or {}
            out |= {a["id"] for a in assets.get("items", []) if a.get("id")}
            nxt = assets.get("nextPage")
            if not nxt:
                break
            page = int(nxt)
        return out

    def _index_favorites(self) -> None:
        """The family's favourite photos. The TV account sees its partners' photos, so its search finds
        their favourites; the admin's own search is asked too, in case. Whether the TV may show each
        one is checked at every feed."""
        try:
            fav = self._search_ids(self.immich, {"isFavorite": True}, 5)
            fav |= self._search_ids(self.immich_admin, {"isFavorite": True}, 5)
        except Exception:
            log.warning("could not read the favourites", exc_info=True)
            return
        self._favorites = fav

    def _index_people(self) -> None:
        """Named people (not hidden in Immich, not hidden from the TV by a rule), with their photos.
        One search per person, so at most every 6 hours."""
        if self._people and time.time() - self._people_at < 6 * 3600:
            return
        try:
            r = self.immich_admin("GET", "/api/people?withHidden=false&size=500")
            if r.status_code != 200:
                return
            data = r.json()
            people = data.get("people", []) if isinstance(data, dict) else data
            ruled = {x["value"] for x in self.db.r.execute("SELECT value FROM tv_rules WHERE kind = 'person'").fetchall()}
            named = [p for p in people if (p.get("name") or "").strip() and not p.get("isHidden") and p.get("id") not in ruled]
            # Immich lists the people with the most photos first; 40 is plenty to find the top 12.
            out = []
            for p in named[:40]:
                ids = self._search_ids(self.immich_admin, {"personIds": [p["id"]]}, 2)
                if ids:
                    out.append({"id": p["id"], "name": p["name"].strip(), "assets": ids})
        except Exception:
            log.warning("could not read the family's people", exc_info=True)
            return
        self._people, self._people_at = out, time.time()
        self._faces.clear()

    def _details(self, batch: int = 400) -> None:
        rows = self.db.r.execute("SELECT id FROM tv_assets WHERE filename IS NULL OR geo = 0 OR (video = 1 AND dur IS NULL) "
                                 "LIMIT ?", (batch,)).fetchall()
        for row in rows:
            r = self.immich("GET", f"/api/assets/{row['id']}")
            if r.status_code != 200:
                continue
            a = r.json()
            exif = a.get("exifInfo") or {}
            lat, lon = exif.get("latitude"), exif.get("longitude")
            ok = isinstance(lat, (int, float)) and isinstance(lon, (int, float)) and (lat or lon)
            with self.db.tx() as c:
                c.execute("UPDATE tv_assets SET filename = ?, mime = ?, make = ?, dup = ?, size = ?, lat = ?, lon = ?, "
                          "country = ?, geo = 1, dur = ? WHERE id = ?",
                          (a.get("originalFileName") or "", a.get("originalMimeType") or "", exif.get("make") or "",
                           a.get("duplicateId"), exif.get("fileSizeInByte") or 0, float(lat) if ok else None,
                           float(lon) if ok else None, exif.get("country") or None, _seconds(a.get("duration")), row["id"]))

    def _documents(self) -> None:
        """Documents/receipts/IDs found by Immich's own smart search (the top matches only)."""
        if self.kv("docs_at") and now() - int(self.kv("docs_at")) < 6 * 3600:
            return
        found: set[str] = set()
        for q in DOCUMENT_QUERIES:
            r = self.immich("POST", "/api/search/smart", json={"query": q, "size": 40})
            if r.status_code == 200:
                found |= {a["id"] for a in r.json()["assets"]["items"]}
        self.set_kv("docs", json.dumps(sorted(found)))
        self.set_kv("docs_at", str(now()))

    def _sharpness(self, batch: int = 150) -> None:
        try:
            import numpy as np
            from PIL import Image
        except ImportError:
            return
        rows = self.db.r.execute("SELECT id FROM tv_assets WHERE sharp IS NULL AND video = 0 LIMIT ?", (batch,)).fetchall()
        for row in rows:
            r = self.immich("GET", f"/api/assets/{row['id']}/thumbnail?size=thumbnail")
            score = -1.0
            if r.status_code == 200:
                try:
                    g = np.asarray(Image.open(io.BytesIO(r.content)).convert("L"), dtype=np.float32)
                    lap = (-4 * g[1:-1, 1:-1] + g[:-2, 1:-1] + g[2:, 1:-1] + g[1:-1, :-2] + g[1:-1, 2:])
                    score = float(lap.var())
                except Exception:
                    score = -1.0
            with self.db.tx() as c:
                c.execute("UPDATE tv_assets SET sharp = ? WHERE id = ?", (score, row["id"]))

    def _decide(self) -> None:
        """Automatic exceptions. Duplicates and bursts keep their best photo (sharpest, then largest)."""
        docs = set(json.loads(self.kv("docs") or "[]"))
        rows = self.db.r.execute("SELECT * FROM tv_assets ORDER BY owner, taken").fetchall()
        reason: dict[str, Optional[str]] = {}
        groups: dict[str, list] = defaultdict(list)
        burst: list = []
        last = None
        for r in rows:
            why = None
            if not r["video"]:
                if SCREENSHOT.search(r["filename"] or "") or ((r["mime"] or "").endswith("png") and not r["make"]):
                    why = "screenshot"
                elif r["id"] in docs:
                    why = "document"
                elif r["sharp"] is not None and 0 <= r["sharp"] < 12:
                    why = "blurry"
            reason[r["id"]] = why
            if r["dup"]:
                groups["d:" + r["dup"]].append(r)
            # Bursts: same person, photos less than 2 s apart.
            if last is not None and r["owner"] == last["owner"] and not r["video"] and r["taken"] - last["taken"] <= 2000:
                burst.append(r)
            else:
                if len(burst) > 1:
                    groups["b:" + burst[0]["id"]] = list(burst)
                burst = [r] if not r["video"] else []
            last = r
        if len(burst) > 1:
            groups["b:" + burst[0]["id"]] = list(burst)
        for g in groups.values():
            best = max(g, key=lambda x: ((x["sharp"] or 0), (x["size"] or 0)))
            for x in g:
                if x["id"] != best["id"] and reason.get(x["id"]) is None:
                    reason[x["id"]] = "duplicate" if g[0]["dup"] and x["dup"] == g[0]["dup"] else "burst"
        with self.db.tx() as c:
            for aid, why in reason.items():
                c.execute("UPDATE tv_assets SET auto = ? WHERE id = ?", (why, aid))

    def start(self) -> None:
        def loop():
            while not self._stop.is_set():
                try:
                    with self.lock:
                        self.sync_once()
                except Exception:
                    log.exception("tv sync failed")
                self._stop.wait(600)
        threading.Thread(target=loop, name="tv-sync", daemon=True).start()

    # ---------------- what a TV may see ----------------

    def allowed_ids(self) -> set[str]:
        # Every picture a TV loads asks this: computed once, kept until something changes (or 2 min).
        cached = self._allowed
        if cached and time.time() - cached[0] < 120:
            return cached[1]
        ok = self._compute_allowed()
        self._allowed = (time.time(), ok)
        return ok

    def _compute_allowed(self) -> set[str]:
        rows = self.db.r.execute(
            "SELECT a.id FROM tv_assets a WHERE (a.auto IS NULL OR a.id IN (SELECT asset_id FROM tv_forced)) "
            "AND a.id NOT IN (SELECT asset_id FROM tv_hidden)").fetchall()
        hidden_ranges = self.db.r.execute("SELECT value FROM tv_rules WHERE kind = 'range'").fetchall()
        ok = {r["id"] for r in rows}
        if hidden_ranges:
            spans = [tuple(int(x) for x in r["value"].split(":")) for r in hidden_ranges]
            taken = {r["id"]: r["taken"] for r in self.db.r.execute("SELECT id, taken FROM tv_assets").fetchall()}
            ok = {i for i in ok if not any(a <= taken.get(i, 0) <= b for a, b in spans)}
        return ok

    def feed(self) -> dict:
        # Built once and kept until what the TV may show changes (or 2 minutes): several TVs, weak server.
        ok = self.allowed_ids()
        cached = self._feed
        if cached and cached[1] is ok and time.time() - cached[0] < 120:
            return cached[2]
        f = self._build_feed(ok)
        self._feed = (time.time(), ok, f)
        return f

    def people_sections(self, ok: set) -> list[tuple[dict, set]]:
        """The family's named people with enough photos the TV may show, the most photographed first."""
        found = []
        ruled = {x["value"] for x in self.db.r.execute("SELECT value FROM tv_rules WHERE kind = 'person'").fetchall()}
        for p in self._people:
            if p["id"] in ruled:              # hidden from the TV from a phone: no tile either
                continue
            mine = p["assets"] & ok
            if len(mine) >= self.people_min:
                found.append((p, mine))
        found.sort(key=lambda x: -len(x[1]))
        return found[:self.people_max]

    def _build_feed(self, ok: set) -> dict:
        rows = [dict(r) for r in self.db.r.execute(
                    "SELECT id, owner, taken, video, city, ratio, lat, lon, country FROM tv_assets ORDER BY taken DESC").fetchall()
                if r["id"] in ok]
        # Whose photo it is, by first name (shown on the TV only when more than one person shares).
        names = {m["immich_id"]: (m["name"] or "").split(" ")[0] for m in
                 self.db.r.execute("SELECT immich_id, name FROM members WHERE status = 'active'").fetchall()}
        several = len({r["owner"] for r in rows}) > 1
        item = lambda r: {"id": r["id"], "taken": r["taken"], "video": bool(r["video"]), "city": r["city"], "ratio": r["ratio"],
                          "by": names.get(r["owner"]) if several else None, "country": r["country"],
                          "geo": r["lat"] is not None and r["lon"] is not None}
        today = datetime.now()
        sections = []
        on_day = [r for r in rows if _same_day(r["taken"], today) and _year(r["taken"]) < today.year]
        if on_day:
            sections.append({"title": "On this day", "kind": "memory", "items": [item(r) for r in on_day[:200]]})
        sections.append({"title": "Recent", "kind": "row", "items": [item(r) for r in rows[:120]]})
        # This week: the weekly digest's best photos of the last 7 days (only what the TV may show).
        if self.week_pick is not None:
            try:
                by_id = {r["id"]: r for r in rows}
                week = [by_id[i] for i in self.week_pick(ok) if i in by_id]
            except Exception:
                log.warning("could not pick this week's photos", exc_info=True)
                week = []
            if len(week) >= 3:
                sections.append({"title": "This week", "kind": "week", "items": [item(r) for r in week]})
        # Favourites: only those the TV may show (rows already are), the newest first.
        favs = [r for r in rows if r["id"] in self._favorites]
        if favs:
            sections.append({"title": "Favorites", "kind": "favorites", "items": [item(r) for r in favs[:300]]})
        # People: a row of faces; each opens that person's photos (only those the TV may show).
        for p, mine in self.people_sections(ok):
            pr = [r for r in rows if r["id"] in mine]
            sections.append({"title": p["name"], "kind": "person", "person": p["id"], "items": [item(r) for r in pr[:300]]})
        for t in _trips(rows)[:12]:
            sections.append({"title": t["title"], "kind": "trip", "items": [item(r) for r in t["rows"][:300]]})
        # Places: the towns with the most photos (a map of each on the TV).
        by_city: dict[str, list] = defaultdict(list)
        for r in rows:
            if r["city"]:
                by_city[r["city"]].append(r)
        for city, pr in sorted(by_city.items(), key=lambda kv: -len(kv[1]))[:16]:
            if len(pr) < 8:
                break
            country = next((x["country"] for x in pr if x["country"]), None)
            sections.append({"title": city + (f", {country}" if country else ""), "kind": "place", "place": city,
                             "mapped": sum(1 for x in pr if x["lat"] is not None), "items": [item(r) for r in pr[:300]]})
        by_year: dict[int, list] = defaultdict(list)
        for r in rows:
            by_year[_year(r["taken"])].append(r)
        for y in sorted(by_year, reverse=True)[:12]:
            yr = by_year[y]
            step = max(1, len(yr) // 80)
            sections.append({"title": str(y), "kind": "year", "items": [item(r) for r in yr[::step][:80]]})
        return {"sections": sections, "total": len(rows)}

    def screensaver(self) -> list[dict]:
        f = self.feed()
        memory = [i for s in f["sections"] if s["kind"] == "memory" for i in s["items"] if not i["video"]]
        pool = [i for s in f["sections"] if s["kind"] in ("memory", "trip", "year", "favorites") for i in s["items"] if not i["video"]]
        return _saver_order(memory, pool)

    def face(self, person_id: str, ok: set) -> Optional[bytes]:
        """A person's face for the TV, cut by this server from one of their photos the TV may show
        (Immich's own face picture may come from a photo hidden from the TV). Kept in memory only."""
        p = next((x for x, _ in self.people_sections(ok) if x["id"] == person_id), None)
        if p is None:
            return None
        hit = self._faces.get(person_id)
        if hit and hit[0] in ok:
            return hit[1]
        try:
            from PIL import Image
        except ImportError:
            return None
        rows = self.db.r.execute("SELECT id FROM tv_assets WHERE video = 0 ORDER BY taken DESC").fetchall()
        tried = 0
        for row in rows:
            if row["id"] not in p["assets"] or row["id"] not in ok:
                continue
            tried += 1
            if tried > 6:                         # a few photos at most: the server is small
                break
            faces = self.immich_admin("GET", f"/api/faces?id={row['id']}")
            if faces.status_code != 200:
                continue
            box = next((b for b in faces.json() if (b.get("person") or {}).get("id") == person_id), None)
            if not box or not box.get("imageWidth") or not box.get("imageHeight"):
                continue
            pic = self.immich("GET", f"/api/assets/{row['id']}/thumbnail?size=preview")
            if pic.status_code != 200:
                continue
            try:
                img = Image.open(io.BytesIO(pic.content)).convert("RGB")
                sx, sy = img.width / box["imageWidth"], img.height / box["imageHeight"]
                x1, x2 = box["boundingBoxX1"] * sx, box["boundingBoxX2"] * sx
                y1, y2 = box["boundingBoxY1"] * sy, box["boundingBoxY2"] * sy
                # A square around the face with some room (hair, chin), kept inside the photo.
                cx, cy = (x1 + x2) / 2, (y1 + y2) / 2
                half = min(max(x2 - x1, y2 - y1) * 0.9, cx, cy, img.width - cx, img.height - cy)
                if half < 8:
                    continue
                crop = img.crop((int(cx - half), int(cy - half), int(cx + half), int(cy + half))).resize((256, 256))
                out = io.BytesIO()
                crop.save(out, "JPEG", quality=85)
            except Exception:
                continue
            self._faces[person_id] = (row["id"], out.getvalue())
            return out.getvalue()
        return None


def _saver_order(memory: list[dict], pool: list[dict], limit: int = 400) -> list[dict]:
    """The screensaver's list: today's memories first ("On this day", up to 60, oldest first), then
    the usual mix, shuffled. Each photo once; memories are marked so the TV can say so."""
    pool = list(pool)
    random.shuffle(pool)
    seen, out = set(), []
    for i in sorted(memory, key=lambda i: i["taken"])[:60]:
        if i["id"] not in seen:
            seen.add(i["id"]); out.append({**i, "memory": True})
    for i in pool:
        if i["id"] not in seen:
            seen.add(i["id"]); out.append(i)
    return out[:limit]


def _seconds(duration) -> int:
    """Immich's "H:MM:SS.mmm" (a video's length) in whole seconds; 0 when unknown (photos: "0:00:00.00000")."""
    try:
        h, m, sec = str(duration or "").split(":")
        return max(0, int(round(int(h) * 3600 + int(m) * 60 + float(sec))))
    except (ValueError, TypeError):
        return 0


def _ts(s: str) -> int:
    try:
        return int(datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp() * 1000)
    except Exception:
        return 0


def _year(ms: int) -> int:
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).year


def _same_day(ms: int, today: datetime) -> bool:
    d = datetime.fromtimestamp(ms / 1000)
    return d.month == today.month and abs(d.day - today.day) <= 1


def _trips(rows: list[dict]) -> list[dict]:
    """Trips: runs of days away from the most common city, with at least 15 photos."""
    cities = [r["city"] for r in rows if r["city"]]
    if not cities:
        return []
    home = max(set(cities), key=cities.count)
    asc = sorted((r for r in rows if r["city"] and r["city"] != home), key=lambda r: r["taken"])
    trips, cur = [], []
    for r in asc:
        if cur and (r["taken"] - cur[-1]["taken"] > 2 * 86_400_000):
            trips.append(cur); cur = []
        cur.append(r)
    if cur:
        trips.append(cur)
    out = []
    for t in trips:
        if len(t) < 15:
            continue
        main = max(set(x["city"] for x in t), key=[x["city"] for x in t].count)
        when = datetime.fromtimestamp(t[0]["taken"] / 1000).strftime("%B %Y")
        out.append({"title": f"{main} · {when}", "rows": sorted(t, key=lambda r: r["taken"]), "end": t[-1]["taken"],
                    "main": main})
    # Two trips to the same town in the same month (owner, 2026-11-30: the TV crashed on two
    # "San Francisco · November 2026"): those are named by their days instead.
    titles = [t["title"] for t in out]
    for t in out:
        if titles.count(t["title"]) > 1:
            a = datetime.fromtimestamp(t["rows"][0]["taken"] / 1000)
            b = datetime.fromtimestamp(t["rows"][-1]["taken"] / 1000)
            days = f"{a:%b} {a.day}" + (f"–{b.day}" if b.date() != a.date() and b.month == a.month
                                        else (f" – {b:%b} {b.day}" if b.date() != a.date() else ""))
            t["title"] = f"{t['main']} · {days}, {a.year}"
    seen: dict[str, int] = {}
    for t in out:                                      # still the same (same days): a number
        seen[t["title"]] = seen.get(t["title"], 0) + 1
        if seen[t["title"]] > 1:
            t["title"] += f" ({seen[t['title']]})"
    return sorted(out, key=lambda t: -t["end"])


def tv_router(db: Database, cfg, member_dep, admin_dep) -> tuple[APIRouter, TvService]:
    svc = TvService(db, cfg, member_dep)
    r = APIRouter()

    def tv(x_tv_token: Optional[str] = Header(None)) -> dict:
        if not x_tv_token:
            raise HTTPException(401, "missing TV token")
        row = db.r.execute("SELECT * FROM tv_devices WHERE token_hash = ?", (_h(x_tv_token),)).fetchone()
        if row is None:
            raise HTTPException(401, "this TV is not linked any more")
        with db.tx() as c:
            c.execute("UPDATE tv_devices SET last_seen = ? WHERE id = ?", (now(), row["id"]))
        return dict(row)

    # ---- for phones ----

    @r.get("/family/tv-account")
    def account(m: dict = Depends(member_dep)):
        uid = svc.kv("user_id") or svc.ensure_account()
        if not uid:
            raise HTTPException(503, "the family TV account isn't ready yet")
        return {"user_id": uid}

    @r.get("/family/tvs")
    def tvs(m: dict = Depends(member_dep)):
        rows = db.r.execute("SELECT id, name, last_seen FROM tv_devices ORDER BY name").fetchall()
        return [{"id": x["id"], "name": x["name"], "online": bool(x["last_seen"] and now() - x["last_seen"] < 40)} for x in rows]

    class TvRename(BaseModel):
        name: str = Field(min_length=1, max_length=40)

    @r.put("/family/tvs/{tv_id}")
    def rename_tv(tv_id: int, body: TvRename, a: dict = Depends(admin_dep)):
        with db.tx() as c:
            n = c.execute("UPDATE tv_devices SET name = ? WHERE id = ?", (body.name.strip(), tv_id)).rowcount
        if not n:
            raise HTTPException(404, "no such TV")
        return {"ok": True}

    @r.delete("/family/tvs/{tv_id}")
    def unlink_tv(tv_id: int, a: dict = Depends(admin_dep)):
        """The admin cuts a TV off: its token stops working at once."""
        with db.tx() as c:
            c.execute("DELETE FROM tv_cast WHERE tv_id = ?", (tv_id,))
            n = c.execute("DELETE FROM tv_devices WHERE id = ?", (tv_id,)).rowcount
        if not n:
            raise HTTPException(404, "no such TV")
        return {"ok": True}

    @r.post("/family/tv-cast")
    def cast(body: CastIn, m: dict = Depends(member_dep)):
        if db.r.execute("SELECT 1 FROM tv_devices WHERE id = ?", (body.tv_id,)).fetchone() is None:
            raise HTTPException(404, "no such TV")
        with db.tx() as c:
            c.execute("INSERT INTO tv_cast (tv_id, asset_ids, mode, sender, created_at) VALUES (?,?,?,?,?)",
                      (body.tv_id, json.dumps(body.asset_ids), body.mode, m["name"], now()))
        return {"ok": True}

    @r.post("/family/tv-hide")
    def hide(body: HideIn, m: dict = Depends(member_dep)):
        with db.tx() as c:
            if body.kind != "asset":
                old = c.execute("SELECT id FROM tv_rules WHERE owner = ? AND kind = ? AND value = ?",
                                (m["immich_id"], body.kind, body.value)).fetchone()
                rid = old["id"] if old else c.execute(
                    "INSERT INTO tv_rules (owner, kind, value, label, created_at) VALUES (?,?,?,?,?)",
                    (m["immich_id"], body.kind, body.value, body.label or body.kind, now())).lastrowid
                c.execute("DELETE FROM tv_hidden WHERE rule_id = ?", (rid,))      # refreshed with the current list
            else:
                rid = c.execute("INSERT INTO tv_rules (owner, kind, value, label, created_at) VALUES (?,?,?,?,?)",
                                (m["immich_id"], "asset", "", body.label or f"{len(body.asset_ids)} photos", now())).lastrowid
            for a in body.asset_ids:
                c.execute("INSERT OR IGNORE INTO tv_hidden VALUES (?, ?)", (a, rid))
        svc.invalidate()
        return {"rule_id": rid}

    @r.post("/family/tv-unhide")
    def unhide(body: IdsIn, m: dict = Depends(member_dep)):
        with db.tx() as c:
            for a in body.asset_ids:
                c.execute("DELETE FROM tv_hidden WHERE asset_id = ? AND rule_id IN (SELECT id FROM tv_rules WHERE owner = ?)",
                          (a, m["immich_id"]))
                c.execute("INSERT OR IGNORE INTO tv_forced VALUES (?)", (a,))      # also "show anyway" if automatic
        svc.invalidate()
        return {"ok": True}

    @r.get("/family/tv-hidden")
    def hidden(m: dict = Depends(member_dep)):
        rules = db.r.execute(
            "SELECT r.*, (SELECT COUNT(*) FROM tv_hidden h WHERE h.rule_id = r.id) AS n FROM tv_rules r WHERE owner = ? "
            "ORDER BY created_at DESC", (m["immich_id"],)).fetchall()
        auto = db.r.execute("SELECT auto, COUNT(*) AS n FROM tv_assets WHERE auto IS NOT NULL AND id NOT IN "
                            "(SELECT asset_id FROM tv_forced) GROUP BY auto").fetchall()
        return {"rules": [{"id": x["id"], "kind": x["kind"], "label": x["label"], "count": x["n"]} for x in rules],
                "automatic": {x["auto"]: x["n"] for x in auto}}

    @r.delete("/family/tv-rule/{rid}")
    def drop_rule(rid: int, m: dict = Depends(member_dep)):
        with db.tx() as c:
            c.execute("DELETE FROM tv_hidden WHERE rule_id IN (SELECT id FROM tv_rules WHERE id = ? AND owner = ?)", (rid, m["immich_id"]))
            n = c.execute("DELETE FROM tv_rules WHERE id = ? AND owner = ?", (rid, m["immich_id"])).rowcount
        if not n:
            raise HTTPException(404, "no such rule")
        svc.invalidate()
        return {"ok": True}

    @r.get("/family/tv-rules/refresh")
    def rules_to_refresh(m: dict = Depends(member_dep)):
        """Album/person rules of this member: the phone re-sends their current photos (new ones get hidden too)."""
        rows = db.r.execute("SELECT id, kind, value FROM tv_rules WHERE owner = ? AND kind IN ('album', 'person')",
                            (m["immich_id"],)).fetchall()
        return [{"id": x["id"], "kind": x["kind"], "value": x["value"]} for x in rows]

    # ---- for TVs ----

    @r.get("/family/tvapp/feed")
    def feed(t: dict = Depends(tv)):
        return svc.feed()

    @r.get("/family/tvapp/screensaver")
    def saver(t: dict = Depends(tv)):
        return {"items": svc.screensaver()}

    @r.get("/family/tvapp/cast")
    def take_cast(t: dict = Depends(tv)):
        with db.tx() as c:
            row = c.execute("SELECT * FROM tv_cast WHERE tv_id = ? AND delivered = 0 AND created_at > ? ORDER BY id DESC LIMIT 1",
                            (t["id"], now() - 300)).fetchone()
            if row is None:
                return {"cast": None}
            c.execute("UPDATE tv_cast SET delivered = 1 WHERE tv_id = ?", (t["id"],))
        return {"cast": {"asset_ids": json.loads(row["asset_ids"]), "mode": row["mode"], "from": row["sender"]}}

    def may_show(t: dict, asset_id: str) -> bool:
        if asset_id in svc.allowed_ids():
            return True
        # Sent with "Show on TV" in the last 6 hours: an explicit choice, shown even if hidden.
        for row in db.r.execute("SELECT asset_ids FROM tv_cast WHERE tv_id = ? AND created_at > ?", (t["id"], now() - 6 * 3600)).fetchall():
            if asset_id in json.loads(row["asset_ids"]):
                return True
        return False

    @r.get("/family/tvapp/person/{person_id}/face")
    def person_face(person_id: str, t: dict = Depends(tv)):
        """A face for the People row: only a person on the TV's feed, cut from a photo the TV may show."""
        if not re.fullmatch(r"[0-9a-fA-F-]{36}", person_id):
            raise HTTPException(404, "not found")
        data = svc.face(person_id, svc.allowed_ids())
        if data is None:
            raise HTTPException(404, "no face for this person")
        return Response(data, media_type="image/jpeg", headers={"Cache-Control": "private, max-age=86400"})

    @r.get("/family/tvapp/asset/{asset_id}/{size}")
    def picture(asset_id: str, size: str, t: dict = Depends(tv)):
        if size not in ("thumbnail", "preview") or not re.fullmatch(r"[0-9a-fA-F-]{36}", asset_id):
            raise HTTPException(404, "not found")
        if not may_show(t, asset_id):
            raise HTTPException(404, "not shown on the TV")
        resp = svc.immich("GET", f"/api/assets/{asset_id}/thumbnail?size={size}")
        if resp.status_code != 200:
            raise HTTPException(resp.status_code, "photo unavailable")
        return Response(resp.content, media_type=resp.headers.get("content-type", "image/jpeg"),
                        headers={"Cache-Control": "private, max-age=86400"})

    # ---- maps (drawn by this server; the TV never contacts a map service) ----

    def png(data: bytes) -> Response:
        return Response(data, media_type="image/png", headers={"Cache-Control": "private, max-age=86400"})

    @r.get("/family/tvapp/map/asset/{asset_id}")
    def asset_map(asset_id: str, w: int = 640, h: int = 360, t: dict = Depends(tv)):
        """Where this photo was taken (only for a photo the TV may show)."""
        if svc.maps is None or not svc.maps.enabled or not re.fullmatch(r"[0-9a-fA-F-]{36}", asset_id) or not may_show(t, asset_id):
            raise HTTPException(404, "no map")
        row = db.r.execute("SELECT lat, lon FROM tv_assets WHERE id = ?", (asset_id,)).fetchone()
        if row is None or row["lat"] is None:
            raise HTTPException(404, "no place for this photo")
        return png(svc.maps.render([], w, h, focus=(row["lat"], row["lon"])))

    @r.get("/family/tvapp/map/place")
    def place_map(city: str, w: int = 640, h: int = 360, t: dict = Depends(tv)):
        """A town with all its photos the TV may show (one dot each)."""
        if svc.maps is None or not svc.maps.enabled or len(city) > 120:
            raise HTTPException(404, "no map")
        ok = svc.allowed_ids()
        pts = [(r["lat"], r["lon"]) for r in db.r.execute(
            "SELECT id, lat, lon FROM tv_assets WHERE city = ? AND lat IS NOT NULL", (city,)).fetchall() if r["id"] in ok]
        if not pts:
            raise HTTPException(404, "no map for this place")
        return png(svc.maps.render(pts, w, h))

    @r.get("/family/tvapp/video/{asset_id}")
    def video(asset_id: str, request: Request, t: dict = Depends(tv)):
        if not re.fullmatch(r"[0-9a-fA-F-]{36}", asset_id) or not may_show(t, asset_id):
            raise HTTPException(404, "not shown on the TV")
        headers = {"x-api-key": svc.kv("key") or ""}
        if request.headers.get("range"):
            headers["Range"] = request.headers["range"]
        upstream = svc.http.send(svc.http.build_request("GET", cfg.immich_url + f"/api/assets/{asset_id}/video/playback",
                                                         headers=headers), stream=True)
        passthrough = {k: v for k, v in upstream.headers.items() if k.lower() in ("content-type", "content-length", "content-range", "accept-ranges")}
        return StreamingResponse(upstream.iter_bytes(), status_code=upstream.status_code, headers=passthrough,
                                 background=None)

    return r, svc


def link_tv_device(db: Database, name: str, linked_by: str) -> str:
    """Creates a TV device and returns its token (given to the TV once)."""
    token = secrets.token_urlsafe(32)
    with db.tx() as c:
        c.execute("INSERT INTO tv_devices (name, token_hash, linked_by, created_at) VALUES (?,?,?,?)",
                  (name, _h(token), linked_by, now()))
    return token
