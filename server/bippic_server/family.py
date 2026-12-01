"""Family: invites by QR code, join requests, admin approval, roles (Admin / Adult / Kid).

Accounts live in Immich (photos) and Pocket ID (passkeys). This module creates them when the
admin approves, and hands the new person a one-time link to set up their passkey.

The BipPic app authenticates here with its own Immich API key: the server asks Immich who
that is (GET /api/users/me), so there is no extra password or token to manage.
"""
import hashlib
import html
import re
import secrets
import threading
import time
import urllib.parse
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

import httpx
from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from pydantic import BaseModel, Field

from .bipplay_invite import STYLE, BipPlay, Unreachable, videos_step
from .bipplay_invite import app_link as videos_app_link
from .db import Database, now
from .tvfeed import link_tv_device, tv_router

ROLES = ("admin", "adult", "kid")
UNREACHABLE = "BipPlay's home server can't be reached right now. Try again later."
INVITE_HOURS = 48
SETUP_LINK_SECONDS = 15 * 60


@dataclass
class FamilyConfig:
    immich_url: str                     # internal, e.g. http://immich_server:2283
    immich_admin_key: str               # Immich API key of an admin (server-side only)
    pocket_url: str                     # internal, e.g. http://pocket-id:1411
    pocket_api_key: str                 # Pocket ID admin API key (server-side only)
    pocket_public_url: str              # e.g. https://auth.example.org
    public_url: str                     # e.g. https://photos.example.org
    admin_email: str                    # this Immich account is the family admin
    apk_path: Optional[Path] = None     # the BipPic app to hand out with an invite
    tv_sync: bool = True                # index the family TV library in the background
    maps: Optional[object] = None       # maps.MapMaker: map images for the TVs (None = no maps)
    # "Home Wi-Fi only" servers (self-signed certificate): its SHA-256 fingerprint, 64 lowercase hex.
    # The app link of an invite then carries it so the phone pins exactly that certificate.
    tls_fingerprint: Optional[str] = None
    # The private link to BipPlay's server (bipplay_invite.py), for circle invites; None = photos only.
    videos: Optional[BipPlay] = None
    client: httpx.Client = field(default_factory=lambda: httpx.Client(timeout=20))


class InviteIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    role: str = Field(pattern="^(adult|kid)$")
    # "Photos and videos": also invites them to BipPlay in the same QR code (admin only).
    videos: bool = False
    # A kid's age, for BipPlay's kids mode (the safe channels for that age); not kept here.
    age: Optional[int] = Field(default=None, ge=3, le=17)


class JoinIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)
    email: str = Field(min_length=3, max_length=120, pattern=r"^[^@\s]+@[^@\s]+\.[^@\s]+$")


class PasswordIn(BaseModel):
    secret: str = Field(min_length=1, max_length=200)
    password: str = Field(min_length=10, max_length=200)


class TvStart(BaseModel):
    tv_name: str = Field(default="TV", min_length=1, max_length=40)


class TvLink(BaseModel):
    name: str = Field(default="", max_length=40)


class MemberUpdate(BaseModel):
    role: Optional[str] = Field(default=None, pattern="^(admin|adult|kid)$")


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def tls_fingerprint(raw: Optional[str]) -> Optional[str]:
    """"AB:CD:..." or "abcd..." -> 64 lowercase hex characters; None when empty. A wrong value is an
    error (better to refuse to start than to hand out links that pin the wrong certificate)."""
    fp = (raw or "").strip().replace(":", "").lower()
    if not fp:
        return None
    if not re.fullmatch(r"[0-9a-f]{64}", fp):
        raise ValueError("BIPPIC_TLS_FINGERPRINT must be the SHA-256 of the server certificate (64 hex characters)")
    return fp



def pin_applies(server: str) -> bool:
    """A certificate fingerprint only belongs on a link to a home IP address ("Home Wi-Fi only", the
    installer's own certificate). A name (Tailscale, a domain) has a real certificate: pinning the home
    one there would block the phone (owner, 2026-11-30: servers can have both kinds of access)."""
    import ipaddress
    host = urllib.parse.urlsplit(server if "://" in server else "https://" + server).hostname or ""
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


