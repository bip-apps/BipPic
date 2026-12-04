"""The web viewer (web.py): passkey sign-in with this server as the client, safe cookies, CSRF, the member's own
Immich permissions (adult / kid / friend), pictures only through allowed paths, "Sign out all", and no Immich
address or key in anything the browser gets."""
import base64
import hashlib
import json
import re
import secrets
import time
import urllib.parse
import uuid
from html.parser import HTMLParser

import httpx
import pytest
from fastapi.routing import APIRoute
from fastapi.testclient import TestClient

from bippic_server import web as web_mod
from bippic_server.db import now
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app
from test_digest import add, in_week
from test_friends import ADMIN, ADULT, ADULT2, KID, FakeImmich, code_of, h

PUBLIC = "https://photos.example.org"
IMMICH = "http://immich-internal:2283"
CODES = {"CODE-ADMIN": ADMIN, "CODE-ADULT": ADULT, "CODE-ADULT2": ADULT2, "CODE-KID": KID}
PASSWORDS = {"bo@example.org": ("right password!", ADULT)}


class WebImmich(FakeImmich):
    """Immich + Pocket ID as the web viewer meets them: OAuth (PKCE), sessions, API keys, timeline, albums, memories."""

    def __init__(self):
        super().__init__()
        self.challenges = {}                 # state -> S256 challenge
        self.sessions = {}                   # bearer -> app key of that user
        self.web_keys = {}                   # key id -> (secret, permissions)
        self.logged_out = []
        self.authorize_to = "https://auth.example.org/authorize"
        self.album_meta = {}                 # album id -> {"owner": app key, "with": [app keys], "name"}
        self.admin_users = [{"id": u["id"], "email": u["email"]} for u in self.users.values()]
        self.pocket_users = []

    def user_of(self, request):
        key = request.headers.get("x-api-key")
        if key in self.users:
            return key
        auth = request.headers.get("authorization", "")
        return self.sessions.get(auth[7:]) if auth.startswith("Bearer ") else None

    def add_album(self, owner, shared_with=(), n=2, name="Summer"):
        aid = str(uuid.uuid4())
        self.album_meta[aid] = {"owner": owner, "with": list(shared_with), "name": name}
        for _ in range(n):
            self.add(owner=self.users[owner]["id"], album=aid)
        return aid

    def can_see(self, key, asset_id):
        a = self.assets.get(asset_id)
        if a is None or key not in self.users:
            return False
        me = self.users[key]["id"]
        if a["ownerId"] == me:
            return True
        return any(asset_id in self.albums.get(al, []) and (self.users[m["owner"]]["id"] == me or
                   any(self.users[w]["id"] == me for w in m["with"])) for al, m in self.album_meta.items())

    def handler(self, request: httpx.Request) -> httpx.Response:
        path, host = request.url.path, request.url.host
        self.paths.append(str(request.url))
        if host == "pocket":
            if path == "/api/users" and request.method == "GET":
                return httpx.Response(200, json={"data": self.pocket_users})
            if path == "/api/users" and request.method == "POST":
                u = json.loads(request.content) | {"id": "p-" + secrets.token_hex(3)}
                self.pocket_users.append(u)
                return httpx.Response(200, json=u)
            if path.endswith("/one-time-access-token"):
                return httpx.Response(200, json={"token": "one-time"})
            return httpx.Response(404)
        if path == "/api/oauth/authorize":
            b = json.loads(request.content)
            assert b["redirectUri"] == PUBLIC + "/web/auth/callback"
            self.challenges[b["state"]] = b["codeChallenge"]
            return httpx.Response(200, json={"url": f"{self.authorize_to}?state={b['state']}"})
        if path == "/api/oauth/callback":
            b = json.loads(request.content)
            q = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(b["url"]).query))
            assert b["url"].startswith(PUBLIC + "/web/auth/callback?") and q["state"] == b["state"]
            want = self.challenges.pop(b["state"])
            got = base64.urlsafe_b64encode(hashlib.sha256(b["codeVerifier"].encode()).digest()).rstrip(b"=").decode()
            if got != want or q.get("code") not in CODES:
                return httpx.Response(400, json={"message": "bad"})
            return self.session_for(CODES[q["code"]])
        if path == "/api/auth/login":
            b = json.loads(request.content)
            pw = PASSWORDS.get(b["email"])
            return self.session_for(pw[1]) if pw and pw[0] == b["password"] else httpx.Response(401)
        if path == "/api/auth/logout":
            token = request.headers.get("authorization", "")[7:]
            self.sessions.pop(token, None)
            self.logged_out.append(token)
            return httpx.Response(200, json={"successful": True})
        if path == "/api/admin/users":
            if request.method == "GET":
                return httpx.Response(200, json=self.admin_users)
            b = json.loads(request.content)
            u = {"id": "u-" + secrets.token_hex(4), "email": b["email"], "name": b["name"]}
            self.admin_users.append(u)
            return httpx.Response(201, json=u)
        if path == "/api/api-keys" and request.method == "POST":
            owner = self.user_of(request)
            if owner is None or request.headers.get("x-api-key"):
                return httpx.Response(401)
            b = json.loads(request.content)
            secret, kid = "webkey-" + secrets.token_hex(12), str(uuid.uuid4())
            self.users[secret] = self.users[owner]
            self.web_keys[kid] = (secret, b["permissions"])
            return httpx.Response(201, json={"secret": secret, "apiKey": {"id": kid, "name": b["name"]}})
        m = re.fullmatch(r"/api/api-keys/([0-9a-f-]{36})", path)
        if m and request.method == "DELETE":
            key = request.headers.get("x-api-key")
            entry = self.web_keys.get(m.group(1))
            if entry is None or entry[0] != key or "apiKey.delete" not in entry[1]:
                return httpx.Response(403)
            self.web_keys.pop(m.group(1))
            self.users.pop(key, None)
            return httpx.Response(204)
        key = self.user_of(request)
        if path == "/api/users/me":
            return httpx.Response(200, json=self.users[key]) if key else httpx.Response(401)
        if key is None:
            return httpx.Response(401)
        me = self.users[key]["id"]
        q = dict(urllib.parse.parse_qsl(request.url.query.decode() if isinstance(request.url.query, bytes) else request.url.query))
        if path == "/api/timeline/buckets":
            ids = self.timeline_ids(key, q)
            if ids is None:
                return httpx.Response(400)
            return httpx.Response(200, json=[{"timeBucket": "2024-05-01", "count": len(ids)}] if ids else [])
        if path == "/api/timeline/bucket":
            ids = self.timeline_ids(key, q)
            if ids is None:
                return httpx.Response(400)
            return httpx.Response(200, json={
                "id": ids, "fileCreatedAt": ["2024-05-06T07:08:09.000Z"] * len(ids),
                "isImage": [self.assets[i]["type"] == "IMAGE" for i in ids], "ratio": [1.5] * len(ids),
                "city": ["Lyon"] * len(ids), "country": ["France"] * len(ids), "isTrashed": [False] * len(ids),
                "ownerId": [self.assets[i]["ownerId"] for i in ids]})
        if path == "/api/albums":
            return httpx.Response(200, json=[self.album_json(a) for a in self.album_meta if self.album_visible(key, a)])
        m = re.fullmatch(r"/api/albums/([0-9a-f-]{36})", path)
        if m:
            if not self.album_visible(key, m.group(1)):
                return httpx.Response(400)
            return httpx.Response(200, json=self.album_json(m.group(1)))
        if path == "/api/memories":
            mine = [self.assets[i] for i in self.assets if self.assets[i]["ownerId"] == me][:3]
            return httpx.Response(200, json=[{"data": {"year": 2020}, "assets": mine}] if mine else [])
        m = re.fullmatch(r"/api/assets/([0-9a-f-]{36})(/.*)?", path)
        if m:
            if not self.can_see(key, m.group(1)):
                return httpx.Response(400, json={"message": "no access"})
            rest = m.group(2)
            if rest is None:
                return httpx.Response(200, json=self.assets[m.group(1)] | {"originalFileName": "IMG 0001.HEIC"})
            if rest == "/thumbnail":
                return httpx.Response(200, content=b"\xff\xd8thumb", headers={"content-type": "image/jpeg"})
            if rest == "/original":
                if not self.may(key, "asset.download"):
                    return httpx.Response(403)
                return httpx.Response(200, content=self.original, headers={"content-type": "image/jpeg"})
            if rest == "/video/playback":
                if request.headers.get("range"):
                    return httpx.Response(206, content=b"vid", headers={"content-type": "video/mp4", "content-range": "bytes 0-2/10"})
                return httpx.Response(200, content=b"videobytes", headers={"content-type": "video/mp4"})
        return super().handler(request)

    def may(self, key, permission):
        entry = next((p for s, p in self.web_keys.values() if s == key), None)
        return entry is None or permission in entry

    def session_for(self, app_key):
        token = "sess-" + secrets.token_hex(8)
        self.sessions[token] = app_key
        u = self.users[app_key]
        return httpx.Response(201, json={"accessToken": token, "userId": u["id"], "userEmail": u["email"], "name": u["name"]})

    def album_visible(self, key, album):
        m = self.album_meta.get(album)
        me = self.users[key]["id"]
        return m is not None and (self.users[m["owner"]]["id"] == me or any(self.users[w]["id"] == me for w in m["with"]))

    def album_json(self, a):
        m = self.album_meta[a]
        ids = self.albums.get(a, [])
        return {"id": a, "albumName": m["name"], "assetCount": len(ids), "albumThumbnailAssetId": ids[0] if ids else None,
                "shared": bool(m["with"]), "ownerId": self.users[m["owner"]]["id"], "owner": self.users[m["owner"]],
                "lastModifiedAssetTimestamp": "2024-05-06T07:08:09.000Z"}

    def timeline_ids(self, key, q):
        me = self.users[key]["id"]
        if "albumId" in q:
            if not self.album_visible(key, q["albumId"]):
                return None
            return list(self.albums.get(q["albumId"], []))
        return [i for i, a in self.assets.items() if a["ownerId"] == me]


