"""The weekly family digest: "This week in our family" (owner, 2026-12-02).

Made on this server only, from what it already knows; nothing is sent anywhere else. It reads only the family
TV set (tvfeed.py's allowed_ids): never a "Not on the family TV" item (photo, album, person, period), an automatic
exception (screenshot, document, blurry shot, the lesser copies of a duplicate or a burst), an archived or locked
item, or the Private vault (the TV account never sees those). Only family members ask for it: a photo frame's,
a friend's or a TV's key is refused like on every family route.

What it says, for the 7 days of the period:

- the best photos (at most 12; 8 for kids), with a simple score that can be explained: a favourite (+3), hearts
  from photo frames (+2 each, up to 2), named people in it (+1, +2 for two or more; Immich's own faces, read by
  the TV index and kept in memory only). Blurry shots and duplicates are already out (the TV's automatic
  exceptions). Then spread out: a few per day and per person first, the rest by score; shown oldest first.
- the numbers: photos and videos, and how many of the family added them; who added how many (first names, as
  the Family tab already shows them). Not for kids: "just the highlights".
- "On this day": photos from past years taken on one of the period's days, one or two per year, newest year first.
- who joined the family, and (not for kids) the photo frames added.
- (not for kids) hearts from photo frames this week: on the family's photos, on yours, and from which frames.
- kids' milestones: not derivable without guessing (BipPic doesn't know birthdays or ages), so none.

Two periods:
- GET /family/digest: the week, from Sunday 18:00 to Sunday 18:00 in the phone's local time (?tz= minutes east of
  UTC, as the phone says; default UTC). The same answer all week; it's what the Sunday evening note shows.
- POST /family/digest/now: on demand, the 7 days up to now (a few times an hour at most).

Pictures: GET /family/digest/photo/{id}?size=thumbnail|preview, only for a photo the family TV may show *and* that
was in a digest given to this member (the TV's own key fetches it; no Immich address or key leaves the server).
Nothing is written to the database: built in memory, kept a few minutes.
"""
from __future__ import annotations

import math
import re
import threading
import time
from collections import defaultdict
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Depends, HTTPException, Query
from fastapi.responses import Response

from .db import Database

DAY_MS = 86_400_000
WEEK_MS = 7 * DAY_MS
HIGHLIGHTS, KID_HIGHLIGHTS = 12, 8
MEMORIES = 6
UUID = re.compile(r"^[0-9a-fA-F-]{36}$")
EMPTY_WITH_MEMORIES = "A quiet week: no new photos. Here are some memories from past years instead."
EMPTY = "A quiet week: no new photos yet. New ones will show up here."


def week_end(now_ms: int, tz_min: int) -> int:
    """The most recent Sunday 18:00 (local, [tz_min] minutes east of UTC) at or before [now_ms], in UTC ms."""
    local = datetime.fromtimestamp(now_ms / 1000, tz=timezone.utc) + timedelta(minutes=tz_min)
    sunday = (local - timedelta(days=(local.weekday() - 6) % 7)).replace(hour=18, minute=0, second=0, microsecond=0)
    if sunday > local:
        sunday -= timedelta(days=7)
    return int(((sunday - timedelta(minutes=tz_min)).replace(tzinfo=timezone.utc)).timestamp() * 1000)


def _local(ms: int, tz_min: int) -> datetime:
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc) + timedelta(minutes=tz_min)


def _first(name: str) -> str:
    return (name or "").strip().split(" ")[0]


def score(aid: str, favorites: set, hearts: dict, people: dict) -> tuple[float, list[str]]:
    """A photo's score and why, in plain reasons the app can say ("a favourite", "loved on a photo frame", "people")."""
    s, why = 0.0, []
    if aid in favorites:
        s += 3; why.append("favorite")
    if hearts.get(aid):
        s += 2 * min(hearts[aid], 2); why.append("loved")
    n = people.get(aid, 0)
    if n:
        s += 2 if n >= 2 else 1; why.append("people")
    return s, why


def spread(cands: list[dict], n: int, tz_min: int) -> list[dict]:
    """The best [n], spread out: first at most a few per day and per person, then the rest by score.
    [cands] are sorted best first (score, then newest)."""
    days = {_local(c["taken"], tz_min).date() for c in cands}
    owners = {c["owner"] for c in cands}
    per_day = max(2, math.ceil(n / max(1, len(days))))
    per_owner = max(3, math.ceil(n / max(1, len(owners))) + 1)
    out, used = [], set()
    by_day: dict = defaultdict(int)
    by_owner: dict = defaultdict(int)
    for c in cands:
        if len(out) >= n:
            break
        d = _local(c["taken"], tz_min).date()
        if by_day[d] < per_day and by_owner[c["owner"]] < per_owner:
            out.append(c); used.add(c["id"]); by_day[d] += 1; by_owner[c["owner"]] += 1
    for c in cands:
        if len(out) >= n:
            break
        if c["id"] not in used:
            out.append(c); used.add(c["id"])
    return out