def qr_link(public_url: str, code: str, fingerprint: Optional[str] = None) -> str:
    """The one QR code for everyone: the invite page (a phone camera opens it: download, or "Open it"),
    with the certificate fingerprint in the fragment (#fp=..., never sent to the server by browsers)
    so BipPic's own scanner can pin a "Home Wi-Fi only" server."""
    return f"{public_url}/join/{code}" + (f"#fp={fingerprint}" if fingerprint and pin_applies(public_url) else "")


def app_link(public_url: str, code: str, fingerprint: Optional[str] = None) -> str:
    """The link that opens BipPic straight on "Join a circle" (family or public build):
    bippic://join?s=<server>&c=<invite code>[&fp=<certificate sha256>]."""
    link = f"bippic://join?s={urllib.parse.quote(public_url, safe='')}&c={urllib.parse.quote(code, safe='')}"
    return link + (f"&fp={fingerprint}" if fingerprint and pin_applies(public_url) else "")


def family_router(db: Database, cfg: FamilyConfig) -> APIRouter:
    r = APIRouter()
    who_cache: dict[str, tuple[float, dict]] = {}
    join_hits: dict[str, list[float]] = {}
    lock = threading.Lock()

    def limit(key: str) -> None:
        """At most 10 tries an hour per caller (and per kind of request)."""
        with lock:
            hits = [t for t in join_hits.get(key, []) if time.monotonic() - t < 3600]
            if len(hits) >= 10:
                raise HTTPException(429, "Too many tries, wait an hour")
            join_hits[key] = hits + [time.monotonic()]

    # ----- upstream calls -----

    def immich(method: str, path: str, key: Optional[str] = None, **kw) -> httpx.Response:
        resp = cfg.client.request(method, cfg.immich_url + path, headers={"x-api-key": key or cfg.immich_admin_key}, **kw)
        return resp

    def pocket(method: str, path: str, **kw) -> httpx.Response:
        resp = cfg.client.request(method, cfg.pocket_url + path, headers={"X-API-Key": cfg.pocket_api_key}, **kw)
        if resp.status_code >= 400:
            raise HTTPException(502, f"passkey service: HTTP {resp.status_code}")
        return resp

    # ----- who is calling (the app's own Immich key) -----

    def member(x_api_key: Optional[str] = Header(None)) -> dict:
        if not x_api_key:
            raise HTTPException(401, "missing key")
        k = _h(x_api_key)
        hit = who_cache.get(k)
        if hit and time.monotonic() - hit[0] < 60:
            me = hit[1]
        else:
            resp = immich("GET", "/api/users/me", key=x_api_key)
            if resp.status_code != 200:
                raise HTTPException(401, "not a family account")
            me = resp.json()
            who_cache[k] = (time.monotonic(), me)
        with db.tx() as c:
            row = c.execute("SELECT * FROM members WHERE immich_id = ?", (me["id"],)).fetchone()
            if row is None:
                role = "admin" if me.get("email", "").lower() == cfg.admin_email.lower() else "adult"
                c.execute("INSERT INTO members (immich_id, email, name, role, status, created_at) VALUES (?,?,?,?,?,?)",
                          (me["id"], me.get("email", ""), me.get("name", ""), role, "active", now()))
                row = c.execute("SELECT * FROM members WHERE immich_id = ?", (me["id"],)).fetchone()
        if row["status"] != "active":
            raise HTTPException(403, "this account was removed")
        return dict(row)

    def admin(m: dict = Depends(member)) -> dict:
        if m["role"] != "admin":
            raise HTTPException(403, "only the family admin can do this")
        return m

    def public_member(row) -> dict:
        return {"id": row["immich_id"], "name": row["name"], "email": row["email"], "role": row["role"],
                "status": row["status"], "since": row["created_at"]}

    # ----- creating accounts -----

    def immich_user_by_email(email: str) -> Optional[dict]:
        """An existing photo account with this email (people who used Immich before BipPic)."""
        resp = immich("GET", "/api/admin/users")
        if resp.status_code != 200:
            raise HTTPException(502, f"photo server: HTTP {resp.status_code}")
        return next((u for u in resp.json() if (u.get("email") or "").strip().lower() == email), None)

    def pocket_user_by_email(email: str) -> Optional[dict]:
        data = pocket("GET", "/api/users", params={"search": email}).json()
        users = data.get("data", []) if isinstance(data, dict) else data
        return next((u for u in users if (u.get("email") or "").strip().lower() == email), None)

    def provision(c, req) -> None:
        """Creates (or links, when the person already has one: owner, 2026-11-25) the Immich account
        and the Pocket ID user for an approved request."""
        email = req["email"].strip().lower()
        existing = immich_user_by_email(email)
        if existing is not None:
            immich_id = existing["id"]
            c.execute("UPDATE join_requests SET linked_existing = 1 WHERE id = ?", (req["id"],))
        else:
            resp = immich("POST", "/api/admin/users", json={
                "email": email, "name": req["name"], "password": secrets.token_urlsafe(32),
                "shouldChangePassword": False, "notify": False})
            if resp.status_code >= 400:
                raise HTTPException(502, f"photo server: HTTP {resp.status_code}")
            immich_id = resp.json()["id"]
        pocket_user = pocket_user_by_email(email)
        if pocket_user is None:
            username = re.sub(r"[^a-z0-9_.-]", "", email.split("@")[0])[:40] or "member"
            pocket_user = pocket("POST", "/api/users", json={
                "username": f"{username}-{secrets.token_hex(2)}", "email": email, "emailVerified": True,
                "firstName": req["name"], "displayName": req["name"], "isAdmin": False}).json()
        # A person removed earlier and invited again: their row comes back.
        c.execute("INSERT INTO members (immich_id, email, name, role, pocket_id, status, created_at) VALUES (?,?,?,?,?,?,?) "
                  "ON CONFLICT(immich_id) DO UPDATE SET email = excluded.email, name = excluded.name, role = excluded.role, "
                  "pocket_id = excluded.pocket_id, status = 'active'",
                  (immich_id, email, req["name"], req["role"], pocket_user["id"], "active", now()))
        c.execute("UPDATE join_requests SET status = 'approved', immich_id = ?, pocket_id = ?, decided_at = ? WHERE id = ?",
                  (immich_id, pocket_user["id"], now(), req["id"]))

    # ----- invites (any member except kids; admin's are approved in advance) -----

    @r.post("/family/invites")
    def create_invite(body: InviteIn, m: dict = Depends(member)):
        if m["role"] == "kid":
            raise HTTPException(403, "kids can't invite")
        if body.videos and m["role"] != "admin":
            raise HTTPException(403, "only the family admin can invite to videos too")
        if body.videos and cfg.videos is None:
            raise HTTPException(409, "BipPlay isn't linked to this server: invite to photos only")
        code = secrets.token_urlsafe(18)
        approved = 1 if m["role"] == "admin" else 0
        expires = now() + INVITE_HOURS * 3600
        videos, problem = None, None
        if body.videos:
            # The video half first, with the code worked out from this one (nothing secret stored here).
            # BipPlay down: the invite is still made, for photos only, and the app says why.
            try:
                videos = cfg.videos.create(cfg.videos.videos_code(code), body.name.strip(), body.role,
                                           body.age, m["name"] or "Your family")
            except Unreachable as e:
                problem = f"Photos only: {e or 'BipPlay is not reachable right now'}. Try again later for videos."
        with db.tx() as c:
            c.execute("INSERT INTO invites (code_hash, inviter_id, name, role, approved, expires_at, used, created_at, videos) "
                      "VALUES (?,?,?,?,?,?,0,?,?)", (_h(code), m["immich_id"], body.name.strip(), body.role, approved, expires,
                                                     now(), 1 if videos else 0))
        out = {"url": f"{cfg.public_url}/join/{code}", "app_link": app_link(cfg.public_url, code, cfg.tls_fingerprint),
               "qr_link": qr_link(cfg.public_url, code, cfg.tls_fingerprint),
               "approved": bool(approved), "expires_at": expires, "videos": videos is not None}
        if videos is not None:
            out["videos_link"] = videos.get("app_link")      # BipPlay's own link (only for the admin's phone)
        if problem:
            out["videos_problem"] = problem
        return out

    def adopt(code: str):
        """A circle invite made in BipPlay ("Also invite to photos"): the first time its photo code is
        seen, BipPlay's server confirms its video half (worked-out code, marked "photos") and the photo
        half is made here, waiting for the admin's approval (never approved in advance: a BipPlay parent
        is not the photo admin). Its 2 days start now, never past the BipPlay invite. None = not one."""
        if cfg.videos is None or not code or len(code) > 64:
            return None
        try:
            i = cfg.videos.info(cfg.videos.videos_code(code))
        except Unreachable:
            return None
        if not i or not i.get("photos"):
            return None
        name = str(i.get("name") or "").strip()[:40] or "Someone"
        role = "kid" if i.get("kind") == "kid" else "adult"
        expires = min(now() + INVITE_HOURS * 3600, int(i.get("expiresAt") or 0))
        with db.tx() as c:
            c.execute("INSERT OR IGNORE INTO invites (code_hash, inviter_id, name, role, approved, expires_at, used, created_at, "
                      "videos) VALUES (?,?,?,?,0,?,0,?,1)", (_h(code), "bipplay", name, role, expires, now()))
            return c.execute("SELECT * FROM invites WHERE code_hash = ?", (_h(code),)).fetchone()

    def find_invite(code: str):
        """The invite row for a code (made here, or adopted from BipPlay), valid or not; None if unknown."""
        if not code or len(code) > 64:
            return None
        with db.tx() as c:
            inv = c.execute("SELECT * FROM invites WHERE code_hash = ?", (_h(code),)).fetchone()
        return inv if inv is not None else adopt(code)

    def photos_valid(inv) -> bool:
        return inv is not None and not inv["used"] and inv["expires_at"] >= now()

    def videos_info(inv, code: str) -> tuple[Optional[dict], Optional[str]]:
        """A circle invite's video half: (BipPlay's answer, None) while valid, else (None, why)."""
        if inv is None or not inv["videos"] or cfg.videos is None:
            return None, None
        try:
            i = cfg.videos.info(cfg.videos.videos_code(code))
        except Unreachable:
            return None, UNREACHABLE
        return (i, None) if i else (None, "The video part of this invite is used or expired. Ask for a new one.")

    def live_invite(c, code: str):
        inv = c.execute("SELECT * FROM invites WHERE code_hash = ?", (_h(code),)).fetchone()
        if inv is None or inv["used"] or inv["expires_at"] < now():
            raise HTTPException(404, "This invite is not valid any more. Ask for a new one.")
        return inv

    # ----- the join page (public, opened by scanning the QR code) -----

    @r.get("/join/{code}", response_class=HTMLResponse)
    def join_page(code: str):
        inv = find_invite(code)
        if inv is not None and inv["videos"]:
            return circle_page(code, inv)
        with db.tx() as c:
            inv = live_invite(c, code)
            inviter = c.execute("SELECT name FROM members WHERE immich_id = ?", (inv["inviter_id"],)).fetchone()
        who = html.escape(inviter["name"] if inviter else "Your family")
        name = html.escape(inv["name"])
        open_app = html.escape(app_link(cfg.public_url, code, cfg.tls_fingerprint))
        return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Join BipPic</title>