def make(tmp_path, circles=True, public=PUBLIC):
    fake = WebImmich()
    cfg = FamilyConfig(immich_url=IMMICH, immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url=public, admin_email="admin@example.org", tv_sync=False,
                       circles=circles, circles_background=False, client=httpx.Client(transport=httpx.MockTransport(fake.handler)))
    app = create_app(tmp_path, "a" * 40, cfg)
    phone = TestClient(app, base_url=public)               # the phone app (its own Immich key in each call)
    for k in (ADMIN, ADULT, ADULT2, KID):
        phone.get("/family/me", headers=h(k))
    phone.put("/family/members/u-kid", json={"role": "kid"}, headers=h(ADMIN))
    return phone, fake, app


@pytest.fixture()
def env(tmp_path):
    return make(tmp_path)


def browser(app, base=PUBLIC):
    return TestClient(app, base_url=base, headers={"user-agent": "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) "
                                                                  "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"})


def sign_in(app, code="CODE-ADULT"):
    """A browser signs in with a passkey: start -> (Pocket ID) -> callback. Returns the browser and its responses."""
    b = browser(app)
    start = b.get("/web/auth/start", follow_redirects=False)
    assert start.status_code == 303, start.text
    state = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(start.headers["location"]).query))["state"]
    back = b.get(f"/web/auth/callback?code={code}&state={state}", follow_redirects=False)
    assert back.status_code == 303 and back.headers["location"] == "/web/", back.headers.get("location")
    return b, start, back


