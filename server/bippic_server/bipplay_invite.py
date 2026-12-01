"""BipPlay (the family's video app) seen from this server: its invite pages and circle invites.

BipPlay's own server stays private (Tailscale + home Wi-Fi). This server is already the family's
public door (through the tunnel, /join* is open to people without an account), so it shows the
BipPlay invite page and hands out the BipPlay app, asking BipPlay's server about each invite over
the home server's private network with its own token (never the BipPlay app token). No BipPlay
invite is stored here: BipPlay decides, every time.

Circle invites (one QR code for photos and videos, owner 2026-12-01):
- The QR code is this server's photo invite page, /join/<photo code>. The BipPlay invite that goes
  with it has its own code, worked out from the photo code and the shared token
  (:func:`circle_code`), so neither server stores the other's secret code, and only the two servers
  (which hold the token) can link one to the other.
- Made in BipPic (admin, "Photos and videos"): this server asks BipPlay to create its invite with
  that code (``POST /invites/internal``, token, private network only).
- Made in BipPlay (parent, "Also invite to photos"): BipPlay creates its invite with the worked-out
  code and marks it ``photos``; the first time this server sees the photo code (page or join), it
  finds that BipPlay invite and makes the matching photo invite, which the family admin approves.
- Each half works and expires on its own: the page shows what is still valid.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import html
import urllib.parse
from datetime import datetime, timezone
from typing import Optional

import httpx
from fastapi import APIRouter, HTTPException
from fastapi.responses import HTMLResponse, StreamingResponse

PACKAGE = "app.bipplay"
HEADER = "X-BipPlay-Invite-Page"


def circle_code(token: str, photo_code: str) -> str:
    """The BipPlay invite code of a circle invite, from its photo code. BipPlay's server computes the
    same (bipplay_server.invites.circle_code); a test on each side checks the same example."""
    mac = hmac.new(token.encode(), b"bip-circle-videos:" + photo_code.encode(), hashlib.sha256).digest()
    return base64.urlsafe_b64encode(mac).decode().rstrip("=")[:32]


class Unreachable(Exception):
    """BipPlay's server can't be reached or can't answer right now (not: "this invite is not valid")."""


class BipPlay:
    """The private link to BipPlay's server (its internal address and the shared token)."""

    def __init__(self, base_url: str, token: str, client: Optional[httpx.Client] = None):
        self.base = base_url.rstrip("/")
        self.token = token
        self.http = client or httpx.Client(timeout=20)
        self.headers = {HEADER: token}

    def videos_code(self, photo_code: str) -> str:
        return circle_code(self.token, photo_code)

    def info(self, code: str) -> Optional[dict]:
        """What BipPlay says about one of its invites, or None when it is not valid (used, expired, unknown)."""
        if not code or len(code) > 64:
            return None
        try:
            resp = self.http.get(f"{self.base}/invites/page/{urllib.parse.quote(code, safe='')}", headers=self.headers)
        except httpx.HTTPError:
            raise Unreachable()
        if resp.status_code == 404:
            return None
        if resp.status_code != 200:
            raise Unreachable()
        return resp.json()

    def create(self, code: str, name: str, kind: str, age: Optional[int], by: str) -> dict:
        """Asks BipPlay to make the video half of a circle invite (with the code worked out here).
        Answers BipPlay's {"app_link", "expiresAt", ...}; raises Unreachable when it can't."""
        body = {"code": code, "name": name, "kind": kind, "by": by}
        if kind == "kid" and age:
            body["age"] = age
        try:
            resp = self.http.post(f"{self.base}/invites/internal", headers=self.headers, json=body)
        except httpx.HTTPError:
            raise Unreachable("BipPlay's home server can't be reached right now")
        if resp.status_code != 200:
            detail = ""
            try:
                detail = str(resp.json().get("detail") or "")
            except ValueError:
                pass
            raise Unreachable(detail or f"BipPlay's home server answered {resp.status_code}")
        return resp.json()

    def app_file(self, code: str) -> httpx.Response:
        """The BipPlay app (streamed) for a valid invite; the caller closes the response."""
        try:
            req = self.http.build_request("GET", f"{self.base}/invites/page/{urllib.parse.quote(code, safe='')}/app",
                                          headers=self.headers)
            return self.http.send(req, stream=True)
        except httpx.HTTPError:
            raise Unreachable()