<style>body{{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}}
main{{max-width:480px;margin:0 auto;padding:40px 22px}}h1{{font-size:30px;margin:0 0 8px}}
p{{color:#9AA7B5}}a.b{{display:block;text-align:center;background:#8AB4FF;color:#0B0F14;font-weight:600;
padding:16px;border-radius:16px;text-decoration:none;margin:24px 0}}
a.o{{background:none;color:#8AB4FF;border:1px solid #8AB4FF;margin-top:-8px}}ol{{padding-left:20px}}li{{margin:8px 0}}</style></head>
<body><main><h1>Hi {name}</h1><p>{who} invites you to the family photos, kept on the family's own server.</p>
<a class="b" href="/join/{html.escape(code)}/BipPic.apk">Download BipPic</a>
<a class="b o" href="{open_app}">Already have BipPic? Open it</a>
<ol><li>Open the downloaded file and allow installing it (Android asks once).</li>
<li>Open BipPic, tap <b>Join with an invite</b> and scan the same QR code again.</li>
<li>Create your profile and your passkey (your fingerprint or face, no password).</li></ol>
<p>This link works once and expires in 2 days.</p></main></body></html>"""

    def circle_page(code: str, inv) -> HTMLResponse:
        """Photos and videos in one invite: step 1 BipPic, step 2 BipPlay, each shown while it is
        still valid (they are used and expire on their own). Nothing at all when neither is."""
        photos = photos_valid(inv)
        vinfo, problem = videos_info(inv, code)
        if not photos and vinfo is None:
            if problem == UNREACHABLE:
                raise HTTPException(503, problem)
            raise HTTPException(404, "This invite is not valid any more. Ask for a new one.")
        inviter = db.r.execute("SELECT name FROM members WHERE immich_id = ?", (inv["inviter_id"],)).fetchone()
        who = html.escape(inviter["name"] if inviter else (vinfo or {}).get("by") or "Your family")
        name = html.escape(inv["name"])
        if photos:
            open_app = html.escape(app_link(cfg.public_url, code, cfg.tls_fingerprint))
            step1 = f"""<h2>1 · Photos: BipPic</h2><p>The family photos, kept on the family's own server.</p>
<a class="b p" href="/join/{html.escape(code)}/BipPic.apk">Download BipPic</a>
<a class="b o" href="{open_app}">Already have BipPic? Open it</a>
<ol><li>Open the downloaded file and allow installing it (Android asks once).</li>
<li>Open BipPic, tap <b>Join with an invite</b> and scan the same QR code again.</li>
<li>Create your profile and your passkey (your fingerprint or face, no password).</li></ol>"""
        else:
            step1 = """<h2>1 · Photos: BipPic</h2><p>This part of the invite is already used or expired. Joined already?
Sign in to BipPic. Otherwise ask for a new invite.</p>"""
        if vinfo is not None:
            step2 = videos_step(cfg.videos.videos_code(code), vinfo, 2, inv["name"])
        else:
            step2 = f"<h2>2 · Videos: BipPlay</h2><p>{html.escape(problem or '')}</p>"
        return HTMLResponse(f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Join the family</title>
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex">{STYLE}</head>
<body><main><h1>Hi {name}</h1><p>{who} invites you to the family's photos and videos, two apps on the family's own server.</p>
{step1}
{step2}
<p>Each part works once, for one phone. Photos: 2 days; videos: 7 days.</p></main></body></html>""",
                            headers={"Cache-Control": "no-store"})

    @r.get("/join/{code}/videos")
    def join_videos(code: str, request: Request):
        """BipPlay's scanner, given this page's QR code: the BipPlay link of a circle invite (only while
        its video half is valid; 404 for anything else, so a guess learns nothing)."""
        limit("videos:" + (request.client.host if request.client else "?"))
        inv = find_invite(code)
        vinfo, problem = videos_info(inv, code)
        if vinfo is None:
            if problem == UNREACHABLE:
                raise HTTPException(503, problem)
            raise HTTPException(404, "This invite has no video part, or it is used or expired.")
        return JSONResponse({"app_link": videos_app_link(cfg.videos.videos_code(code), vinfo)},
                            headers={"Cache-Control": "no-store"})

    @r.get("/join/{code}/BipPic.apk")
    def join_apk(code: str):
        with db.tx() as c:
            live_invite(c, code)
        if not cfg.apk_path or not cfg.apk_path.exists():
            raise HTTPException(503, "The app file isn't on the server yet. Ask the family admin.")
        return FileResponse(cfg.apk_path, media_type="application/vnd.android.package-archive", filename="BipPic.apk")

    @r.post("/join/{code}")
    def join(code: str, body: JoinIn, request: Request):
        limit(request.client.host if request.client else "?")
        email = body.email.strip().lower()
        secret = secrets.token_urlsafe(24)
        circle = find_invite(code)            # also makes the photo half of a circle invite made in BipPlay
        with db.tx() as c:
            inv = live_invite(c, code)
            if c.execute("SELECT 1 FROM members WHERE email = ?", (email,)).fetchone():
                # Often a child given a parent's email: say how to make it their own (+name).
                raise HTTPException(409, "This email is already in the family. Sign in instead. For a child, use a "
                                         "parent's email with +name added, like parent+sam@example.org.")
            c.execute("UPDATE invites SET used = 1 WHERE id = ?", (inv["id"],))
            rid = c.execute("INSERT INTO join_requests (invite_id, name, email, role, status, poll_hash, created_at) "
                            "VALUES (?,?,?,?,?,?,?)", (inv["id"], body.name.strip(), email, inv["role"], "pending",
                                                       _h(secret), now())).lastrowid
            req = c.execute("SELECT * FROM join_requests WHERE id = ?", (rid,)).fetchone()
            # Someone who already has a photo account (same email) always waits for the admin, even
            # with an approved invite: a link must never hand an existing account to whoever types
            # its email.
            approved = bool(inv["approved"]) and immich_user_by_email(email) is None
            if approved:
                provision(c, req)
        out = {"request_id": rid, "secret": secret, "status": "approved" if approved else "pending"}
        vinfo, _ = videos_info(circle, code)
        if vinfo is not None:
            # A circle invite: the app offers "Also join videos in BipPlay" with this link.
            out["videos_link"] = videos_app_link(cfg.videos.videos_code(code), vinfo)
        return out

    @r.get("/join/requests/{rid}")
    def join_status(rid: int, secret: str):
        with db.tx() as c:
            req = c.execute("SELECT * FROM join_requests WHERE id = ?", (rid,)).fetchone()
            if req is None or req["poll_hash"] != _h(secret):
                raise HTTPException(404, "unknown request")
            out = {"status": req["status"], "name": req["name"], "email": req["email"]}
            if req["status"] == "approved" and not req["setup_done"]:
                # A fresh one-time link to create the passkey (Pocket ID keeps it 15 minutes).
                token = pocket("POST", f"/api/users/{req['pocket_id']}/one-time-access-token",
                               json={"ttl": SETUP_LINK_SECONDS}).json()["token"]
                out["setup_url"] = f"{cfg.pocket_public_url}/lc/{token}"
        return out

    @r.post("/join/requests/{rid}/password")
    def join_password(rid: int, body: PasswordIn, request: Request):
        """"Home Wi-Fi only" circles (no passkeys there): the approved person chooses their password,
        once, within 2 days of the approval. Only for a photo account BipPic made for them: an account
        that existed before keeps its own password (a join request must never take one over)."""
        limit("pw:" + (request.client.host if request.client else "?"))
        with db.tx() as c:
            req = c.execute("SELECT * FROM join_requests WHERE id = ?", (rid,)).fetchone()
            if req is None or req["poll_hash"] != _h(body.secret):
                raise HTTPException(404, "unknown request")
            if req["status"] != "approved":
                raise HTTPException(409, "Not approved (yet)")
            if req["setup_done"]:
                raise HTTPException(409, "Your sign-in is already set up. Sign in, or ask the admin to reset it.")
            if req["linked_existing"]:
                raise HTTPException(409, "You already had an account here: sign in with its own password.")
            if (req["decided_at"] or 0) + INVITE_HOURS * 3600 < now():
                raise HTTPException(410, "Too late to choose a password here. Ask the admin for a new invite.")
            resp = immich("PUT", f"/api/admin/users/{req['immich_id']}",
                          json={"password": body.password, "shouldChangePassword": False})
            if resp.status_code == 403:
                raise HTTPException(503, "The family admin must add the permission adminUser.update to BipPic's "
                                         "Immich API key (Immich: Account Settings > API Keys).")
            if resp.status_code >= 400:
                raise HTTPException(502, f"photo server: HTTP {resp.status_code}")
            c.execute("UPDATE join_requests SET setup_done = 1 WHERE id = ?", (rid,))
        return {"ok": True, "email": req["email"]}

    @r.post("/join/requests/{rid}/done")
    def join_done(rid: int, secret: str):
        with db.tx() as c:
            req = c.execute("SELECT * FROM join_requests WHERE id = ?", (rid,)).fetchone()
            if req is None or req["poll_hash"] != _h(secret):
                raise HTTPException(404, "unknown request")
            c.execute("UPDATE join_requests SET setup_done = 1 WHERE id = ?", (rid,))
        return {"ok": True}

    # ----- app updates for family members (signed in) -----

    @r.get("/family/app")
    def app_version(m: dict = Depends(member)):
        """The newest BipPic on the server: {"versionCode", "versionName"} (written next to the APK)."""
        info = cfg.apk_path.with_name("version.json") if cfg.apk_path else None
        if not info or not info.exists() or not cfg.apk_path.exists():
            raise HTTPException(404, "no app on the server yet")
        import json as _json
        v = _json.loads(info.read_text(encoding="utf-8"))
        return {"versionCode": int(v["versionCode"]), "versionName": str(v.get("versionName", ""))}

    @r.get("/family/app/BipPic.apk")
    def app_download(m: dict = Depends(member)):
        if not cfg.apk_path or not cfg.apk_path.exists():
            raise HTTPException(404, "no app on the server yet")
        return FileResponse(cfg.apk_path, media_type="application/vnd.android.package-archive", filename="BipPic.apk")

    # ----- linking a TV: the TV shows a code, a signed-in phone hands it a read-only key -----

    TV_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    @r.post("/family/tv-pair")
    def tv_pair_start(body: TvStart, request: Request):
        ip = request.client.host if request.client else "?"
        with lock:
            hits = [t for t in join_hits.get("tv:" + ip, []) if time.monotonic() - t < 3600]
            if len(hits) >= 30:
                raise HTTPException(429, "Too many tries, wait an hour")
            join_hits["tv:" + ip] = hits + [time.monotonic()]
        code = "".join(secrets.choice(TV_CODE_ALPHABET) for _ in range(8))
        secret = secrets.token_urlsafe(24)
        expires = now() + 15 * 60
        with db.tx() as c:
            c.execute("DELETE FROM tv_pairs WHERE expires_at < ?", (now(),))
            c.execute("INSERT INTO tv_pairs (code_hash, secret_hash, tv_name, expires_at) VALUES (?,?,?,?)",
                      (_h(code), _h(secret), body.tv_name.strip(), expires))
        return {"code": code, "secret": secret, "expires_at": expires}

    @r.post("/family/tv/{code}")
    def tv_link(code: str, body: TvLink, m: dict = Depends(member)):
        code = code.strip().upper().replace("-", "").replace(" ", "")
        with db.tx() as c:
            row = c.execute("SELECT * FROM tv_pairs WHERE code_hash = ? AND expires_at >= ?", (_h(code), now())).fetchone()
            if row is None or row["api_key"]:
                raise HTTPException(404, "This TV code is not valid any more. Show a new one on the TV.")
            tv = body.name.strip() or row["tv_name"]
        token = link_tv_device(db, tv, m["immich_id"])
        with db.tx() as c:
            c.execute("UPDATE tv_pairs SET api_key = ?, name = ?, user_id = ?, role = ? WHERE code_hash = ?",
                      (token, tv, m["immich_id"], m["role"], _h(code)))
        return {"ok": True, "tv": tv}

    @r.get("/family/tv-pair/{code}")
    def tv_pair_status(code: str, secret: str):
        with db.tx() as c:
            row = c.execute("SELECT * FROM tv_pairs WHERE code_hash = ?", (_h(code),)).fetchone()
            if row is None or row["secret_hash"] != _h(secret):
                raise HTTPException(404, "unknown code")
            if not row["api_key"]:
                return {"status": "waiting" if row["expires_at"] >= now() else "expired"}
            # Handed over once, then forgotten by the server.
            c.execute("DELETE FROM tv_pairs WHERE code_hash = ?", (_h(code),))
            return {"status": "linked", "token": row["api_key"], "name": row["name"]}

    # ----- the family, for everyone; requests and changes, for the admin -----

    @r.get("/family/me")
    def me(m: dict = Depends(member)):
        # can_invite_videos: the admin's invite can offer "Photos and videos" (BipPlay is linked).
        return public_member(m) | {"can_invite_videos": m["role"] == "admin" and cfg.videos is not None}

    @r.get("/family/members")
    def members(m: dict = Depends(member)):
        rows = db.r.execute("SELECT * FROM members WHERE status = 'active' ORDER BY created_at").fetchall()
        return [public_member(x) for x in rows]

    @r.get("/family/requests")
    def requests_(a: dict = Depends(admin)):
        rows = db.r.execute(
            "SELECT j.*, m.name AS inviter FROM join_requests j JOIN invites i ON i.id = j.invite_id "
            "LEFT JOIN members m ON m.immich_id = i.inviter_id WHERE j.status = 'pending' ORDER BY j.created_at").fetchall()
        known = {(u.get("email") or "").strip().lower() for u in immich("GET", "/api/admin/users").json()} if rows else set()
        # existing_account: this person already has photos here; approving links that account.
        return [{"id": x["id"], "name": x["name"], "email": x["email"], "role": x["role"], "invited_by": x["inviter"],
                 "at": x["created_at"], "existing_account": x["email"].strip().lower() in known} for x in rows]

    @r.post("/family/requests/{rid}/approve")
    def approve(rid: int, a: dict = Depends(admin)):
        with db.tx() as c:
            req = c.execute("SELECT * FROM join_requests WHERE id = ? AND status = 'pending'", (rid,)).fetchone()
            if req is None:
                raise HTTPException(404, "no such request")
            provision(c, req)
            c.execute("UPDATE join_requests SET decided_by = ? WHERE id = ?", (a["immich_id"], rid))
        return {"ok": True}

    @r.post("/family/requests/{rid}/refuse")
    def refuse(rid: int, a: dict = Depends(admin)):
        with db.tx() as c:
            n = c.execute("UPDATE join_requests SET status = 'refused', decided_by = ?, decided_at = ? "
                          "WHERE id = ? AND status = 'pending'", (a["immich_id"], now(), rid)).rowcount
        if n == 0:
            raise HTTPException(404, "no such request")
        return {"ok": True}

    @r.put("/family/members/{immich_id}")
    def update_member(immich_id: str, body: MemberUpdate, a: dict = Depends(admin)):
        with db.tx() as c:
            row = c.execute("SELECT * FROM members WHERE immich_id = ? AND status = 'active'", (immich_id,)).fetchone()
            if row is None:
                raise HTTPException(404, "no such member")
            if body.role and immich_id == a["immich_id"] and body.role != "admin":
                raise HTTPException(409, "the admin can't remove their own admin role")
            if body.role:
                c.execute("UPDATE members SET role = ? WHERE immich_id = ?", (body.role, immich_id))
        return {"ok": True}

    @r.delete("/family/members/{immich_id}")
    def remove_member(immich_id: str, a: dict = Depends(admin)):
        """Blocks new sign-ins (Pocket ID) and moves the Immich account to deletion (Immich keeps
        it 7 days, an admin can restore it there)."""
        if immich_id == a["immich_id"]:
            raise HTTPException(409, "the admin can't remove themselves")
        with db.tx() as c:
            row = c.execute("SELECT * FROM members WHERE immich_id = ? AND status = 'active'", (immich_id,)).fetchone()
            if row is None:
                raise HTTPException(404, "no such member")
            if row["pocket_id"]:
                u = pocket("GET", f"/api/users/{row['pocket_id']}").json()
                u["disabled"] = True
                pocket("PUT", f"/api/users/{row['pocket_id']}", json={k: u.get(k) for k in (
                    "username", "email", "emailVerified", "firstName", "lastName", "displayName", "isAdmin", "locale", "disabled")})
            resp = immich("DELETE", f"/api/admin/users/{immich_id}", json={"force": False})
            if resp.status_code >= 400:
                raise HTTPException(502, f"photo server: HTTP {resp.status_code}")
            c.execute("UPDATE members SET status = 'removed' WHERE immich_id = ?", (immich_id,))
            who_cache.clear()
        return {"ok": True}

    tv_routes, tv_service = tv_router(db, cfg, member, admin)
    r.include_router(tv_routes)
    if cfg.tv_sync:
        tv_service.start()
    r.tv_service = tv_service       # for tests and maintenance
    return r