def session(b):
    r = b.get("/web/api/session")
    assert r.status_code == 200
    return r.json()


def csrf_post(b, path, body=None, **kw):
    return b.post(path, json=body or {}, headers={"X-BipPic-CSRF": session(b)["csrf"], **kw.pop("headers", {})}, **kw)


# ---------------------------------------------------------------- the page itself

class Shell(HTMLParser):
    def __init__(self):
        super().__init__()
        self.refs, self.tags, self.inline_scripts = [], [], 0
        self._in_script = False

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        self.tags.append(tag)
        for k in ("src", "href"):
            if a.get(k):
                self.refs.append(a[k])
        if tag == "script":
            self._in_script = True
        if any(k.startswith("on") for k in a):
            self.inline_scripts += 1

    def handle_endtag(self, tag):
        if tag == "script":
            self._in_script = False

    def handle_data(self, data):
        if self._in_script and data.strip():
            self.inline_scripts += 1


def test_the_page_is_a_small_pwa_with_a_strict_csp(env):
    _, _, app = env
    b = browser(app)
    assert b.get("/web", follow_redirects=False).headers["location"] == "/web/"
    r = b.get("/web/")
    assert r.status_code == 200 and r.headers["content-type"].startswith("text/html")
    csp = r.headers["content-security-policy"]
    for part in ("default-src 'none'", "script-src 'self'", "style-src 'self'", "frame-ancestors 'none'", "base-uri 'none'",
                 "connect-src 'self'", "img-src 'self' blob:"):
        assert part in csp
    assert "unsafe" not in csp and "http" not in csp
    assert r.headers["x-frame-options"] == "DENY" and r.headers["referrer-policy"] == "no-referrer"
    assert r.headers["x-content-type-options"] == "nosniff" and "noindex" in r.headers["x-robots-tag"]
    shell = Shell()
    shell.feed(r.text)
    assert {"html", "head", "body", "script", "link"} <= set(shell.tags)
    assert shell.inline_scripts == 0                              # nothing inline: the CSP allows none
    assert shell.refs and all(ref.startswith("/web/") for ref in shell.refs), shell.refs     # nothing from other sites
    man = b.get("/web/manifest.webmanifest")
    assert man.headers["content-type"].startswith("application/manifest+json")
    m = man.json()
    assert m["start_url"] == "/web/" and m["scope"] == "/web/" and m["display"] == "standalone"
    sizes = {i["sizes"] for i in m["icons"]}
    assert {"192x192", "512x512"} <= sizes
    for i in m["icons"] + [{"src": "/web/apple-touch-icon.png"}]:
        icon = b.get(i["src"])
        assert icon.status_code == 200 and icon.content[:8] == b"\x89PNG\r\n\x1a\n"
    for name in ("boot.js", "app.js", "app.css"):
        text = b.get("/web/" + name).text
        assert not re.search(r"https?://(?!www\.w3\.org/2000/svg)", text), name     # no CDN, font or tracker
        assert "innerHTML" not in text and "eval(" not in text and "localStorage" not in text
    assert b.get("/web/../main.py").status_code == 404 and b.get("/web/secret.txt").status_code == 404
    # The invite-joining page is the same shell.
    assert b.get("/web/join/abc").text == r.text