class DigestService:
    def __init__(self, db: Database, tv):
        self.db, self.tv = db, tv
        self.lock = threading.Lock()
        self._cache: dict[tuple, tuple[float, dict]] = {}
        self._served: dict[str, set[str]] = defaultdict(set)     # per member: ids given in their digests
        self._now_hits: dict[str, list[float]] = defaultdict(list)

    # ---------------- building (family-wide, before it is cut for one person) ----------------

    def build(self, start: int, end: int, tz_min: int) -> dict:
        key = (start, end, tz_min)
        hit = self._cache.get(key)
        if hit and time.time() - hit[0] < 300:
            return hit[1]
        body = self._build(start, end, tz_min)
        with self.lock:
            if len(self._cache) > 32:
                self._cache.clear()
            self._cache[key] = (time.time(), body)
        return body

    def _build(self, start: int, end: int, tz_min: int) -> dict:
        ok = self.tv.allowed_ids()
        rows = [dict(r) for r in self.db.r.execute(
            "SELECT id, owner, taken, video, city, ratio FROM tv_assets WHERE taken >= ? AND taken < ? ORDER BY taken DESC",
            (start, end)).fetchall() if r["id"] in ok]
        members = {m["immich_id"]: dict(m) for m in self.db.r.execute(
            "SELECT immich_id, name, role, created_at FROM members WHERE status = 'active'").fetchall()}
        favorites = set(getattr(self.tv, "_favorites", set()) or set())
        people: dict[str, int] = defaultdict(int)
        for p in getattr(self.tv, "_people", []) or []:
            for aid in p.get("assets", ()):
                people[aid] += 1
        hearts: dict[str, int] = defaultdict(int)
        for h in self.db.r.execute("SELECT asset_id FROM frame_hearts").fetchall():
            hearts[h["asset_id"]] += 1

        # Highlights: photos only, scored, best first (then newest), spread over days and people.
        cands = []
        for r in rows:
            if r["video"]:
                continue
            s, why = score(r["id"], favorites, hearts, people)
            cands.append({**r, "score": s, "why": why})
        cands.sort(key=lambda c: (-c["score"], -c["taken"]))
        picks = {n: spread(cands, n, tz_min) for n in (HIGHLIGHTS, KID_HIGHLIGHTS)}

        # Who added what (active members only; anyone else's photos still count in the totals).
        counts: dict[str, int] = defaultdict(int)
        for r in rows:
            counts[r["owner"]] += 1
        by = sorted(({"owner": o, "name": _first(members[o]["name"]), "count": n} for o, n in counts.items() if o in members),
                    key=lambda x: (-x["count"], x["name"]))

        # "On this day": past years, on one of this period's days; one or two per year, best first.
        days = {(d.month, d.day) for d in (_local(end - 1 - i * DAY_MS, tz_min).date() for i in range(7))}
        old = []
        for r in self.db.r.execute("SELECT id, owner, taken, city, ratio FROM tv_assets WHERE video = 0 AND taken < ?",
                                   (start - 300 * DAY_MS,)).fetchall():
            if r["id"] not in ok:
                continue
            d = _local(r["taken"], tz_min)
            if (d.month, d.day) in days:
                s, _ = score(r["id"], favorites, hearts, people)
                old.append({**dict(r), "score": s, "year": d.year})
        memories = []
        by_year: dict[int, list] = defaultdict(list)
        for r in sorted(old, key=lambda x: (-x["score"], -x["taken"])):
            by_year[r["year"]].append(r)
        for rnd in range(2):
            for y in sorted(by_year, reverse=True):
                if len(memories) < MEMORIES and len(by_year[y]) > rnd:
                    memories.append(by_year[y][rnd])
        end_year = _local(end, tz_min).year
        memories = [{**m, "years_ago": max(1, end_year - m["year"])} for m in memories]

        # Joined this week (seconds in the database).
        s0, s1 = start // 1000, end // 1000
        joined = [_first(m["name"]) for m in sorted(members.values(), key=lambda m: m["created_at"]) if s0 <= m["created_at"] < s1]
        frames = [x["name"] for x in self.db.r.execute(
            "SELECT name FROM frames WHERE created_at >= ? AND created_at < ? ORDER BY created_at", (s0, s1)).fetchall()]
        loved = [dict(x) for x in self.db.r.execute(
            "SELECT asset_id, owner, frame_name FROM frame_hearts WHERE at >= ? AND at < ?", (s0, s1)).fetchall()
            if x["asset_id"] in ok]
        return {"start": start, "end": end, "rows": rows, "picks": picks, "by": by, "memories": memories,
                "joined": joined, "frames": frames, "loved": loved, "names": {o: _first(m["name"]) for o, m in members.items()}}

    # ---------------- cut for one person ----------------

    def for_member(self, body: dict, m: dict, kind: str) -> dict:
        kid = m["role"] == "kid"
        ok = self.tv.allowed_ids()                     # hidden since it was built: gone now
        names = body["names"]
        several = len({r["owner"] for r in body["rows"]}) > 1

        def item(r: dict, extra: dict) -> dict:
            return {"id": r["id"], "taken": r["taken"], "city": r["city"], "ratio": r["ratio"],
                    "by": names.get(r["owner"]) if several else None, **extra}

        picks = [c for c in body["picks"][KID_HIGHLIGHTS if kid else HIGHLIGHTS] if c["id"] in ok]
        highlights = [item(c, {"why": c["why"]}) for c in sorted(picks, key=lambda c: c["taken"])]
        cover = picks[0]["id"] if picks else None
        memories = [item(x, {"years_ago": x["years_ago"]}) for x in body["memories"] if x["id"] in ok]
        rows = [r for r in body["rows"] if r["id"] in ok]
        empty = not rows
        out: dict = {"kind": kind, "audience": "kid" if kid else "family", "from": body["start"], "to": body["end"],
                     "empty": empty, "cover": cover, "highlights": highlights, "memories": memories,
                     "joined": {"members": body["joined"]},
                     "message": (EMPTY_WITH_MEMORIES if memories else EMPTY) if empty else None}
        if kid:
            # Kids: just the highlights (and who joined): no numbers, no counts per person, no frames or hearts.
            out.update({"photos": None, "videos": None, "people": None, "by": None, "hearts": None})
        else:
            alive = {r["owner"] for r in rows}
            by = [{"name": b["name"], "count": sum(1 for r in rows if r["owner"] == b["owner"])} for b in body["by"]
                  if b["owner"] in alive]
            loved = [h for h in body["loved"] if h["asset_id"] in ok]
            out.update({"photos": sum(1 for r in rows if not r["video"]), "videos": sum(1 for r in rows if r["video"]),
                        "people": len(by), "by": by,
                        "hearts": {"total": len(loved), "mine": sum(1 for h in loved if h["owner"] == m["immich_id"]),
                                   "frames": sorted({h["frame_name"] for h in loved})}})
            out["joined"]["frames"] = body["frames"]
        served = self._served[m["immich_id"]]
        if len(served) > 2000:
            served.clear()
        served.update(x["id"] for x in highlights + memories)
        return out

    def week_ids(self, ok: set) -> list[str]:
        """For the family TV's "This week" row: the 7 days up to now, the family's highlights, oldest first."""
        t = int(time.time() * 1000) // 60_000 * 60_000        # to the minute: built once, not at every call
        body = self.build(t - WEEK_MS, t, 0)
        return [c["id"] for c in sorted(body["picks"][HIGHLIGHTS], key=lambda c: c["taken"]) if c["id"] in ok]

    def may_see(self, m: dict, asset_id: str) -> bool:
        return asset_id in self._served.get(m["immich_id"], ()) and asset_id in self.tv.allowed_ids()

    def limit_now(self, m: dict, n: int = 12) -> None:
        with self.lock:
            hits = [t for t in self._now_hits[m["immich_id"]] if time.monotonic() - t < 3600]
            if len(hits) >= n:
                raise HTTPException(429, "That's a lot of refreshing: try again a bit later")
            self._now_hits[m["immich_id"]] = hits + [time.monotonic()]


