"""Sharing outside the family by link: the "Others" circle (circles step 1, owner 2026-12-01).

An adult picks photos in BipPic > "Who can see this?" > Others, an expiry (1, 7 or 30 days), and maybe a
PIN or a view limit. This server then:

- checks every photo with the adult's OWN Immich key (only their own photos, photos only; the app's
  choices go through circles.resolve(), which refuses anything looser than the Others circle allows);
- makes a cleaned copy of each one (circles.clean_image: 1280 px, re-encoded, every tag removed) from
  Immich's preview, never the original file, and keeps those copies ENCRYPTED on disk (libsodium
  secretbox) with a key worked out from the link's token. The token itself is never stored (only its
  SHA-256), so the copies at rest can only be read with the link (AGENTS.md rule 1: the library is
  encrypted at rest);
- answers the public page /s/<token>: a landing page first (link previews from chat apps see no photo and
  don't count as a view), then the copies, after the PIN if there is one. Only the copies are ever served:
  no original, no Immich endpoint, nothing else;
- ends the link at its expiry, at its last allowed view, after too many wrong PINs, or when stopped
  (one, or "Stop all"): from then on it answers 404 and the copies are deleted;
- keeps, for the person who shared, a log with no visitor details (no IP address, no browser): when it
  was opened, wrong PINs, when it ended.

Links only work from the internet: a server with its own domain. With "Home Wi-Fi only" (an IP address)
or Tailscale only (*.ts.net), outside links are refused and the app says why.

Later, an end-to-end encrypted relay can serve the same kind of link (see PLAN.md, "Circles"): the link
format /s/<token> stays, with the key in the #fragment instead of on this server.
"""
from __future__ import annotations

import base64
import hashlib
import html
import ipaddress
import json
import re
import secrets
import shutil
import threading
import time
import urllib.parse
from pathlib import Path
from typing import Optional

import httpx
import nacl.encoding
import nacl.exceptions
import nacl.hash
import nacl.pwhash
import nacl.secret
from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.responses import HTMLResponse, Response
from pydantic import BaseModel, Field

from . import circles
from .db import Database, now

MAX_PHOTOS = 200
MAX_DOWNLOAD = 60 * 1024 * 1024        # one picture fetched from Immich
PREVIEW_PX = 1440                       # Immich's preview size (its default): enough for <= 1440 px copies
SESSION_SECONDS = 30 * 60               # one opening of the link, then "See the photos" again
PIN_TRIES = 5                           # wrong PINs in a row, then a 15-minute pause
PIN_PAUSE = 15 * 60
PIN_TRIES_TOTAL = 20                    # wrong PINs in all: the link ends
KEEP_ENDED_DAYS = 30                    # ended links stay in the owner's list (no photos) this long
TOKEN = re.compile(r"^[A-Za-z0-9_-]{43}$")
ASSET_ID = re.compile(r"^[0-9a-fA-F-]{36}$")
LIVE = ("preparing", "active", "last_view")
NOT_REACHABLE_IP = "Outside links need your server on the internet with its own domain. Yours is Home Wi-Fi only."
NOT_REACHABLE_TS = "Outside links need your server on the internet with its own domain. Yours is only reachable through Tailscale."
NOT_REACHABLE_LOCAL = "Outside links need your server on the internet with its own domain. Yours is only on your home network."