def test_every_web_route_needs_a_session(env):
    phone, fake, app = env
    anon = browser(app)
    assert anon.get("/web/api/session").json()["signed_in"] is False
    public = {"/web", "/web/", "/web/{name}", "/web/join/{code}", "/web/api/session", "/web/auth/start",
              "/web/api/client-error",
              "/web/auth/callback", "/web/auth/password", "/web/api/join/{code}", "/web/api/join/{code}/friend",
              "/web/api/joining", "/web/api/joining/password", "/web/api/joining/done"}
    checked = 0
    for route in app.routes:
        if not isinstance(route, APIRoute) or not (route.path.startswith("/web") or route.path.startswith("/family/web")):
            continue
        if route.path in public:
            continue
        path = re.sub(r"\{(\w+)\}", lambda m: "1" if m.group(1) == "sid" else str(uuid.uuid4()), route.path)
        for method in route.methods - {"HEAD"}:
            r = anon.request(method, path, json={})
            assert r.status_code == 401, (method, path, r.status_code)
            checked += 1
    assert checked >= 14
    for method, path in (("GET", "/web/api/x/family/digest"), ("GET", "/web/api/x/friends/albums"),
                         ("POST", "/web/api/x/family/digest/now"), ("GET", "/web/api/x/family/members")):
        assert anon.request(method, path).status_code == 401
    # A made-up cookie is no session.
    anon.cookies.set("bippic_web", "x" * 43, domain="photos.example.org", path="/web")
    assert anon.get("/web/api/timeline").status_code == 401
    # Joining without the page's own header: refused (another site can't post this).
    assert anon.post("/web/api/joining/done").status_code == 403


# ---------------------------------------------------------------- signing in

def test_passkey_sign_in_gives_a_safe_cookie_and_a_read_only_key(env):
    phone, fake, app = env
    b, start, back = sign_in(app)
    assert start.headers["location"].startswith("https://auth.example.org/")
    login_cookie = start.headers["set-cookie"]
    assert "bippic_login=" in login_cookie and "HttpOnly" in login_cookie and "Secure" in login_cookie
    assert "Path=/web/auth" in login_cookie and "samesite=lax" in login_cookie.lower()
    cookie = [c for c in back.headers.get_list("set-cookie") if c.startswith("bippic_web=")][0]
    assert "HttpOnly" in cookie and "Secure" in cookie and "Path=/web" in cookie and "samesite=lax" in cookie.lower()
    assert "Max-Age=604800" in cookie                               # 7 days without use, then sign in again
    token = cookie.split(";")[0].split("=", 1)[1]
    assert len(token) >= 43
    row = app.state.db.r.execute("SELECT * FROM web_sessions").fetchone()
    assert row["token_hash"] == hashlib.sha256(token.encode()).hexdigest() and token.encode() not in bytes(row["cred"])
    s = session(b)
    assert s["signed_in"] and s["kind"] == "member" and s["name"] == "Bo Bear" and s["role"] == "adult" and s["download"]
    assert s["browser"] == "Safari on iPhone" and len(s["csrf"]) == 64
    # The Immich session ended at once; the browser's key reads only (and can delete itself, for signing out).
    assert len(fake.logged_out) == 1 and not fake.sessions
    (secret, perms), = fake.web_keys.values()
    assert set(perms) == set(web_mod.KEY_PERMISSIONS)
    assert not any(p.endswith((".upload", ".update", ".create")) or p == "asset.delete" for p in perms)
    assert secret not in b.get("/web/api/session").text and row["key_id"] in fake.web_keys


def test_the_callback_must_come_back_to_the_same_browser(env):
    phone, fake, app = env
    b = browser(app)
    start = b.get("/web/auth/start", follow_redirects=False)
    state = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(start.headers["location"]).query))["state"]
    other = browser(app)                                  # someone else's browser, given the link: refused
    r = other.get(f"/web/auth/callback?code=CODE-ADULT&state={state}", follow_redirects=False)
    assert r.headers["location"] == "/web/#error=expired" and "bippic_web=" not in r.headers.get("set-cookie", "")
    forger = browser(app)
    forger.cookies.set("bippic_login", "forged", domain="photos.example.org", path="/web/auth")
    assert forger.get("/web/auth/callback?code=CODE-ADULT&state=forged",
                      follow_redirects=False).headers["location"] == "/web/#error=expired"     # a state never made here
    ok = b.get(f"/web/auth/callback?code=CODE-ADULT&state={state}", follow_redirects=False)
    assert ok.headers["location"] == "/web/"
    again = browser(app)
    again.cookies.set("bippic_login", state, domain="photos.example.org", path="/web/auth")
    assert again.get(f"/web/auth/callback?code=CODE-ADULT&state={state}", follow_redirects=False).headers["location"] \
        == "/web/#error=expired"                          # used once
    # Cancelled at Pocket ID; a wrong code (Immich says no).
    b2 = browser(app)
    s2 = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(b2.get("/web/auth/start", follow_redirects=False).headers["location"]).query))["state"]
    assert b2.get(f"/web/auth/callback?error=access_denied&state={s2}", follow_redirects=False).headers["location"] == "/web/#error=cancelled"
    b3 = browser(app)
    s3 = dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(b3.get("/web/auth/start", follow_redirects=False).headers["location"]).query))["state"]
    assert b3.get(f"/web/auth/callback?code=WRONG&state={s3}", follow_redirects=False).headers["location"] == "/web/#error=refused"