def digest_router(db: Database, member_dep, tv) -> APIRouter:
    """[member_dep]: family members only (frames, friends and TVs are refused there). [tv]: tvfeed.TvService."""
    svc = DigestService(db, tv)
    tv.week_pick = svc.week_ids                       # the family TV's "This week" row
    r = APIRouter()

    def tz_of(tz: int) -> int:
        return max(-14 * 60, min(14 * 60, tz))

    @r.get("/family/digest")
    def weekly(tz: int = Query(0, ge=-840, le=840), m: dict = Depends(member_dep)):
        end = week_end(int(time.time() * 1000), tz_of(tz))
        return svc.for_member(svc.build(end - WEEK_MS, end, tz_of(tz)), m, "week")

    @r.post("/family/digest/now")
    def on_demand(tz: int = Query(0, ge=-840, le=840), m: dict = Depends(member_dep)):
        svc.limit_now(m)
        t = int(time.time() * 1000) // 60_000 * 60_000
        return svc.for_member(svc.build(t - WEEK_MS, t, tz_of(tz)), m, "now")

    @r.get("/family/digest/photo/{asset_id}")
    def photo(asset_id: str, size: str = "thumbnail", m: dict = Depends(member_dep)):
        if size not in ("thumbnail", "preview") or not UUID.match(asset_id) or not svc.may_see(m, asset_id):
            raise HTTPException(404, "not in your digest")
        resp = tv.immich("GET", f"/api/assets/{asset_id}/thumbnail?size={size}")
        if resp.status_code != 200:
            raise HTTPException(404, "photo unavailable")
        return Response(resp.content, media_type=resp.headers.get("content-type", "image/jpeg"),
                        headers={"Cache-Control": "private, max-age=86400"})

    r.digest_service = svc
    return r