SCHEMA = """
CREATE TABLE IF NOT EXISTS shares (        -- links for people outside the family (circles: Others)
    id              INTEGER PRIMARY KEY,
    token_hash      TEXT NOT NULL UNIQUE,   -- SHA-256 of the link's 32-byte random token (the token is never kept)
    owner_id        TEXT NOT NULL,          -- the Immich id of the person who shared
    circle          TEXT NOT NULL,
    policy          TEXT NOT NULL,          -- JSON of circles.Policy, as resolved when shared
    title           TEXT NOT NULL,
    count           INTEGER NOT NULL DEFAULT 0,
    left_out        INTEGER NOT NULL DEFAULT 0,   -- photos that couldn't be made into a copy
    state           TEXT NOT NULL,          -- preparing | active | last_view | expired | used_up | stopped | locked | failed
    pin_hash        TEXT,                   -- Argon2id (libsodium) of the PIN
    pin_fails       INTEGER NOT NULL DEFAULT 0,
    pin_fails_total INTEGER NOT NULL DEFAULT 0,
    pin_paused_until INTEGER NOT NULL DEFAULT 0,
    view_limit      INTEGER,
    views           INTEGER NOT NULL DEFAULT 0,
    last_view_at    INTEGER,
    expires_at      INTEGER NOT NULL,
    created_at      INTEGER NOT NULL,
    ended_at        INTEGER
);
CREATE TABLE IF NOT EXISTS share_items (
    share_id    INTEGER NOT NULL,
    n           INTEGER NOT NULL,           -- position on the page
    asset_id    TEXT NOT NULL,              -- for the owner's list only (never shown on the page)
    width       INTEGER NOT NULL,
    height      INTEGER NOT NULL,
    PRIMARY KEY (share_id, n)
);
CREATE TABLE IF NOT EXISTS share_events (  -- the owner's log: no IP address, no browser, nothing about the visitor
    id          INTEGER PRIMARY KEY,
    share_id    INTEGER NOT NULL,
    at          INTEGER NOT NULL,
    kind        TEXT NOT NULL               -- opened | wrong_pin | paused | locked | used_up | expired | stopped | ready | failed
);
CREATE TABLE IF NOT EXISTS share_sessions (
    hash        TEXT PRIMARY KEY,           -- SHA-256 of the cookie (one opening of the link)
    share_id    INTEGER NOT NULL,
    expires_at  INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS share_events_by ON share_events(share_id, at);
"""

# ---------- the page (no script at all; one inline style, allowed by its hash) ----------

STYLE = ("body{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}"
         "main{max-width:880px;margin:0 auto;padding:28px 14px 60px}h1{font-size:26px;margin:0 0 4px}"
         "p{color:#9AA7B5;margin:0 0 18px}figure{margin:0 0 14px}"
         "img{display:block;width:100%;height:auto;border-radius:12px;background:#121A23;"
         "-webkit-touch-callout:none;-webkit-user-select:none;user-select:none;pointer-events:none}"
         "form{max-width:420px}input{font:inherit;width:100%;box-sizing:border-box;padding:14px;border-radius:12px;"
         "border:1px solid #2A3644;background:#121A23;color:#E8EDF3;margin:0 0 14px;letter-spacing:4px}"
         "button{font:inherit;font-weight:600;width:100%;padding:15px;border:0;border-radius:14px;background:#8AB4FF;color:#0B0F14}"
         ".w{color:#F2B35B}")
STYLE_HASH = base64.b64encode(hashlib.sha256(STYLE.encode()).digest()).decode()
CSP = (f"default-src 'none'; img-src 'self'; style-src 'sha256-{STYLE_HASH}'; form-action 'self'; "
       "base-uri 'none'; frame-ancestors 'none'")
HEADERS = {
    "Content-Security-Policy": CSP,
    "Referrer-Policy": "no-referrer",
    "X-Robots-Tag": "noindex, nofollow, noarchive, noimageindex",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Cross-Origin-Resource-Policy": "same-origin",
    "Cross-Origin-Opener-Policy": "same-origin",
    "Permissions-Policy": "camera=(), microphone=(), geolocation=(), interest-cohort=()",
    "Cache-Control": "no-store, private",
    "Pragma": "no-cache",
}


def _page(title: str, body: str, status: int = 200, headers: Optional[dict] = None) -> HTMLResponse:
    doc = (f'<!doctype html><html lang="en"><head><meta charset="utf-8">'
           f'<meta name="viewport" content="width=device-width, initial-scale=1">'
           f'<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex, nofollow">'
           f"<title>{html.escape(title)}</title><style>{STYLE}</style></head><body><main>{body}</main></body></html>")
    return HTMLResponse(doc, status_code=status, headers={**HEADERS, **(headers or {})})