def test_sign_in_never_redirects_anywhere_but_the_familys_own_sign_in_page(env):
    phone, fake, app = env
    fake.authorize_to = "https://evil.example.com/login"
    r = browser(app).get("/web/auth/start", follow_redirects=False)
    assert r.headers["location"] == "/web/#error=passkey_off"
    # Started from another address (Tailscale, Wi-Fi): it goes to the family's own address first.
    other = browser(app, base="https://box.tailnet.ts.net")
    assert other.get("/web/auth/start", follow_redirects=False).headers["location"] == PUBLIC + "/web/auth/start"


def test_password_sign_in_only_on_a_home_wifi_server(env, tmp_path):
    phone, fake, app = env
    b = browser(app)
    assert b.get("/web/api/session").json()["password"] is False
    r = b.post("/web/auth/password", json={"email": "bo@example.org", "password": "right password!"}, headers={"X-BipPic-Web": "1"})
    assert r.status_code == 404                                   # a domain: passkeys only
    home = "https://192.168.1.20:8443"
    phone2, fake2, app2 = make(tmp_path / "home", public=home)
    hb = browser(app2, base=home)
    assert hb.get("/web/api/session").json()["password"] is True
    assert hb.post("/web/auth/password", json={"email": "bo@example.org", "password": "right password!"}).status_code == 403
    assert hb.post("/web/auth/password", json={"email": "bo@example.org", "password": "wrong"}, headers={"X-BipPic-Web": "1"}).status_code == 401
    ok = hb.post("/web/auth/password", json={"email": "bo@example.org", "password": "right password!"}, headers={"X-BipPic-Web": "1"})
    assert ok.status_code == 200 and "right password!" not in ok.text
    assert session(hb)["name"] == "Bo Bear"
    for _ in range(9):
        hb.post("/web/auth/password", json={"email": "bo@example.org", "password": "x"}, headers={"X-BipPic-Web": "1"})
    assert hb.post("/web/auth/password", json={"email": "bo@example.org", "password": "x"},
                   headers={"X-BipPic-Web": "1"}).status_code == 429       # 10 an hour


# ---------------------------------------------------------------- CSRF and sessions

def test_state_changing_calls_need_the_csrf_token_and_a_same_site_origin(env):
    phone, fake, app = env
    b, _, _ = sign_in(app)
    token = session(b)["csrf"]
    assert b.post("/web/api/sign-out").status_code == 403
    assert b.post("/web/api/sign-out", headers={"X-BipPic-CSRF": "0" * 64}).status_code == 403
    assert b.post("/web/api/sign-out", headers={"X-BipPic-CSRF": token, "Origin": "https://evil.example.com"}).status_code == 403
    assert b.post("/web/api/x/family/digest/now", headers={"Origin": PUBLIC}).status_code == 403
    assert b.post("/web/api/x/family/digest/now", headers={"X-BipPic-CSRF": token, "Origin": "https://evil.example.com"}).status_code == 403
    assert b.post("/web/api/x/family/digest/now", headers={"X-BipPic-CSRF": token, "Origin": PUBLIC}).status_code == 200
    assert b.get("/web/api/timeline").status_code == 200             # still signed in
    r = b.post("/web/api/sign-out", headers={"X-BipPic-CSRF": token, "Origin": PUBLIC})
    assert r.status_code == 200 and b.get("/web/api/timeline").status_code == 401
    assert not fake.web_keys                                        # its Immich key is deleted


def test_cookies_are_renewed_and_sessions_end_when_idle(env, monkeypatch):
    phone, fake, app = env
    b, _, back = sign_in(app)
    old = b.cookies.get("bippic_web")
    t0 = now()
    monkeypatch.setattr(web_mod, "now", lambda: t0 + 13 * 3600)
    r = b.get("/web/api/session")
    new = [c for c in r.headers.get_list("set-cookie") if c.startswith("bippic_web=")]
    assert new and old not in new[0]
    stale = browser(app)
    stale.cookies.set("bippic_web", old, domain="photos.example.org", path="/web")
    assert stale.get("/web/api/timeline").status_code == 200       # the old one, a moment longer
    monkeypatch.setattr(web_mod, "now", lambda: t0 + 13 * 3600 + 600)
    assert stale.get("/web/api/timeline").status_code == 401
    assert b.get("/web/api/timeline").status_code == 200
    monkeypatch.setattr(web_mod, "now", lambda: t0 + 13 * 3600 + 8 * 86400)     # a week without use
    assert b.get("/web/api/timeline").status_code == 401
    assert not fake.web_keys and app.state.db.r.execute("SELECT COUNT(*) FROM web_sessions").fetchone()[0] == 0


