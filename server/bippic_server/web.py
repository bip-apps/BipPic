"""The web viewer: the family's photos in any browser, for relatives with no Android phone (owner, 2026-12-02).

Served by this server at /web as a small progressive web app (web/: HTML, CSS, one script, a manifest and icons;
nothing from any other site, strict Content-Security-Policy). Read only: no upload, no delete.

Signing in (the safest design that reuses what the phone app already does):

- Family members sign in with their **passkey** through the same Immich + Pocket ID sign-in the Android app uses
  (Immich's OAuth with PKCE), with this server as the client: GET /web/auth/start makes the PKCE verifier and
  state (kept here, the state also in a short HttpOnly cookie bound to this browser), asks Immich for Pocket ID's
  page and sends the browser there; Pocket ID asks for the passkey (Face ID / Touch ID on an iPhone) and comes back
  to /web/auth/callback; this server finishes the sign-in with Immich, turns that short Immich session into a
  read-only Immich API key for this browser (the same way the phone app turns it into the phone's key), and ends
  the Immich session. Needs one more callback URL in Pocket ID's "Immich" client:
  https://<your photo address>/web/auth/callback (server/kit/SETUP.md step 6).
- "Home Wi-Fi only" servers (no passkeys there): email + password, exactly like the phone app offers there.
- Friends (circles): no account and no password; the invite link, opened in the browser, signs that browser in
  as a friend (a friend key for "this browser", like a friend's phone).

What the browser holds: only an HttpOnly, Secure, SameSite=Lax cookie (Path=/web), 32 random bytes; this server
keeps its SHA-256 only. The Immich key (or friend key) never leaves this server: it is kept sealed (libsodium
secretbox, with a key derived from BIPPIC_ADMIN_TOKEN, never in the data folder) next to the session. Sessions
end after 7 days without use and 30 days at most; the cookie is renewed every 12 hours. Every POST needs the
session's CSRF token (X-BipPic-CSRF) and a same-site Origin. Signing a browser out deletes its Immich key
(or signs that friend "browser" out), at once.

What a member sees is exactly what their own Immich account lets them see (their own timeline, their albums and
the ones shared with them, On this day), fetched here with their own key: never wider. The weekly digest and the
friends' "Shared with you" are the existing routes (digest.py, friends.py), reached through /web/api/x/... with
the browser's own key put in by this server, under their own rules. Pictures and videos are streamed through
here: no Immich address or key reaches the browser. Kids: the kid view (no originals to download).

For the phone app: GET /family/web/sessions, DELETE /family/web/sessions/{id}, POST /family/web/sessions/sign-out-all
(the Privacy check's "Web viewer: N browsers signed in · Sign out all").
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import re
import secrets
import threading
import time
import urllib.parse
from pathlib import Path
from typing import Optional

import anyio
import httpx
import nacl.encoding
import nacl.exceptions
import nacl.hash
import nacl.secret
from fastapi import APIRouter, Depends, HTTPException, Query, Request
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse, Response, StreamingResponse
from pydantic import BaseModel, Field
from starlette.datastructures import Headers

from .db import Database, now
from .privacy import HOME_NETWORK, HOME_WIFI, access_of

WEB_DIR = Path(__file__).parent / "web"
COOKIE, LOGIN_COOKIE, JOIN_COOKIE = "bippic_web", "bippic_login", "bippic_join"
IDLE = 7 * 86400                 # signed out after a week without use
MAX_AGE = 30 * 86400             # and after 30 days at most (sign in again)
ROTATE = 12 * 3600               # a new cookie every 12 hours
GRACE = 120                      # the previous cookie still works 2 minutes (pictures loading meanwhile)
LOGIN_SECONDS = 600
MAX_BROWSERS = 10                # per person: the oldest is signed out beyond that
UUID = re.compile(r"^[0-9a-fA-F-]{36}$")
BUCKET = re.compile(r"^\d{4}-\d{2}-\d{2}(T00:00:00(\.000)?Z)?$")
FORWARD = "/web/api/x/"

# The browser's Immich key: only what a read-only viewer needs. apiKey.delete: so signing out deletes this very key.
KEY_PERMISSIONS = ["asset.read", "asset.view", "asset.download", "timeline.read", "album.read", "memory.read",
                   "user.read", "apiKey.delete"]
KID_KEY_PERMISSIONS = [p for p in KEY_PERMISSIONS if p != "asset.download"]

CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob:; media-src 'self'; "
       "connect-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")
SECURITY_HEADERS = [
    (b"content-security-policy", CSP.encode()),
    (b"x-content-type-options", b"nosniff"),
    (b"referrer-policy", b"no-referrer"),
    (b"x-frame-options", b"DENY"),
    (b"cross-origin-opener-policy", b"same-origin"),
    (b"cross-origin-resource-policy", b"same-origin"),
    (b"permissions-policy", b"camera=(), microphone=(), geolocation=(), payment=(), usb=(), interest-cohort=()"),
    (b"x-robots-tag", b"noindex, nofollow"),
]

# Existing routes a signed-in browser may reach through /web/api/x/<route> (method, path pattern, query keys).
MEMBER_FORWARD = [
    ("GET", re.compile(r"/family/me"), ()),
    ("GET", re.compile(r"/family/digest"), ("tz",)),
    ("POST", re.compile(r"/family/digest/now"), ("tz",)),
    ("GET", re.compile(r"/family/digest/photo/[0-9a-fA-F-]{36}"), ("size",)),
]
FRIEND_FORWARD = [
    ("GET", re.compile(r"/friends/me"), ()),
    ("GET", re.compile(r"/friends/albums"), ()),
    ("GET", re.compile(r"/friends/albums/\d{1,9}"), ()),
    ("GET", re.compile(r"/friends/albums/\d{1,9}/p/\d{1,6}\.jpg"), ("download",)),
    ("POST", re.compile(r"/friends/albums/\d{1,9}/p/\d{1,6}/like"), ()),
]
log = logging.getLogger("bippic.web")

STATIC = {
    "boot.js": "text/javascript; charset=utf-8",
    "app.js": "text/javascript; charset=utf-8",
    "app.css": "text/css; charset=utf-8",
    "manifest.webmanifest": "application/manifest+json",
    "icon-192.png": "image/png",
    "icon-512.png": "image/png",
    "icon-maskable-512.png": "image/png",
    "apple-touch-icon.png": "image/png",
}

SCHEMA = """
CREATE TABLE IF NOT EXISTS web_sessions (    -- browsers signed in to the web viewer
    id           INTEGER PRIMARY KEY,
    token_hash   TEXT NOT NULL UNIQUE,       -- SHA-256 of the cookie (the cookie itself is only in the browser)
    prev_hash    TEXT,                       -- the cookie before the last renewal, for GRACE seconds
    prev_until   INTEGER,
    kind         TEXT NOT NULL,              -- member | friend
    subject      TEXT NOT NULL,              -- Immich id of the member, or the friend's id
    device_id    INTEGER,                    -- friend: their friend_devices row for this browser
    key_id       TEXT,                       -- member: the Immich id of this browser's key
    cred         BLOB NOT NULL,              -- the key (Immich or friend), sealed; never sent to the browser
    label        TEXT NOT NULL,              -- "Safari on iPhone"
    created_at   INTEGER NOT NULL,
    rotated_at   INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    expires_at   INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS web_logins (      -- passkey sign-ins in progress (10 minutes)
    state_hash   TEXT PRIMARY KEY,
    verifier     TEXT NOT NULL,
    created_at   INTEGER NOT NULL
);
"""


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def _b64url(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def init(conn) -> None:
    conn.executescript(SCHEMA)


def label_of(ua: str) -> str:
    """A plain name for a browser ("Safari on iPhone"), from its User-Agent; nothing else of it is kept."""
    ua = ua or ""
    device = ("iPhone" if "iPhone" in ua else "iPad" if "iPad" in ua else "Android" if "Android" in ua
              else "Mac" if "Macintosh" in ua else "Windows" if "Windows" in ua else "Linux" if "Linux" in ua else "")
    browser = ("Edge" if "Edg/" in ua else "Firefox" if ("Firefox/" in ua or "FxiOS" in ua) else
               "Chrome" if ("Chrome/" in ua or "CriOS" in ua) else "Safari" if "Safari/" in ua else "Browser")
    return f"{browser} on {device}" if device else browser


def browsers_of(db: Database, immich_id: str) -> int:
    """How many browsers this member has signed in to the web viewer (for the Privacy check)."""
    if db.r.execute("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'web_sessions'").fetchone() is None:
        return 0
    t = now()
    return db.r.execute("SELECT COUNT(*) FROM web_sessions WHERE kind = 'member' AND subject = ? AND expires_at > ? "
                        "AND last_seen_at > ?", (immich_id, t, t - IDLE)).fetchone()[0]


class PasswordSignIn(BaseModel):
    email: str = Field(min_length=3, max_length=120)
    password: str = Field(min_length=1, max_length=200)


class JoinWeb(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    email: str = Field(min_length=3, max_length=120)


class JoinPassword(BaseModel):
    password: str = Field(min_length=10, max_length=200)


class WebService:
    """Sessions, sealed keys and the checks shared by the routes and the forwarding middleware."""

    def __init__(self, db: Database, cfg, hooks, secret: str, friends_on: bool):
        self.db, self.cfg, self.hooks, self.friends_on = db, cfg, hooks, friends_on
        master = nacl.hash.blake2b(secret.encode(), digest_size=32, key=b"bippic web sessions v1",
                                   encoder=nacl.encoding.RawEncoder)
        self.master = master
        self.box = nacl.secret.SecretBox(master)
        self.lock = threading.Lock()
        self.hits: dict[str, list[float]] = {}
        parts = urllib.parse.urlsplit(cfg.public_url)
        self.public_origin = f"{parts.scheme}://{parts.netloc}".lower()
        self.public_host = parts.netloc.lower()
        with db.lock:
            init(db.conn)

    # ---------- small helpers ----------

    def limit(self, key: str, n: int) -> None:
        with self.lock:
            hits = [t for t in self.hits.get(key, []) if time.monotonic() - t < 3600]
            if len(hits) >= n:
                raise HTTPException(429, "Too many tries. Wait an hour, then try again.")
            self.hits[key] = hits + [time.monotonic()]
            if len(self.hits) > 5000:
                self.hits.clear()

    def password_allowed(self) -> bool:
        """Password sign-in only where the phone app offers it as the way in: a "Home Wi-Fi only" server (passkeys
        need a real name). With a domain or Tailscale, passkeys only."""
        return access_of(self.cfg.public_url) in (HOME_WIFI, HOME_NETWORK)

    def seal(self, value: str) -> bytes:
        return bytes(self.box.encrypt(value.encode()))

    def unseal(self, blob: bytes) -> str:
        return self.box.decrypt(bytes(blob)).decode()

    def csrf_of(self, row) -> str:
        return nacl.hash.blake2b(f"csrf:{row['id']}:{row['created_at']}:{row['subject']}".encode(), digest_size=32,
                                 key=self.master, encoder=nacl.encoding.HexEncoder).decode()

    def origin_ok(self, headers: Headers) -> bool:
        """A state-changing call must come from this site: Origin (when the browser sends one) is this server's
        own address, or the address the browser used (Tailscale, home Wi-Fi), never another site."""
        origin = (headers.get("origin") or "").lower().rstrip("/")
        if not origin:
            return headers.get("sec-fetch-site", "same-origin") in ("same-origin", "none")
        host = (headers.get("host") or "").lower()
        return origin == self.public_origin or (bool(host) and origin == f"https://{host}")

    def page_call_ok(self, request: Request) -> None:
        """Before a session exists (joining, password): same-site Origin and BipPic's own header (another site
        can't add it without asking first, which this server never allows)."""
        if not self.origin_ok(request.headers) or request.headers.get("x-bippic-web") != "1":
            raise HTTPException(403, "Open this page from your family's address.")

    def immich(self, method: str, path: str, key: Optional[str] = None, bearer: Optional[str] = None, **kw) -> httpx.Response:
        headers = {"x-api-key": key} if key else ({"Authorization": f"Bearer {bearer}"} if bearer else {})
        try:
            return self.cfg.client.request(method, self.cfg.immich_url + path, headers=headers, **kw)
        except httpx.HTTPError:
            raise HTTPException(502, "The photo server can't be reached right now. Try again in a moment.")

    # ---------- sessions ----------

    def new_session(self, kind: str, subject: str, cred: str, label: str, key_id: Optional[str] = None,
                    device_id: Optional[int] = None) -> str:
        token = secrets.token_urlsafe(32)
        t = now()
        ended = []
        with self.db.tx() as c:
            c.execute("INSERT INTO web_sessions (token_hash, kind, subject, device_id, key_id, cred, label, created_at, "
                      "rotated_at, last_seen_at, expires_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                      (_h(token), kind, subject, device_id, key_id, self.seal(cred), label[:60], t, t, t, t + MAX_AGE))
            rows = c.execute("SELECT * FROM web_sessions WHERE kind = ? AND subject = ? ORDER BY last_seen_at DESC",
                             (kind, subject)).fetchall()
            for old in rows[MAX_BROWSERS:]:
                ended.append(self._drop(c, old))
        self._after_end(ended)
        self.sweep()
        return token

    def _drop(self, c, row) -> dict:
        """Removes one session row (in a transaction); returns what to revoke outside of it."""
        c.execute("DELETE FROM web_sessions WHERE id = ?", (row["id"],))
        if row["kind"] == "friend" and row["device_id"]:
            c.execute("UPDATE friend_devices SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL", (now(), row["device_id"]))
        return dict(row)

    def _after_end(self, rows: list[dict]) -> None:
        """A member's browser key is deleted in Immich (best effort: the sealed copy is already gone here)."""
        for row in rows:
            if row["kind"] != "member" or not row.get("key_id"):
                continue
            try:
                key = self.unseal(row["cred"])
                self.cfg.client.delete(self.cfg.immich_url + f"/api/api-keys/{row['key_id']}", headers={"x-api-key": key})
            except (httpx.HTTPError, nacl.exceptions.CryptoError, ValueError):
                pass

    def end_where(self, where: str, args: tuple) -> int:
        with self.db.tx() as c:
            ended = [self._drop(c, row) for row in c.execute("SELECT * FROM web_sessions WHERE " + where, args).fetchall()]
        self._after_end(ended)
        return len(ended)

    def sweep(self) -> None:
        t = now()
        with self.db.tx() as c:
            c.execute("DELETE FROM web_logins WHERE created_at < ?", (t - LOGIN_SECONDS,))
        self.end_where("expires_at <= ? OR last_seen_at <= ?", (t, t - IDLE))

    def resolve(self, cookies: dict) -> Optional[dict]:
        """The session of this browser's cookie, or None. Checked on every request: a removed member or friend, a
        friend's browser signed out, an expired or idle session: refused (and ended) at once."""
        token = cookies.get(COOKIE) or ""
        if not token or len(token) > 100:
            return None
        h, t = _h(token), now()
        row = self.db.r.execute("SELECT * FROM web_sessions WHERE token_hash = ? OR (prev_hash = ? AND prev_until >= ?)",
                                (h, h, t)).fetchone()
        if row is None:
            return None
        alive = row["expires_at"] > t and row["last_seen_at"] > t - IDLE
        if alive and row["kind"] == "member":
            alive = self.db.r.execute("SELECT 1 FROM members WHERE immich_id = ? AND status = 'active'",
                                      (row["subject"],)).fetchone() is not None
        elif alive and row["kind"] == "friend":
            alive = self.friends_on and self.db.r.execute(
                "SELECT 1 FROM friend_devices d JOIN friends f ON f.id = d.friend_id WHERE d.id = ? AND d.revoked_at IS NULL "
                "AND f.status = 'active'", (row["device_id"],)).fetchone() is not None
        if not alive:
            self.end_where("id = ?", (row["id"],))
            return None
        if t - row["last_seen_at"] >= 60:
            with self.db.tx() as c:
                c.execute("UPDATE web_sessions SET last_seen_at = ? WHERE id = ?", (t, row["id"]))
        out = dict(row)
        out["current_hash"] = h
        return out

    def rotate(self, row: dict) -> Optional[str]:
        """A new cookie every ROTATE seconds (the old one works GRACE seconds more)."""
        if now() - row["rotated_at"] < ROTATE or row["current_hash"] != row["token_hash"]:
            return None
        token = secrets.token_urlsafe(32)
        with self.db.tx() as c:
            c.execute("UPDATE web_sessions SET prev_hash = token_hash, prev_until = ?, token_hash = ?, rotated_at = ? "
                      "WHERE id = ?", (now() + GRACE, _h(token), now(), row["id"]))
        return token

    def forward_rule(self, row: dict, method: str, path: str) -> Optional[tuple]:
        rules = MEMBER_FORWARD if row["kind"] == "member" else FRIEND_FORWARD
        if ".." in path or "//" in path or "%" in path:
            return None
        return next((r for r in rules if r[0] == method and r[1].fullmatch(path)), None)

    # ---------- signing in ----------

    def finish_member(self, access_token: str, label: str) -> str:
        """A fresh Immich session (passkey or password) -> this browser's own read-only key, then the session ends.
        Only for a family member (a kid gets no download permission); the member checks are family.py's own."""
        me = self.immich("GET", "/api/users/me", bearer=access_token)
        if me.status_code != 200:
            raise HTTPException(401, "The photo server didn't accept this sign-in.")
        uid = me.json().get("id", "")
        row = self.db.r.execute("SELECT role, status FROM members WHERE immich_id = ?", (uid,)).fetchone()
        kid = row is not None and row["role"] == "kid"
        made = self.immich("POST", "/api/api-keys", bearer=access_token,
                           json={"name": f"BipPic web · {label} · {secrets.token_hex(2)}",
                                 "permissions": KID_KEY_PERMISSIONS if kid else KEY_PERMISSIONS})
        try:
            self.immich("POST", "/api/auth/logout", bearer=access_token)        # end the sign-in session
        except HTTPException:
            pass
        if made.status_code >= 400:
            raise HTTPException(502, f"photo server: HTTP {made.status_code}")
        data = made.json()
        key = data["secret"]
        key_id = data.get("id") or (data.get("apiKey") or {}).get("id")
        try:
            m = self.hooks.member(x_api_key=key)             # frames, friends, removed people: refused as in the app
        except HTTPException:
            try:
                self.cfg.client.delete(self.cfg.immich_url + f"/api/api-keys/{key_id}", headers={"x-api-key": key})
            except httpx.HTTPError:
                pass
            raise
        return self.new_session("member", m["immich_id"], key, label, key_id=key_id)


def set_cookie(resp: Response, token: str) -> None:
    resp.set_cookie(COOKIE, token, max_age=IDLE, path="/web", secure=True, httponly=True, samesite="lax")


def no_store(data, status: int = 200) -> JSONResponse:
    return JSONResponse(data, status_code=status, headers={"Cache-Control": "no-store, private"})


def item_of_bucket(o: dict, k: int) -> Optional[dict]:
    """One photo of an Immich timeline bucket (each field is one array), with only what the viewer shows."""
    def col(name, default=None):
        a = o.get(name)
        return a[k] if isinstance(a, list) and k < len(a) else default
    if col("isTrashed", False):
        return None
    aid = col("id")
    if not isinstance(aid, str) or not UUID.match(aid):
        return None
    ratio = col("ratio", 1) or 1
    return {"id": aid, "taken": col("fileCreatedAt") or col("localDateTime"), "video": not col("isImage", True),
            "ratio": round(float(ratio), 4) if isinstance(ratio, (int, float)) else 1,
            "city": col("city") or None, "country": col("country") or None}


def item_of_asset(a: dict) -> Optional[dict]:
    aid = a.get("id")
    if not isinstance(aid, str) or not UUID.match(aid) or a.get("isTrashed"):
        return None
    ex = a.get("exifInfo") or {}
    w, h = ex.get("exifImageWidth") or 0, ex.get("exifImageHeight") or 0
    return {"id": aid, "taken": a.get("fileCreatedAt") or a.get("localDateTime"), "video": a.get("type") == "VIDEO",
            "ratio": round(w / h, 4) if w and h else 1, "city": ex.get("city") or None, "country": ex.get("country") or None}


def web_router(db: Database, cfg, hooks, secret: str) -> APIRouter:
    """[hooks]: family.py's member check and invite steps (family_router(...).web_hooks)."""
    svc = WebService(db, cfg, hooks, secret, friends_on=bool(cfg.circles))
    r = APIRouter()

    # ---------- the app itself (static, no secrets in it) ----------

    # Each script and style gets its own address per version (app.js?v=1a2b…): a browser or Cloudflare that kept an
    # old copy for hours (2026-12-04: a fixed typo still broke Chrome on a PC) always loads the new one at once.
    shell = (WEB_DIR / "index.html").read_text(encoding="utf-8")
    for asset in ("boot.js", "app.js", "app.css"):
        v = hashlib.sha256((WEB_DIR / asset).read_bytes()).hexdigest()[:12]
        shell = shell.replace(f'"/web/{asset}"', f'"/web/{asset}?v={v}"')

    def page() -> Response:
        return Response(shell, media_type="text/html; charset=utf-8", headers={"Cache-Control": "no-cache"})

    @r.get("/web")
    def web_root():
        return RedirectResponse("/web/", status_code=308)

    @r.get("/web/")
    def web_index():
        return page()

    @r.get("/web/join/{code}")
    def web_join_page(code: str):
        return page()

    @r.get("/web/{name}")
    def web_static(name: str):
        if name not in STATIC:
            raise HTTPException(404, "Not Found")
        cache = "public, max-age=86400" if name.endswith(".png") else "no-cache"
        return FileResponse(WEB_DIR / name, media_type=STATIC[name], headers={"Cache-Control": cache})

    # ---------- who is signed in here ----------

    def session_of(request: Request) -> dict:
        row = svc.resolve(request.cookies)
        if row is None:
            raise HTTPException(401, "Not signed in")
        return row

    def web_member(request: Request) -> tuple[dict, str, dict]:
        row = session_of(request)
        if row["kind"] != "member":
            raise HTTPException(403, "Friends see only what's shared with them.")
        key = svc.unseal(row["cred"])
        try:
            m = hooks.member(x_api_key=key)
        except HTTPException as e:
            if e.status_code == 401:                        # its key was deleted in Immich: this browser is out
                svc.end_where("id = ?", (row["id"],))
            raise
        return m, key, row

    def csrf(request: Request, row: dict) -> None:
        sent = request.headers.get("x-bippic-csrf") or ""
        if not svc.origin_ok(request.headers) or not hmac.compare_digest(sent, svc.csrf_of(row)):
            raise HTTPException(403, "Reload the page and try again.")

    @r.get("/web/api/session")
    def session(request: Request):
        row = svc.resolve(request.cookies)
        if row is None:
            return no_store({"signed_in": False, "passkey": True, "password": svc.password_allowed(),
                             "friends": svc.friends_on})
        if row["kind"] == "member":
            m, _, _ = web_member(request)
            out = {"signed_in": True, "kind": "member", "name": m["name"], "role": m["role"],
                   "download": m["role"] != "kid"}
        else:
            f = db.r.execute("SELECT f.name, m.name AS inviter FROM friends f LEFT JOIN members m ON m.immich_id = f.invited_by "
                             "WHERE f.id = ?", (row["subject"],)).fetchone()
            out = {"signed_in": True, "kind": "friend", "name": f["name"] if f else "",
                   "from": ((f["inviter"] or "").split(" ")[0] if f else ""), "role": "friend", "download": False}
        out |= {"csrf": svc.csrf_of(row), "browser": row["label"], "since": row["created_at"]}
        resp = no_store(out)
        token = svc.rotate(row)
        if token:
            set_cookie(resp, token)
        return resp

    @r.get("/web/api/sessions")
    def my_sessions(request: Request):
        row = session_of(request)
        rows = db.r.execute("SELECT id, label, created_at, last_seen_at FROM web_sessions WHERE kind = ? AND subject = ? "
                            "ORDER BY last_seen_at DESC", (row["kind"], row["subject"])).fetchall()
        return no_store([{"id": x["id"], "label": x["label"], "since": x["created_at"], "last_seen": x["last_seen_at"],
                          "this": x["id"] == row["id"]} for x in rows])

    # The page's own safety net (boot.js): what went wrong in a browser, written to this server's log so the
    # family's admin can see it. Text only, short, from this site only, at most a few per minute.
    client_errors: list[float] = []

    @r.post("/web/api/client-error")
    async def client_error(request: Request):
        if not svc.origin_ok(request.headers):
            raise HTTPException(403, "Not from this site")
        t = time.time()
        client_errors[:] = [x for x in client_errors if x > t - 60]
        if len(client_errors) >= 10:
            return Response(status_code=204)
        client_errors.append(t)
        try:
            raw = json.loads((await request.body())[:2000] or b"{}")
        except ValueError:
            raw = {}
        clean = lambda v, n: re.sub(r"[^ -~]", "?", str(v or ""))[:n]   # one log line, printable only
        ua = request.headers.get("user-agent", "")
        log.warning("web viewer error in a browser (%s, %s): %s", label_of(ua), clean(raw.get("page"), 60),
                    clean(raw.get("what"), 500))
        return Response(status_code=204)

    @r.post("/web/api/sign-out")
    def sign_out(request: Request):
        row = session_of(request)
        csrf(request, row)
        svc.end_where("id = ?", (row["id"],))
        resp = no_store({"ok": True})
        resp.delete_cookie(COOKIE, path="/web", secure=True, httponly=True, samesite="lax")
        return resp

    @r.post("/web/api/sign-out-all")
    def sign_out_all(request: Request):
        row = session_of(request)
        csrf(request, row)
        n = svc.end_where("kind = ? AND subject = ?", (row["kind"], row["subject"]))
        resp = no_store({"signed_out": n})
        resp.delete_cookie(COOKIE, path="/web", secure=True, httponly=True, samesite="lax")
        return resp

    # ---------- passkey sign-in (Immich's OAuth through Pocket ID, PKCE; this server is the client) ----------

    redirect_uri = cfg.public_url + "/web/auth/callback"

    def back(error: str) -> RedirectResponse:
        resp = RedirectResponse(f"/web/#error={error}", status_code=303)
        resp.delete_cookie(LOGIN_COOKIE, path="/web/auth", secure=True, httponly=True, samesite="lax")
        return resp

    @r.get("/web/auth/start")
    def auth_start(request: Request):
        host = (request.headers.get("host") or "").lower()
        if host and host != svc.public_host:
            # Pocket ID comes back to the family's own address: start there, so this browser's cookies match.
            return RedirectResponse(cfg.public_url + "/web/auth/start", status_code=303)
        svc.limit("start:" + (request.client.host if request.client else "?"), 60)
        verifier = _b64url(secrets.token_bytes(32))
        state = _b64url(secrets.token_bytes(24))
        challenge = _b64url(hashlib.sha256(verifier.encode()).digest())
        resp = svc.immich("POST", "/api/oauth/authorize",
                          json={"redirectUri": redirect_uri, "state": state, "codeChallenge": challenge})
        url = resp.json().get("url", "") if resp.status_code < 300 else ""
        # Only ever to this family's own sign-in page (never an open redirect).
        if not url.startswith(cfg.pocket_public_url.rstrip("/") + "/"):
            return back("passkey_off")
        with db.tx() as c:
            c.execute("DELETE FROM web_logins WHERE created_at < ?", (now() - LOGIN_SECONDS,))
            c.execute("INSERT INTO web_logins (state_hash, verifier, created_at) VALUES (?,?,?)", (_h(state), verifier, now()))
        out = RedirectResponse(url, status_code=303, headers={"Cache-Control": "no-store"})
        out.set_cookie(LOGIN_COOKIE, state, max_age=LOGIN_SECONDS, path="/web/auth", secure=True, httponly=True, samesite="lax")
        return out

    @r.get("/web/auth/callback")
    def auth_callback(request: Request, state: str = "", code: str = "", error: str = ""):
        mine = request.cookies.get(LOGIN_COOKIE) or ""
        if not state or not mine or len(state) > 100 or not hmac.compare_digest(state, mine):
            return back("expired")                       # not started in this browser (or too late)
        with db.tx() as c:
            row = c.execute("SELECT * FROM web_logins WHERE state_hash = ?", (_h(state),)).fetchone()
            c.execute("DELETE FROM web_logins WHERE state_hash = ?", (_h(state),))
        if row is None or row["created_at"] < now() - LOGIN_SECONDS:
            return back("expired")
        if error or not code:
            return back("cancelled")
        resp = svc.immich("POST", "/api/oauth/callback", json={
            "url": redirect_uri + "?" + request.url.query, "state": state, "codeVerifier": row["verifier"]})
        if resp.status_code >= 400:
            return back("refused")
        try:
            token = svc.finish_member(resp.json()["accessToken"], label_of(request.headers.get("user-agent", "")))
        except HTTPException as e:
            return back("not_family" if e.status_code in (401, 403) else "server")
        out = RedirectResponse("/web/", status_code=303, headers={"Cache-Control": "no-store"})
        out.delete_cookie(LOGIN_COOKIE, path="/web/auth", secure=True, httponly=True, samesite="lax")
        set_cookie(out, token)
        return out

    @r.post("/web/auth/password")
    def auth_password(body: PasswordSignIn, request: Request):
        """"Home Wi-Fi only" servers: email and password, as in the phone app there (the password isn't kept)."""
        svc.page_call_ok(request)
        if not svc.password_allowed():
            raise HTTPException(404, "Sign in with your passkey.")
        svc.limit("pw:" + (request.client.host if request.client else "?"), 10)
        svc.limit("pwmail:" + body.email.strip().lower(), 10)
        login = svc.immich("POST", "/api/auth/login", json={"email": body.email.strip(), "password": body.password})
        if login.status_code in (400, 401):
            raise HTTPException(401, "Wrong email or password.")
        if login.status_code >= 400:
            raise HTTPException(502, f"photo server: HTTP {login.status_code}")
        token = svc.finish_member(login.json()["accessToken"], label_of(request.headers.get("user-agent", "")))
        resp = no_store({"ok": True})
        set_cookie(resp, token)
        return resp

    # ---------- joining with an invite, in the browser (no Android needed) ----------

    def join_cookie(resp: Response, value: str) -> None:
        resp.set_cookie(JOIN_COOKIE, value, max_age=3 * 86400, path="/web", secure=True, httponly=True, samesite="lax")

    def pending_of(request: Request) -> tuple[str, int, str]:
        raw = request.cookies.get(JOIN_COOKIE) or ""
        m = re.fullmatch(r"([mf])\.(\d{1,12})\.([A-Za-z0-9_-]{10,64})", raw)
        if not m:
            raise HTTPException(404, "Nothing waiting here")
        return m.group(1), int(m.group(2)), m.group(3)

    def friend_signed_in(out: dict, label: str) -> str:
        dev = db.r.execute("SELECT id FROM friend_devices WHERE key_hash = ?", (_h(out["friend_key"]),)).fetchone()
        return svc.new_session("friend", out["friend_id"], out["friend_key"], label, device_id=dev["id"])

    @r.get("/web/api/join/{code}")
    def join_about(code: str, request: Request):
        svc.limit("about:" + (request.client.host if request.client else "?"), 60)
        inv = hooks.find_invite(code)
        if not hooks.photos_valid(inv):
            raise HTTPException(404, "This invite is not valid any more. Ask for a new one.")
        inviter = db.r.execute("SELECT name FROM members WHERE immich_id = ?", (inv["inviter_id"],)).fetchone()
        kind = "friend" if inv["role"] == "friend" else "kid_qr" if inv["kid_qr"] else "person"
        if kind == "friend" and not svc.friends_on:
            raise HTTPException(404, "This invite is not valid any more. Ask for a new one.")
        return no_store({"kind": kind, "name": inv["name"], "role": inv["role"],
                         "from": (inviter["name"] if inviter else "").split(" ")[0] or "Your family",
                         "password": svc.password_allowed()})

    @r.post("/web/api/join/{code}")
    def join_person(code: str, body: JoinWeb, request: Request):
        svc.page_call_ok(request)
        out = hooks.join(code, hooks.JoinIn(name=body.name, email=body.email), request)
        resp = no_store({"status": out["status"]})
        join_cookie(resp, f"m.{out['request_id']}.{out['secret']}")
        return resp

    @r.post("/web/api/join/{code}/friend")
    def join_friend(code: str, request: Request):
        svc.page_call_ok(request)
        if not svc.friends_on or hooks.join_friend is None:
            raise HTTPException(404, "This invite is not valid any more. Ask for a new one.")
        label = label_of(request.headers.get("user-agent", "")) + " (web)"
        out = json.loads(hooks.join_friend(code, hooks.KidSignIn(device=label), request).body)
        if out.get("status") == "signed_in":
            resp = no_store({"status": "signed_in"})
            set_cookie(resp, friend_signed_in(out, label))
            return resp
        resp = no_store({"status": "pending"})
        join_cookie(resp, f"f.{out['request_id']}.{out['secret']}")
        return resp

    @r.get("/web/api/joining")
    def join_waiting(request: Request):
        kind, rid, secret = pending_of(request)
        st = hooks.join_status(rid, secret)
        if kind == "f":
            if st["status"] != "approved":
                return no_store({"status": st["status"], "friend": True})
            label = label_of(request.headers.get("user-agent", "")) + " (web)"
            out = json.loads(hooks.join_friend_key(rid, hooks.KidKeyIn(secret=secret, device=label), request).body)
            resp = no_store({"status": "signed_in", "friend": True})
            set_cookie(resp, friend_signed_in(out, label))
            resp.delete_cookie(JOIN_COOKIE, path="/web", secure=True, httponly=True, samesite="lax")
            return resp
        return no_store({"status": st["status"], "name": st.get("name"), "setup_url": st.get("setup_url"),
                         "password": svc.password_allowed()})

    @r.post("/web/api/joining/password")
    def join_password(body: JoinPassword, request: Request):
        """"Home Wi-Fi only": the approved person chooses their password, then this browser is signed in."""
        svc.page_call_ok(request)
        kind, rid, secret = pending_of(request)
        if kind != "m":
            raise HTTPException(404, "Nothing waiting here")
        done = hooks.join_password(rid, hooks.PasswordIn(secret=secret, password=body.password), request)
        login = svc.immich("POST", "/api/auth/login", json={"email": done["email"], "password": body.password})
        resp = no_store({"ok": True})
        resp.delete_cookie(JOIN_COOKIE, path="/web", secure=True, httponly=True, samesite="lax")
        if login.status_code < 300:
            set_cookie(resp, svc.finish_member(login.json()["accessToken"], label_of(request.headers.get("user-agent", ""))))
        return resp

    @r.post("/web/api/joining/done")
    def join_done(request: Request):
        svc.page_call_ok(request)
        kind, rid, secret = pending_of(request)
        hooks.join_done(rid, secret)
        resp = no_store({"ok": True})
        resp.delete_cookie(JOIN_COOKIE, path="/web", secure=True, httponly=True, samesite="lax")
        return resp

    # ---------- a member's photos, read with their own key (exactly what their account may see) ----------

    def immich_json(key: str, path: str):
        resp = svc.immich("GET", path, key=key)
        if resp.status_code in (400, 403, 404):
            raise HTTPException(404, "Not found")
        if resp.status_code >= 300:
            raise HTTPException(502, "The photo server can't answer right now.")
        return resp.json()

    @r.get("/web/api/timeline")
    def timeline(who=Depends(web_member)):
        _, key, _ = who
        buckets = immich_json(key, "/api/timeline/buckets?visibility=timeline")
        return no_store([{"bucket": b["timeBucket"], "count": int(b.get("count", 0))} for b in buckets
                         if isinstance(b, dict) and BUCKET.match(str(b.get("timeBucket", "")))])

    @r.get("/web/api/timeline/{bucket}")
    def timeline_month(bucket: str, who=Depends(web_member)):
        _, key, _ = who
        if not BUCKET.match(bucket):
            raise HTTPException(404, "Not found")
        o = immich_json(key, "/api/timeline/bucket?visibility=timeline&timeBucket=" + urllib.parse.quote(bucket))
        n = len(o.get("id") or [])
        return no_store([x for x in (item_of_bucket(o, k) for k in range(n)) if x])

    @r.get("/web/api/albums")
    def albums(who=Depends(web_member)):
        m, key, _ = who
        out = []
        for a in immich_json(key, "/api/albums"):
            if not isinstance(a, dict) or not UUID.match(str(a.get("id", ""))):
                continue
            cover = a.get("albumThumbnailAssetId")
            owner = a.get("owner") or {}
            out.append({"id": a["id"], "name": a.get("albumName") or "Album", "count": int(a.get("assetCount") or 0),
                        "cover": cover if isinstance(cover, str) and UUID.match(cover) else None,
                        "shared": bool(a.get("shared")), "mine": a.get("ownerId") == m["immich_id"],
                        "by": (owner.get("name") or "").split(" ")[0] or None,
                        "updated": a.get("lastModifiedAssetTimestamp") or a.get("updatedAt")})
        out.sort(key=lambda x: x["updated"] or "", reverse=True)
        return no_store(out)

    @r.get("/web/api/albums/{album_id}")
    def album(album_id: str, who=Depends(web_member)):
        _, key, _ = who
        if not UUID.match(album_id):
            raise HTTPException(404, "Not found")
        info = immich_json(key, f"/api/albums/{album_id}?withoutAssets=true")
        items = []
        for b in immich_json(key, f"/api/timeline/buckets?albumId={album_id}")[:240]:
            bucket = str(b.get("timeBucket", ""))
            if not BUCKET.match(bucket):
                continue
            o = immich_json(key, f"/api/timeline/bucket?albumId={album_id}&timeBucket=" + urllib.parse.quote(bucket))
            items += [x for x in (item_of_bucket(o, k) for k in range(len(o.get("id") or []))) if x]
            if len(items) >= 5000:
                break
        items.sort(key=lambda x: x["taken"] or "", reverse=True)
        return no_store({"id": album_id, "name": info.get("albumName") or "Album", "shared": bool(info.get("shared")),
                         "items": items})

    @r.get("/web/api/memories")
    def memories(day: str = Query("", max_length=10), who=Depends(web_member)):
        _, key, _ = who
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", day):
            day = time.strftime("%Y-%m-%d", time.gmtime())
        out = []
        this_year = int(day[:4])
        for mem in immich_json(key, f"/api/memories?for={day}"):
            if not isinstance(mem, dict):
                continue
            items = [x for x in (item_of_asset(a) for a in mem.get("assets") or [] if isinstance(a, dict)) if x]
            if not items:
                continue
            year = int((mem.get("data") or {}).get("year") or 0)
            ago = this_year - year if year else 0
            out.append({"title": ("1 year ago today" if ago == 1 else f"{ago} years ago today") if ago > 0 else "Memory",
                        "items": items[:60]})
        return no_store(out)

    @r.get("/web/api/asset/{asset_id}/thumb")
    def thumb(asset_id: str, size: str = "thumbnail", who=Depends(web_member)):
        _, key, _ = who
        if not UUID.match(asset_id) or size not in ("thumbnail", "preview"):
            raise HTTPException(404, "Not found")
        resp = svc.immich("GET", f"/api/assets/{asset_id}/thumbnail?size={size}", key=key)
        if resp.status_code != 200:
            raise HTTPException(404, "Not found")
        kind = resp.headers.get("content-type", "image/jpeg")
        if not kind.startswith("image/"):
            raise HTTPException(404, "Not found")
        return Response(resp.content, media_type=kind, headers={"Cache-Control": "private, max-age=3600"})

    def stream(key: str, path: str, extra: dict, keep: tuple, disposition: Optional[str] = None) -> StreamingResponse:
        headers = {"x-api-key": key, **extra}
        try:
            upstream = cfg.client.send(cfg.client.build_request("GET", cfg.immich_url + path, headers=headers), stream=True)
        except httpx.HTTPError:
            raise HTTPException(502, "The photo server can't be reached right now.")
        if upstream.status_code not in (200, 206):
            upstream.close()
            raise HTTPException(404, "Not found")
        out = {k: v for k, v in upstream.headers.items() if k.lower() in keep}
        out["Cache-Control"] = "private, no-store"
        if disposition:
            out["Content-Disposition"] = disposition

        def body():
            try:
                yield from upstream.iter_bytes(64 * 1024)
            finally:
                upstream.close()

        return StreamingResponse(body(), status_code=upstream.status_code, headers=out)

    @r.get("/web/api/asset/{asset_id}/video")
    def video(asset_id: str, request: Request, who=Depends(web_member)):
        _, key, _ = who
        if not UUID.match(asset_id):
            raise HTTPException(404, "Not found")
        rng = request.headers.get("range")
        extra = {"Range": rng} if rng and len(rng) < 100 else {}
        return stream(key, f"/api/assets/{asset_id}/video/playback", extra,
                      ("content-type", "content-length", "content-range", "accept-ranges"))

    @r.get("/web/api/asset/{asset_id}/original")
    def original(asset_id: str, who=Depends(web_member)):
        """The original file, for adults (as in the app). Kids: the kid view, no downloads."""
        m, key, _ = who
        if m["role"] == "kid":
            raise HTTPException(403, "Ask a parent.")
        if not UUID.match(asset_id):
            raise HTTPException(404, "Not found")
        info = immich_json(key, f"/api/assets/{asset_id}")
        name = re.sub(r"[^A-Za-z0-9._-]", "_", str(info.get("originalFileName") or "photo.jpg"))[:80] or "photo.jpg"
        return stream(key, f"/api/assets/{asset_id}/original", {}, ("content-type", "content-length"),
                      disposition=f'attachment; filename="{name}"')

    # ---------- for the phone app (its own key): the Privacy check's "Web viewer" line ----------

    @r.get("/family/web/sessions")
    def app_sessions(m: dict = Depends(hooks.member)):
        rows = db.r.execute("SELECT id, label, created_at, last_seen_at FROM web_sessions WHERE kind = 'member' AND subject = ? "
                            "AND expires_at > ? AND last_seen_at > ? ORDER BY last_seen_at DESC",
                            (m["immich_id"], now(), now() - IDLE)).fetchall()
        return {"url": cfg.public_url + "/web/", "browsers": [
            {"id": x["id"], "label": x["label"], "since": x["created_at"], "last_seen": x["last_seen_at"]} for x in rows]}

    @r.delete("/family/web/sessions/{sid}")
    def app_sign_out_one(sid: int, m: dict = Depends(hooks.member)):
        if svc.end_where("id = ? AND kind = 'member' AND subject = ?", (sid, m["immich_id"])) == 0:
            raise HTTPException(404, "No such browser")
        return {"ok": True}

    @r.post("/family/web/sessions/sign-out-all")
    def app_sign_out_all(m: dict = Depends(hooks.member)):
        return {"signed_out": svc.end_where("kind = 'member' AND subject = ?", (m["immich_id"],))}

    r.web_service = svc
    return r


class WebMiddleware:
    """Pure ASGI: security headers on everything under /web, and /web/api/x/<route>: a signed-in browser reaching an
    allowed existing route (the digest, "Shared with you") with its own key, put in here (never in the browser)."""

    def __init__(self, app, service_ref):
        self.app = app
        self.ref = service_ref          # a one-item list: the WebService (made after the middleware is added)

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or not scope["path"].startswith("/web"):
            return await self.app(scope, receive, send)

        async def secured(message):
            if message["type"] == "http.response.start":
                names = {k.lower() for k, _ in message.get("headers", [])}
                extra = [(k, v) for k, v in SECURITY_HEADERS if k not in names]
                if b"cache-control" not in names:
                    extra.append((b"cache-control", b"no-store, private"))
                message = dict(message, headers=list(message.get("headers", [])) + extra)
            await send(message)

        svc: Optional[WebService] = self.ref[0] if self.ref else None
        if svc is None or not scope["path"].startswith(FORWARD):
            return await self.app(scope, receive, secured)
        rest = "/" + scope["path"][len(FORWARD):]
        headers = Headers(scope=scope)
        cookies = {}
        for part in (headers.get("cookie") or "").split(";"):
            k, _, v = part.strip().partition("=")
            if k:
                cookies[k] = v
        row = await anyio.to_thread.run_sync(svc.resolve, cookies)
        if row is None:
            return await self._json(secured, 401, "Not signed in")
        rule = svc.forward_rule(row, scope["method"], rest)
        if rule is None:
            return await self._json(secured, 404, "Not Found")
        if scope["method"] != "GET":
            sent = headers.get("x-bippic-csrf") or ""
            if not svc.origin_ok(headers) or not hmac.compare_digest(sent, svc.csrf_of(row)):
                return await self._json(secured, 403, "Reload the page and try again.")
        query = urllib.parse.parse_qsl(scope.get("query_string", b"").decode("latin-1"))
        query = urllib.parse.urlencode([(k, v) for k, v in query if k in rule[2]][:4])
        cred = svc.unseal(row["cred"])
        inner = [(k, v) for k, v in scope["headers"]
                 if k.lower() not in (b"cookie", b"authorization", b"x-api-key", b"x-bippic-csrf")]
        inner.append((b"x-api-key", cred.encode()))
        new = dict(scope, path=rest, raw_path=rest.encode(), query_string=query.encode(), headers=inner)
        await self.app(new, receive, secured)

    @staticmethod
    async def _json(send, status: int, detail: str):
        body = json.dumps({"detail": detail}).encode()
        await send({"type": "http.response.start", "status": status,
                    "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]})
        await send({"type": "http.response.body", "body": body})