def app_link(code: str, i: dict) -> str:
    """The link that opens BipPlay on this invite (bipplay://invite?...): BipPlay's own when it sends
    one, else built from the page answer (older BipPlay servers)."""
    link = i.get("app_link")
    if isinstance(link, str) and link.startswith("bipplay://invite?"):
        return link
    params = {"c": code, "s": i.get("server") or ""}
    if i.get("lan"):
        params["l"] = i["lan"]
    if i.get("kind") == "kid":   # the phone is a kid's phone from the start (kids mode, locked)
        params.update(k="kid", n=i.get("name") or "")
        if i.get("age"):
            params["a"] = str(i["age"])
    return "bipplay://invite?" + urllib.parse.urlencode(params, quote_via=urllib.parse.quote)


def open_link(code: str, i: dict) -> str:
    """The "Open BipPlay" button: an Android intent link (a browser can't open bipplay:// links itself)."""
    query = app_link(code, i).split("?", 1)[1]
    return f"intent://invite?{query}#Intent;scheme=bipplay;package={PACKAGE};end"


def videos_step(code: str, i: dict, step: int, first_name: str) -> str:
    """The BipPlay part of an invite page (its own page, or step 2 of a circle invite)."""
    kid = i.get("kind") == "kid"
    name = html.escape(first_name)
    n = f"{step}" if step else ""
    return f"""<h2>{n + " · " if n else ""}Videos: BipPlay</h2>
<p>The family's video app: no ads, and {"safe for kids" if kid else "made for the family"}.</p>
<a class="b d" href="/join/bipplay/{html.escape(code)}/BipPlay.apk">Download BipPlay</a>
<a class="b o" href="{html.escape(open_link(code, i))}">Already have BipPlay? Open it</a>
<ol><li>Open the downloaded file and allow installing it (Android asks once).</li>
<li>Come back to this page and tap <b>Open it</b>.</li></ol>
{"<p><b>Kids mode starts at once</b>: until the phone joins the family, " + name + " only sees the safe kids channels for their age.</p>" if kid else ""}
<p>BipPlay works right away, anywhere. It joins the family's home server by itself the first time this phone is on
the home Wi-Fi{" and opens on " + name + "'s profile" if first_name else ""}.</p>"""


def until(i: dict) -> str:
    return datetime.fromtimestamp(int(i.get("expiresAt") or 0), tz=timezone.utc).strftime("%d %b")


STYLE = """<style>body{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}
main{max-width:480px;margin:0 auto;padding:40px 22px}h1{font-size:30px;margin:0 0 8px}h2{font-size:20px;margin:28px 0 4px}
p,li{color:#9AA7B5}b{color:#E8EDF3}a.b{display:block;text-align:center;font-weight:600;padding:16px;border-radius:16px;
text-decoration:none;margin:14px 0}a.d{background:#FF4E45;color:#fff}a.o{background:#1C2430;color:#E8EDF3}
a.p{background:#8AB4FF;color:#0B0F14}ol{padding-left:20px}li{margin:8px 0}</style>"""


def bipplay_router(link: BipPlay | str, token: str = "", client: Optional[httpx.Client] = None) -> APIRouter:
    """[link]: the BipPlay link, or (older callers) its internal address with [token] and [client]."""
    bt = link if isinstance(link, BipPlay) else BipPlay(link, token, client)
    r = APIRouter()

    def info(code: str) -> dict:
        try:
            i = bt.info(code)
        except Unreachable:
            raise HTTPException(503, "BipPlay's home server can't be reached right now. Try again later.")
        if i is None:
            raise HTTPException(404, "This invite is used or expired. Ask for a new one.")
        return i

    @r.get("/join/bipplay/{code}", response_class=HTMLResponse)
    def page(code: str):
        i = info(code)
        first = i.get("name") or ""
        name, by = html.escape(first or "you"), html.escape(i.get("by") or "Your family")
        return HTMLResponse(f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Join BipPlay</title>
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex">{STYLE}</head>
<body><main><h1>Hi {name}</h1>
<p>{by} invites you to <b>BipPlay</b>.</p>
{videos_step(code, i, 0, first)}
<p>This invite works for one phone, until {until(i)}.</p></main></body></html>""",
                            headers={"Cache-Control": "no-store"})

    @r.get("/join/bipplay/{code}/BipPlay.apk")
    def app_file(code: str):
        info(code)
        try:
            resp = bt.app_file(code)
        except Unreachable:
            raise HTTPException(503, "BipPlay's home server can't be reached right now. Try again later.")
        if resp.status_code != 200:
            resp.close()
            raise HTTPException(503 if resp.status_code != 404 else 404, "The app isn't available right now. Ask the family admin.")

        def body():
            try:
                yield from resp.iter_bytes(64 * 1024)
            finally:
                resp.close()

        extra = {"Content-Disposition": 'attachment; filename="BipPlay.apk"'}
        if resp.headers.get("content-length"):
            extra["Content-Length"] = resp.headers["content-length"]
        return StreamingResponse(body(), media_type="application/vnd.android.package-archive", headers=extra)

    return r