def test_sign_out_all_revokes_every_browser_and_the_app_sees_them(env):
    phone, fake, app = env
    b1, _, _ = sign_in(app)
    b2, _, _ = sign_in(app)
    other, _, _ = sign_in(app, "CODE-ADULT2")
    listed = phone.get("/family/web/sessions", headers=h(ADULT)).json()
    assert listed["url"] == PUBLIC + "/web/" and [x["label"] for x in listed["browsers"]] == ["Safari on iPhone"] * 2
    assert phone.get("/family/privacy", headers=h(ADULT)).json()["web"] == {"browsers": 2}
    assert phone.get("/family/privacy", headers=h(KID)).json()["web"] == {"browsers": 0}
    assert len(b1.get("/web/api/sessions").json()) == 2
    r = csrf_post(b1, "/web/api/sign-out-all")
    assert r.json() == {"signed_out": 2}
    assert b1.get("/web/api/timeline").status_code == 401 and b2.get("/web/api/timeline").status_code == 401
    assert other.get("/web/api/timeline").status_code == 200       # someone else's browser: untouched
    assert len(fake.web_keys) == 1
    # From the phone: one browser, then all.
    b3, _, _ = sign_in(app)
    sid = phone.get("/family/web/sessions", headers=h(ADULT)).json()["browsers"][0]["id"]
    assert phone.delete(f"/family/web/sessions/{sid}", headers=h(ADULT2)).status_code == 404     # not theirs
    assert phone.delete(f"/family/web/sessions/{sid}", headers=h(ADULT)).status_code == 200
    assert b3.get("/web/api/timeline").status_code == 401
    assert phone.post("/family/web/sessions/sign-out-all", headers=h(ADULT2)).json() == {"signed_out": 1}
    assert other.get("/web/api/timeline").status_code == 401 and not fake.web_keys


def test_a_removed_member_is_signed_out_of_the_web_at_once(env):
    phone, fake, app = env
    b, _, _ = sign_in(app)
    assert b.get("/web/api/timeline").status_code == 200
    with app.state.db.tx() as c:                                   # what DELETE /family/members/{id} does here
        c.execute("UPDATE members SET status = 'removed' WHERE immich_id = 'u-adult'")
    assert b.get("/web/api/timeline").status_code == 401 and b.get("/web/api/x/family/digest").status_code == 401


# ---------------------------------------------------------------- what each one sees

def test_a_member_sees_exactly_what_their_own_account_may_see(env):
    phone, fake, app = env
    mine = fake.add(owner="u-adult")
    theirs = fake.add(owner="u-adult2")
    shared = fake.add_album(ADULT2, shared_with=[ADULT], name="Holidays")
    private = fake.add_album(ADULT2, name="Not shared")
    b, _, _ = sign_in(app)
    months = b.get("/web/api/timeline").json()
    assert months == [{"bucket": "2024-05-01", "count": 1}]
    items = b.get("/web/api/timeline/2024-05-01").json()
    assert [x["id"] for x in items] == [mine] and items[0]["city"] == "Lyon" and items[0]["taken"].startswith("2024-05-06")
    assert set(items[0]) == {"id", "taken", "video", "ratio", "city", "country"}
    albums = b.get("/web/api/albums").json()
    assert [a["name"] for a in albums] == ["Holidays"] and albums[0]["shared"] and albums[0]["by"] == "Di"
    album = b.get(f"/web/api/albums/{shared}").json()
    assert len(album["items"]) == 2
    assert b.get(f"/web/api/albums/{private}").status_code == 404
    assert b.get("/web/api/memories?day=2026-05-06").json()[0]["title"] == "6 years ago today"
    # Pictures: own and shared-album ones; not someone else's private one; only the allowed sizes and ids.
    in_album = fake.albums[shared][0]
    for aid in (mine, in_album):
        r = b.get(f"/web/api/asset/{aid}/thumb?size=preview")
        assert r.status_code == 200 and r.headers["content-type"] == "image/jpeg" and "private" in r.headers["cache-control"]
    assert b.get(f"/web/api/asset/{theirs}/thumb").status_code == 404
    assert b.get(f"/web/api/asset/{mine}/thumb?size=original").status_code == 404
    assert b.get("/web/api/asset/../../api/admin/users/thumb").status_code == 404
    assert b.get("/web/api/asset/not-a-uuid/thumb").status_code == 404
    assert b.get("/web/api/timeline/2024-05-01%26albumId=x").status_code == 404
    org = b.get(f"/web/api/asset/{mine}/original")
    assert org.status_code == 200 and org.content == fake.original
    assert org.headers["content-disposition"] == 'attachment; filename="IMG_0001.HEIC"' and "no-store" in org.headers["cache-control"]
    assert b.get(f"/web/api/asset/{theirs}/original").status_code == 404
    vid = b.get(f"/web/api/asset/{mine}/video", headers={"Range": "bytes=0-2"})
    assert vid.status_code == 206 and vid.headers["content-range"] == "bytes 0-2/10"
    # The family digest, through the browser's own key (the digest's own rules: only its photos).
    p = add(app, in_week(1), owner="u-adult2")
    d = b.get(f"/web/api/x/family/digest?tz=60&evil=1").json()
    assert d["audience"] == "family" and p in {x["id"] for x in d["highlights"]}
    monkey = app.state.tv
    monkey.immich = lambda method, path, **kw: httpx.Response(200, content=b"jpeg", headers={"content-type": "image/jpeg"})
    assert b.get(f"/web/api/x/family/digest/photo/{p}?size=preview").content == b"jpeg"
    assert b.get(f"/web/api/x/family/digest/photo/{theirs}").status_code == 404
    # Only the allowed routes, and never a path trick.
    for path in ("/web/api/x/family/members", "/web/api/x/family/requests", "/web/api/x/family/privacy",
                 "/web/api/x/friends/albums", "/web/api/x/family/digest/../members", "/web/api/x/family/me%2F..%2Fmembers",
                 "/web/api/x/circles/shares", "/web/api/x/family/frames"):
        assert b.get(path).status_code == 404, path
    assert b.get("/web/api/x/family/me").json()["name"] == "Bo Bear"