def gone() -> HTMLResponse:
    """The same answer for an unknown, expired, used-up, locked or stopped link (a guess learns nothing)."""
    return _page("Link not available", "<h1>This link doesn't work any more</h1>"
                 "<p>It expired or was stopped. Ask the person who sent it for a new one.</p>", status=404)


# ---------- helpers ----------

def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def copy_key(token: str) -> bytes:
    """The key of a link's copies, from its token (keyed BLAKE2b, libsodium's generichash). Never stored."""
    return nacl.hash.blake2b(token.encode(), digest_size=32, key=b"bippic share copies v1",
                             encoder=nacl.encoding.RawEncoder)


def internet_reachable(public_url: str) -> tuple[bool, Optional[str]]:
    """(True, None) for a server reachable from the internet by its own domain; else (False, why, in one line).
    Reuses BIPPIC_PUBLIC_URL: an IP address is "Home Wi-Fi only", *.ts.net is Tailscale only."""
    host = (urllib.parse.urlsplit(public_url if "://" in public_url else "https://" + public_url).hostname or "").lower()
    try:
        ip = ipaddress.ip_address(host)
        return False, NOT_REACHABLE_TS if ip in ipaddress.ip_network("100.64.0.0/10") else NOT_REACHABLE_IP
    except ValueError:
        pass
    if host.endswith(".ts.net"):
        return False, NOT_REACHABLE_TS
    if not host or "." not in host or host == "localhost" or host.endswith(
            (".local", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".localdomain", ".invalid", ".test")):
        return False, NOT_REACHABLE_LOCAL
    return True, None


class ShareIn(BaseModel):
    circle: str = Field(default="others", max_length=20)
    asset_ids: list[str] = Field(min_length=1, max_length=MAX_PHOTOS)
    title: str = Field(default="", max_length=60)
    expiry_days: int = Field(default=7)
    pin: Optional[str] = Field(default=None, max_length=8)
    view_limit: Optional[int] = None
    # Anything stricter than the circle (e.g. smaller copies): {"max_px": 800}. Looser is refused.
    overrides: dict = Field(default_factory=dict)