def test_a_kid_gets_the_kid_view(env):
    phone, fake, app = env
    mine = fake.add(owner="u-kid")
    b, _, _ = sign_in(app, "CODE-KID")
    s = session(b)
    assert s["role"] == "kid" and s["download"] is False
    (_, perms), = fake.web_keys.values()
    assert "asset.download" not in perms
    assert b.get(f"/web/api/asset/{mine}/thumb").status_code == 200
    assert b.get(f"/web/api/asset/{mine}/original").status_code == 403
    add(app, in_week(1))
    d = b.get("/web/api/x/family/digest").json()
    assert d["audience"] == "kid" and d["photos"] is None and d["by"] is None


def test_a_friend_joins_in_the_browser_and_sees_only_whats_shared(env):
    phone, fake, app = env
    code = code_of(phone.post("/family/invites", json={"name": "Fred", "role": "friend"}, headers=h(ADMIN)).json()["url"])
    page = phone.get(f"/join/{code}").text
    assert f'href="/web/join/{code}"' in page and "No Android?" in page
    b = browser(app)
    about = b.get(f"/web/api/join/{code}").json()
    assert about["kind"] == "friend" and about["from"] == "Ana"
    assert b.post(f"/web/api/join/{code}/friend").status_code == 403                  # the page's own header needed
    r = b.post(f"/web/api/join/{code}/friend", headers={"X-BipPic-Web": "1"})
    assert r.json() == {"status": "signed_in"} and "friend-" not in r.text
    s = session(b)
    assert s["kind"] == "friend" and s["name"] == "Fred" and s["from"] == "Ana"
    # Nothing of the family's.
    fake.add(owner="u-adult")
    for path in ("/web/api/timeline", "/web/api/albums", "/web/api/memories", f"/web/api/asset/{uuid.uuid4()}/thumb"):
        assert b.get(path).status_code == 403, path
    for path in ("/web/api/x/family/digest", "/web/api/x/family/me"):
        assert b.get(path).status_code == 404, path
    assert b.get("/web/api/x/friends/albums").json() == []
    # An adult shares with friends: the friend sees it, with likes.
    ids = [fake.add(owner="u-adult") for _ in range(2)]
    assert phone.post("/friends/shares", json={"asset_ids": ids, "to": "all"}, headers=h(ADULT)).status_code == 200
    albums = b.get("/web/api/x/friends/albums").json()
    assert len(albums) == 1 and albums[0]["from"] == "Bo"
    sid = albums[0]["id"]
    album = b.get(f"/web/api/x/friends/albums/{sid}").json()
    n = album["items"][0]["n"]
    pic = b.get(f"/web/api/x/friends/albums/{sid}/p/{n}.jpg")
    assert pic.status_code == 200 and pic.headers["content-type"] == "image/jpeg"
    assert b.get(f"/web/api/x/friends/albums/{sid}/p/{n}.jpg?download=1").status_code == 403     # view only
    assert csrf_post(b, f"/web/api/x/friends/albums/{sid}/p/{n}/like").json() == {"liked": True, "likes": 1}
    assert b.post(f"/web/api/x/friends/albums/{sid}/comments", json={"text": "hi"}).status_code == 404    # read only
    # The adult removes the friend: this browser is out at once.
    fid = phone.get("/family/friends", headers=h(ADULT)).json()
    fid = (fid["friends"] if isinstance(fid, dict) else fid)[0]["id"]
    assert phone.delete(f"/family/friends/{fid}", headers=h(ADMIN)).status_code == 200
    assert b.get("/web/api/x/friends/albums").status_code == 401


def test_an_adult_joins_in_the_browser_then_makes_a_passkey(env):
    phone, fake, app = env
    code = code_of(phone.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN)).json()["url"])
    b = browser(app)
    assert b.get(f"/web/api/join/{code}").json()["kind"] == "person"
    assert b.post(f"/web/api/join/{code}", json={"name": "Lina", "email": "lina@example.org"}).status_code == 403
    r = b.post(f"/web/api/join/{code}", json={"name": "Lina", "email": "lina@example.org"}, headers={"X-BipPic-Web": "1"})
    assert r.json() == {"status": "approved"}
    join_cookie = r.headers["set-cookie"]
    assert "bippic_join=" in join_cookie and "HttpOnly" in join_cookie and "Secure" in join_cookie
    w = b.get("/web/api/joining").json()
    assert w["status"] == "approved" and w["setup_url"] == "https://auth.example.org/lc/one-time"
    assert b.post("/web/api/joining/done", headers={"X-BipPic-Web": "1"}).json() == {"ok": True}
    assert b.get("/web/api/joining").status_code == 404
    # A kid's sign-in code is for the kid's phone, in the app.
    kid = code_of(phone.post("/family/invites", json={"name": "Sam", "role": "kid", "no_email": True}, headers=h(ADMIN)).json()["url"])
    assert b.get(f"/web/api/join/{kid}").json()["kind"] == "kid_qr"
    assert "/web/join/" not in phone.get(f"/join/{kid}").text


# ---------------------------------------------------------------- nothing of Immich reaches the browser

def test_no_immich_address_or_key_in_anything_the_browser_gets(env):
    phone, fake, app = env
    fake.add(owner="u-adult")
    shared = fake.add_album(ADULT2, shared_with=[ADULT])
    add(app, in_week(1))
    seen = []
    b, start, back = sign_in(app)
    seen += [start, back]
    mine = b.get("/web/api/timeline/2024-05-01").json()[0]["id"]
    for path in ("/web/", "/web/app.js", "/web/app.css", "/web/manifest.webmanifest", "/web/api/session", "/web/api/sessions",
                 "/web/api/timeline", "/web/api/timeline/2024-05-01", "/web/api/albums", f"/web/api/albums/{shared}",
                 "/web/api/memories", f"/web/api/asset/{mine}/thumb", f"/web/api/asset/{mine}/original",
                 f"/web/api/asset/{mine}/video", "/web/api/x/family/digest", "/web/api/x/family/me",
                 f"/web/api/asset/{uuid.uuid4()}/thumb"):
        seen.append(b.get(path))
    seen.append(csrf_post(b, "/web/api/x/family/digest/now"))
    keys = [s for s, _ in fake.web_keys.values()] + list(fake.users) + ["immich-admin-secret", "pocket-secret", "a" * 40]
    for r in seen:
        blob = r.content + json.dumps(dict(r.headers)).encode()
        assert b"immich-internal" not in blob and b"2283" not in blob and b"x-api-key" not in blob.lower(), r.url
        for k in keys:
            assert k.encode() not in blob, (r.url, k)
        assert r.headers.get("content-security-policy"), r.url
        assert any(x in r.headers.get("cache-control", "") for x in ("private", "no-store", "no-cache", "public, max-age")), r.url
    # Every JSON answer about photos is private and not stored.
    assert b.get("/web/api/albums").headers["cache-control"] == "no-store, private"


def test_the_browser_script_parses():
    """The web viewer is one script: a single typo leaves the BipPic splash forever (2026-12-04). Checked
    with Node when it is installed (the CI image and the dev PC have it)."""
    import os
    import shutil
    import subprocess
    node = shutil.which("node")
    if not node:
        pytest.skip("node not installed")
    for name in ("boot.js", "app.js"):
        script = os.path.join(os.path.dirname(__file__), "..", "bippic_server", "web", name)
        r = subprocess.run([node, "--check", script], capture_output=True, text=True)
        assert r.returncode == 0, (name, r.stderr)


def test_a_browser_can_tell_the_server_what_went_wrong(env, caplog):
    phone, fake, app = env
    anon = browser(app)
    with caplog.at_level("WARNING", logger="bippic.web"):
        r = anon.post("/web/api/client-error", json={"what": "error: boom\n\x00 (app.js:1:2)", "page": "/web/"})
    assert r.status_code == 204
    line = [m for m in caplog.messages if "web viewer error" in m][-1]
    assert "boom" in line and "\n" not in line and "\x00" not in line           # one printable line
    # Only from this site, and only a few a minute.
    assert anon.post("/web/api/client-error", json={"what": "x"}, headers={"Origin": "https://evil.example"}).status_code == 403
    for _ in range(15):
        anon.post("/web/api/client-error", json={"what": "again"})
    assert sum("again" in m for m in caplog.messages) <= 10


def test_scripts_and_styles_have_a_versioned_address(env):
    """A browser that kept an old copy (Cloudflare says 4 hours) must still get a fix at once (2026-12-04)."""
    phone, fake, app = env
    b = browser(app)
    html = b.get("/web/").text
    for asset in ("boot.js", "app.js", "app.css"):
        m = re.search(r'"/web/' + re.escape(asset) + r'\?v=([0-9a-f]{12})"', html)
        assert m, asset
        assert b.get(f"/web/{asset}?v={m.group(1)}").status_code == 200