def share_router(db: Database, cfg, member_dep, folder: Path, background: bool = True) -> APIRouter:
    """The /circles API (signed-in family members) and the public /s/<token> pages."""
    r = APIRouter()
    with db.lock:
        db.conn.executescript(SCHEMA)
    folder.mkdir(parents=True, exist_ok=True)

    def share_dir(sid: int) -> Path:
        return folder / str(sid)

    def event(c, sid: int, kind: str) -> None:
        c.execute("INSERT INTO share_events (share_id, at, kind) VALUES (?,?,?)", (sid, now(), kind))

    def end(c, sid: int, why: str) -> None:
        """A link ends: 404 from now on, its copies deleted, its sessions gone. Its row stays for the owner's list."""
        c.execute("UPDATE shares SET state = ?, ended_at = ? WHERE id = ?", (why, now(), sid))
        c.execute("DELETE FROM share_sessions WHERE share_id = ?", (sid,))
        event(c, sid, why)
        shutil.rmtree(share_dir(sid), ignore_errors=True)

    def sweep() -> None:
        """Ends what expired (or used its last view), forgets old ended links and stale sessions."""
        with db.tx() as c:
            for row in c.execute(f"SELECT id, state FROM shares WHERE state IN {LIVE} AND expires_at <= ?", (now(),)).fetchall():
                end(c, row["id"], "used_up" if row["state"] == "last_view" else "expired")
            old = [x["id"] for x in c.execute("SELECT id FROM shares WHERE ended_at IS NOT NULL AND ended_at < ?",
                                              (now() - KEEP_ENDED_DAYS * 86400,)).fetchall()]
            for sid in old:
                for t in ("share_items", "share_events", "share_sessions"):
                    c.execute(f"DELETE FROM {t} WHERE share_id = ?", (sid,))
                c.execute("DELETE FROM shares WHERE id = ?", (sid,))
            c.execute("DELETE FROM share_sessions WHERE expires_at < ?", (now(),))

    # A restart forgets the tokens of links still being prepared: they can't be finished.
    with db.tx() as c:
        for row in c.execute("SELECT id FROM shares WHERE state = 'preparing'").fetchall():
            end(c, row["id"], "failed")
    # Copies left on disk by a link that ended (a crash between the two): deleted.
    live = {str(x["id"]) for x in db.r.execute(f"SELECT id FROM shares WHERE state IN {LIVE}").fetchall()}
    for d in folder.iterdir():
        if d.is_dir() and d.name not in live:
            shutil.rmtree(d, ignore_errors=True)

    def reachable() -> tuple[bool, Optional[str]]:
        return internet_reachable(cfg.public_url)

    # ----- the app: what can be shared, and with whom -----

    @r.get("/circles")
    def about(m: dict = Depends(member_dep)):
        ok, why = reachable()
        kid = m["role"] == "kid"
        return {"enabled": True, "circles": circles.describe(),
                "others": {"available": ok and not kid, "reason": circles.ASK_A_PARENT if kid else why},
                # Friends (friends.py): adults and the admin; the app lists the friends to choose from.
                "friends": {"available": not kid, "reason": circles.ASK_A_PARENT if kid else None}}

    # ----- making a link -----

    def immich_get(key: str, path: str) -> httpx.Response:
        return cfg.client.get(cfg.immich_url + path, headers={"x-api-key": key})

    def prepare(sid: int, token: str, key: str, ids: list[str], policy: circles.Policy) -> None:
        """Makes the cleaned, encrypted copies (in the background: a weak server may take a while)."""
        box = nacl.secret.SecretBox(copy_key(token))
        d = share_dir(sid)
        d.mkdir(parents=True, exist_ok=True)
        items, left_out = [], 0
        source = "thumbnail?size=preview" if policy.max_px and policy.max_px <= PREVIEW_PX else "original"
        for aid in ids:
            try:
                resp = immich_get(key, f"/api/assets/{aid}/{source}")
                if resp.status_code != 200 and source == "original":
                    resp = immich_get(key, f"/api/assets/{aid}/thumbnail?size=preview")
                if resp.status_code != 200 or len(resp.content) > MAX_DOWNLOAD:
                    raise circles.CleanError("not available")
                jpeg, w, h = circles.clean_image(resp.content, policy)
            except (circles.CleanError, httpx.HTTPError):
                left_out += 1
                continue
            n = len(items)
            (d / f"{n}.jpg.enc").write_bytes(box.encrypt(jpeg))
            items.append((sid, n, aid, w, h))
        with db.tx() as c:
            row = c.execute("SELECT state FROM shares WHERE id = ?", (sid,)).fetchone()
            if row is None or row["state"] != "preparing":       # stopped while being prepared
                shutil.rmtree(d, ignore_errors=True)
                return
            c.executemany("INSERT INTO share_items (share_id, n, asset_id, width, height) VALUES (?,?,?,?,?)", items)
            c.execute("UPDATE shares SET count = ?, left_out = ? WHERE id = ?", (len(items), left_out, sid))
            if items:
                c.execute("UPDATE shares SET state = 'active' WHERE id = ?", (sid,))
                event(c, sid, "ready")
            else:
                end(c, sid, "failed")

    @r.post("/circles/shares")
    def create(body: ShareIn, m: dict = Depends(member_dep), x_api_key: Optional[str] = Header(None)):
        kid = m["role"] == "kid"
        c_ = circles.CIRCLES.get(body.circle)
        if c_ is None:
            raise HTTPException(422, "No such circle")
        if kid and not c_.kids_can_share:
            raise HTTPException(403, circles.ASK_A_PARENT)
        if body.circle == circles.FAMILY:
            raise HTTPException(422, "Family: use Send (shared albums inside the family).")
        if body.circle == circles.FRIENDS:
            raise HTTPException(422, "Friends: use POST /friends/shares.")
        ok, why = reachable()
        if not ok:
            raise HTTPException(409, why)
        pin = (body.pin or "").strip()
        if pin and not re.fullmatch(r"\d{4,8}", pin):
            raise HTTPException(422, "The PIN is 4 to 8 digits.")
        try:
            policy = circles.resolve(body.circle, {**body.overrides, "expiry_days": body.expiry_days, "pin": bool(pin),
                                                   "view_limit": body.view_limit}, kid=kid)
        except circles.PolicyError as e:
            raise HTTPException(403 if e.kid else 422, str(e))
        ids = list(dict.fromkeys(body.asset_ids))
        if any(not ASSET_ID.match(a) for a in ids):
            raise HTTPException(422, "Not a photo id")
        # With the person's own key: Immich itself says what they may see; only their own photos go out.
        photos, videos, not_mine = [], 0, 0
        for aid in ids:
            resp = immich_get(x_api_key, f"/api/assets/{aid}")
            if resp.status_code != 200:
                not_mine += 1
                continue
            a = resp.json()
            if a.get("ownerId") != m["immich_id"]:
                not_mine += 1
            elif a.get("type") != "IMAGE":
                videos += 1
            else:
                photos.append(aid)
        if not_mine:
            raise HTTPException(403, "Only your own photos can go in an outside link. "
                                     f"{not_mine} of these {'is' if not_mine == 1 else 'are'} someone else's.")
        if not photos:
            raise HTTPException(422, "Outside links have photos only for now: no videos.")
        token = secrets.token_urlsafe(32)
        expires = now() + policy.expiry_days * 86400
        pin_hash = nacl.pwhash.argon2id.str(pin.encode()).decode() if pin else None
        title = re.sub(r"[\x00-\x1f]", "", body.title).strip()[:60]
        with db.tx() as c:
            sid = c.execute("INSERT INTO shares (token_hash, owner_id, circle, policy, title, count, state, pin_hash, "
                            "view_limit, expires_at, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                            (_h(token), m["immich_id"], body.circle, json.dumps(policy.as_dict()), title, len(photos),
                             "preparing", pin_hash, policy.view_limit, expires, now())).lastrowid
        if background:
            threading.Thread(target=prepare, args=(sid, token, x_api_key, photos, policy), daemon=True).start()
        else:
            prepare(sid, token, x_api_key, photos, policy)
        return {"id": sid, "link": f"{cfg.public_url}/s/{token}", "expires_at": expires, "count": len(photos),
                "videos_left_out": videos, "policy": policy.as_dict(),
                "state": db.r.execute("SELECT state FROM shares WHERE id = ?", (sid,)).fetchone()["state"]}

    # ----- the owner's list, log, stop -----

    def visible(m: dict) -> tuple[str, tuple]:
        """Each adult sees their own links; the family admin sees everyone's."""
        return ("", ()) if m["role"] == "admin" else (" AND s.owner_id = ?", (m["immich_id"],))

    def out(row) -> dict:
        return {"id": row["id"], "title": row["title"], "circle": row["circle"], "count": row["count"],
                "left_out": row["left_out"], "state": row["state"], "live": row["state"] in LIVE,
                "created_at": row["created_at"], "expires_at": row["expires_at"], "ended_at": row["ended_at"],
                "views": row["views"], "view_limit": row["view_limit"], "last_opened_at": row["last_view_at"],
                "pin": row["pin_hash"] is not None, "wrong_pins": row["pin_fails_total"],
                "by": row["by_name"] or "", "policy": json.loads(row["policy"]),
                "cover": row["cover"]}

    LIST = ("SELECT s.*, m.name AS by_name, (SELECT asset_id FROM share_items i WHERE i.share_id = s.id AND i.n = 0) AS cover "
            "FROM shares s LEFT JOIN members m ON m.immich_id = s.owner_id WHERE 1=1")

    @r.get("/circles/shares")
    def mine(m: dict = Depends(member_dep)):
        sweep()
        where, args = visible(m)
        rows = db.r.execute(LIST + where + " ORDER BY s.created_at DESC", args).fetchall()
        return [out(x) for x in rows]

    def own(c, sid: int, m: dict):
        where, args = visible(m)
        row = c.execute("SELECT s.* FROM shares s WHERE s.id = ?" + where, (sid, *args)).fetchone()
        if row is None:
            raise HTTPException(404, "No such link")
        return row

    @r.get("/circles/shares/{sid}/log")
    def log(sid: int, m: dict = Depends(member_dep)):
        with db.tx() as c:
            own(c, sid, m)
            rows = c.execute("SELECT at, kind FROM share_events WHERE share_id = ? ORDER BY at DESC, id DESC LIMIT 200",
                             (sid,)).fetchall()
        return [{"at": x["at"], "kind": x["kind"]} for x in rows]

    @r.delete("/circles/shares/{sid}")
    def stop(sid: int, m: dict = Depends(member_dep)):
        with db.tx() as c:
            row = own(c, sid, m)
            if row["state"] in LIVE:
                end(c, sid, "stopped")
        return {"ok": True}

    @r.post("/circles/shares/stop-all")
    def stop_all(m: dict = Depends(member_dep)):
        """"Stop all outside shares": the person's own links (the admin: every link of the family)."""
        where, args = visible(m)
        with db.tx() as c:
            rows = c.execute(f"SELECT s.id FROM shares s WHERE s.state IN {LIVE}" + where, args).fetchall()
            for x in rows:
                end(c, x["id"], "stopped")
        return {"ok": True, "stopped": len(rows)}

    # ----- the public page -----

    def live_share(token: str):
        """The link's row while it may show photos, else None (unknown, ended, still being prepared: same 404)."""
        if not TOKEN.match(token or ""):
            return None
        sweep()
        row = db.r.execute(f"SELECT * FROM shares WHERE token_hash = ? AND state IN {LIVE}", (_h(token),)).fetchone()
        return row

    def session_of(request: Request, row) -> bool:
        cookie = request.cookies.get("bps")
        if not cookie or len(cookie) > 100:
            return False
        s = db.r.execute("SELECT 1 FROM share_sessions WHERE hash = ? AND share_id = ? AND expires_at > ?",
                         (_h(cookie), row["id"], now())).fetchone()
        return s is not None

    def landing(token: str, row, message: str = "", status: int = 200) -> HTMLResponse:
        title = html.escape(row["title"] or "Photos")
        n = row["count"]
        pin = ('<input name="pin" type="password" inputmode="numeric" autocomplete="off" maxlength="8" '
               'placeholder="PIN" required aria-label="PIN">') if row["pin_hash"] else ""
        warn = f'<p class="w">{html.escape(message)}</p>' if message else ""
        if row["state"] == "preparing":
            return _page(title, f"<h1>{title}</h1><p>The photos are being prepared. Try again in a minute.</p>")
        views = ""
        if row["view_limit"]:
            left = row["view_limit"] - row["views"]
            views = f" It can be opened {left} more time{'s' if left != 1 else ''}."
        return _page(title, f"""<h1>{title}</h1><p>{n} photo{'s' if n != 1 else ''} shared with you. View only; this link
stops working on {time.strftime('%d %b %Y', time.gmtime(row['expires_at']))}.{views}</p>{warn}
<form method="post" action="/s/{html.escape(token)}">{pin}<button type="submit">See the photos</button></form>""",
                     status=status)

    @r.get("/s/{token}", response_class=HTMLResponse)
    def page(token: str, request: Request):
        row = live_share(token)
        if row is None:
            return gone()
        if not session_of(request, row):
            return landing(token, row)
        items = db.r.execute("SELECT n, width, height FROM share_items WHERE share_id = ? ORDER BY n", (row["id"],)).fetchall()
        title = html.escape(row["title"] or "Photos")
        figs = "\n".join(f'<figure><img src="/s/{token}/p/{x["n"]}.jpg" width="{x["width"]}" height="{x["height"]}" '
                         f'alt="Photo {x["n"] + 1}" loading="lazy" decoding="async"></figure>' for x in items)
        until = time.strftime('%d %b %Y', time.gmtime(row["expires_at"]))
        return _page(title, f"<h1>{title}</h1><p>View only. This link stops working on {until}.</p>{figs}")

    @r.post("/s/{token}", response_class=HTMLResponse)
    async def open_(token: str, request: Request):
        """"See the photos" (and the PIN): counts one view and opens the photos for half an hour."""
        row = live_share(token)
        if row is None or row["state"] != "active":
            if row is not None and row["state"] == "preparing":
                return landing(token, row)
            return gone()
        raw = (await request.body())[:200]
        pin = (urllib.parse.parse_qs(raw.decode("utf-8", "replace")).get("pin") or [""])[0].strip()
        good = True
        if row["pin_hash"]:
            if row["pin_paused_until"] > now():
                return landing(token, row, "Too many wrong PINs. Try again in 15 minutes.", status=429)
            # Argon2id takes a moment on purpose: checked before taking the database lock.
            try:
                good = bool(pin) and len(pin) <= 8 and nacl.pwhash.verify(row["pin_hash"].encode(), pin.encode())
            except nacl.exceptions.InvalidkeyError:
                good = False
        with db.tx() as c:
            row = c.execute("SELECT * FROM shares WHERE id = ?", (row["id"],)).fetchone()
            if row["state"] != "active":
                return gone()
            if row["pin_hash"]:
                if row["pin_paused_until"] > now():
                    return landing(token, row, "Too many wrong PINs. Try again in 15 minutes.", status=429)
                if not good:
                    fails, total = row["pin_fails"] + 1, row["pin_fails_total"] + 1
                    event(c, row["id"], "wrong_pin")
                    if total >= PIN_TRIES_TOTAL:
                        end(c, row["id"], "locked")
                        return gone()
                    paused = now() + PIN_PAUSE if fails >= PIN_TRIES else 0
                    c.execute("UPDATE shares SET pin_fails = ?, pin_fails_total = ?, pin_paused_until = ? WHERE id = ?",
                              (0 if paused else fails, total, paused, row["id"]))
                    if paused:
                        event(c, row["id"], "paused")
                        return landing(token, row, "Too many wrong PINs. Try again in 15 minutes.", status=429)
                    return landing(token, row, "Wrong PIN.", status=403)
                c.execute("UPDATE shares SET pin_fails = 0 WHERE id = ?", (row["id"],))
            views = row["views"] + 1
            c.execute("UPDATE shares SET views = ?, last_view_at = ? WHERE id = ?", (views, now(), row["id"]))
            event(c, row["id"], "opened")
            ttl = min(SESSION_SECONDS, row["expires_at"] - now())
            if row["view_limit"] and views >= row["view_limit"]:
                # The last allowed view: no new opening, and the copies go once this one is over.
                c.execute("UPDATE shares SET state = 'last_view', expires_at = ? WHERE id = ?", (now() + ttl, row["id"]))
            cookie = secrets.token_urlsafe(32)
            c.execute("INSERT INTO share_sessions (hash, share_id, expires_at) VALUES (?,?,?)",
                      (_h(cookie), row["id"], now() + ttl))
        resp = Response(status_code=303, headers={**HEADERS, "Location": f"/s/{token}"})
        resp.set_cookie("bps", cookie, max_age=ttl, path=f"/s/{token}", secure=True, httponly=True, samesite="lax")
        return resp

    @r.get("/s/{token}/p/{name}")
    def photo(token: str, name: str, request: Request):
        """One cleaned copy, decrypted in memory with the link's own key. Nothing else is ever served here."""
        m = re.fullmatch(r"(\d{1,4})\.jpg", name)
        row = live_share(token)
        if m is None or row is None or row["state"] == "preparing" or not session_of(request, row):
            return gone()
        path = share_dir(row["id"]) / f"{int(m.group(1))}.jpg.enc"
        if not path.is_file():
            return gone()
        try:
            data = nacl.secret.SecretBox(copy_key(token)).decrypt(path.read_bytes())
        except nacl.exceptions.CryptoError:
            return gone()
        return Response(data, media_type="image/jpeg", headers={**HEADERS, "Content-Disposition": "inline"})

    r.sweep = sweep          # for tests and maintenance
    return r
