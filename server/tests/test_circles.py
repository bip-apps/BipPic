"""Circles: the policy module (presets, stricter-only choices, cleaning photos) and the "Others" link
gateway (/circles, /s/<token>) against a fake Immich."""
import hashlib
import io
import json
import re
import uuid

import httpx
import pytest
from fastapi.testclient import TestClient
from PIL import Image, ImageCms

from bippic_server import circles, share_gateway
from bippic_server.circles import CIRCLES, PolicyError, clean_image, resolve, stricter_or_equal
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app

ADMIN, ADULT, KID = "key-admin", "key-adult", "key-kid"
ORIGINAL = b"ORIGINAL-FILE-NEVER-LEAVES"


def dirty_jpeg(w=2000, h=1000) -> bytes:
    """A photo with everything a phone puts in: camera, GPS, date, orientation, colour profile, XMP faces, a comment."""
    im = Image.new("RGB", (w, h), (200, 30, 30))
    e = Image.Exif()
    e[271], e[272], e[305], e[274] = "SecretCam", "Model-X9", "Firmware 1.2", 6
    e.get_ifd(0x8769)[36867] = "2024:05:06 07:08:09"
    e.get_ifd(0x8769)[42036] = "LensName 50mm"
    e.get_ifd(0x8825).update({1: "N", 2: (48.0, 51.0, 24.0), 3: "E", 4: (2.0, 21.0, 8.0)})
    icc = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
    xmp = (b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
           b'<rdf:Description xmlns:mwg-rs="http://www.metadataworkinggroup.com/schemas/regions/" mwg-rs:Name="AlicePerson"/>'
           b'</rdf:RDF></x:xmpmeta>')
    out = io.BytesIO()
    im.save(out, "JPEG", exif=e.tobytes(), icc_profile=icc, xmp=xmp, comment=b"secret comment")
    return out.getvalue()


LEAKS = [b"Exif", b"SecretCam", b"Model-X9", b"Firmware", b"LensName", b"AlicePerson", b"secret comment",
         b"adobe:ns:meta", b"2024:05:06", b"ICC_PROFILE", ORIGINAL]


# ---------- the policy module ----------

def test_presets_match_the_owner_table():
    f, fr, o = (CIRCLES[n].default for n in ("family", "friends", "others"))
    assert (f.max_px, f.gps, f.camera, f.people, f.download, f.comments, f.expiry_days) == (None, "exact", True, True, True, True, None)
    assert (fr.max_px, fr.gps, fr.camera, fr.people, fr.download, fr.comments) == (2048, "city", False, False, False, True)
    assert (o.max_px, o.gps, o.camera, o.people, o.date, o.download, o.comments) == (1280, "none", False, False, False, False, False)
    assert o.expiry_days == 7 and CIRCLES["others"].expiry_choices == (1, 7, 30)
    assert CIRCLES["family"].kids_can_share and not CIRCLES["friends"].kids_can_share and not CIRCLES["others"].kids_can_share


def test_a_share_can_be_stricter_never_looser():
    assert resolve("others", {"max_px": 800, "expiry_days": 1, "pin": True, "view_limit": 3}).max_px == 800
    for looser in ({"max_px": 2048}, {"max_px": None}, {"gps": "city"}, {"gps": "exact"}, {"camera": True},
                   {"people": True}, {"date": True}, {"download": True}, {"comments": True},
                   {"expiry_days": 90}, {"expiry_days": None}):
        with pytest.raises(PolicyError):
            resolve("others", looser)
    # Friends: downloads are the owner's choice (off by default); originals never.
    assert resolve("friends").download is False and resolve("friends", {"download": True}).download is True
    with pytest.raises(PolicyError):
        resolve("friends", {"max_px": 4000})
    with pytest.raises(PolicyError):
        resolve("family", {"pin": True})               # no PIN or view limit inside the family
    with pytest.raises(PolicyError):
        resolve("others", {"nonsense": 1})
    with pytest.raises(PolicyError):
        resolve("others", {"max_px": "big"})
    # Whatever is asked, the result is never looser than its circle.
    for name, c in CIRCLES.items():
        for ov in ({}, {"max_px": 640}, {"gps": "none"}, {"download": False}):
            try:
                p = resolve(name, ov)
            except PolicyError:
                continue
            assert stricter_or_equal(p, c.loosest)


def test_kids_cannot_share_outside_the_family():
    for name in ("friends", "others"):
        with pytest.raises(PolicyError) as e:
            resolve(name, kid=True)
        assert e.value.kid and "Ask a parent" in str(e.value)
    assert resolve("family", kid=True).circle == "family"


def test_switch_reads_the_env():
    assert circles.circles_enabled({}) is circles.CIRCLES_DEFAULT
    assert circles.circles_enabled({"BIPPIC_CIRCLES": "1"}) is True
    assert circles.circles_enabled({"BIPPIC_CIRCLES": "0"}) is False
    assert circles.circles_enabled({"BIPPIC_CIRCLES": "on"}) is True


def test_others_copy_has_no_metadata_and_is_smaller():
    out, w, h = clean_image(dirty_jpeg(), resolve("others"))
    assert (w, h) == (640, 1280)                       # orientation 6 applied to the pixels, then 1280 px
    for leak in LEAKS:
        assert leak not in out, leak
    im = Image.open(io.BytesIO(out))
    assert im.size == (640, 1280) and not im.getexif() and not {"exif", "xmp", "icc_profile", "comment"} & set(im.info)


def test_friends_copy_keeps_only_the_date():
    out, w, h = clean_image(dirty_jpeg(), resolve("friends"))
    assert max(w, h) == 1000 or max(w, h) <= 2048
    exif = Image.open(io.BytesIO(out)).getexif()
    assert exif.get_ifd(0x8769).get(36867) == "2024:05:06 07:08:09"
    assert not exif.get_ifd(0x8825) and 271 not in exif and 272 not in exif and 274 not in exif
    for leak in (b"SecretCam", b"Model-X9", b"LensName", b"AlicePerson", b"secret comment"):
        assert leak not in out


def test_not_a_picture():
    with pytest.raises(circles.CleanError):
        clean_image(b"not an image", resolve("others"))


def test_reachability_from_the_public_url():
    reach = share_gateway.internet_reachable
    assert reach("https://photos.example.org") == (True, None)
    assert reach("https://192.168.1.20")[0] is False and "Home Wi-Fi" in reach("https://192.168.1.20")[1]
    assert reach("https://server.tail1234.ts.net:8448")[0] is False and "Tailscale" in reach("https://server.tail1234.ts.net")[1]
    assert reach("https://100.101.102.103")[0] is False
    assert reach("https://nas.local")[0] is False and reach("https://localhost")[0] is False


# ---------- the gateway, against a fake Immich ----------

class FakeImmich:
    def __init__(self):
        self.users = {ADMIN: {"id": "u-admin", "email": "admin@example.org", "name": "Ana"},
                      ADULT: {"id": "u-adult", "email": "bo@example.org", "name": "Bo"},
                      KID: {"id": "u-kid", "email": "kid@example.org", "name": "Cy"}}
        self.assets = {}
        self.paths = []
        self.preview = dirty_jpeg()

    def add(self, owner="u-adult", kind="IMAGE") -> str:
        aid = str(uuid.uuid4())
        self.assets[aid] = {"id": aid, "ownerId": owner, "type": kind}
        return aid

    def handler(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        self.paths.append(str(request.url))
        key = request.headers.get("x-api-key")
        if path == "/api/users/me":
            u = self.users.get(key)
            return httpx.Response(200, json=u) if u else httpx.Response(401)
        m = re.fullmatch(r"/api/assets/([0-9a-f-]{36})(/.*)?", path)
        if m and key in self.users:
            a = self.assets.get(m.group(1))
            if a is None:
                return httpx.Response(404)
            if a["ownerId"] != self.users[key]["id"] and a.get("shared") is not True:
                return httpx.Response(400, json={"message": "Not found or no asset.read access"})
            if m.group(2) is None:
                return httpx.Response(200, json=a)
            if m.group(2) == "/thumbnail" and request.url.params.get("size") == "preview":
                return httpx.Response(200, content=self.preview, headers={"content-type": "image/jpeg"})
            if m.group(2) == "/original":
                return httpx.Response(200, content=ORIGINAL)
        return httpx.Response(404)


def make(tmp_path, public_url="https://photos.example.org", on=True):
    fake = FakeImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org", public_url=public_url,
                       admin_email="admin@example.org", tv_sync=False, circles=on, circles_background=False,
                       client=httpx.Client(transport=httpx.MockTransport(fake.handler)))
    app = create_app(tmp_path, "a" * 40, cfg)
    client = TestClient(app, base_url="https://testserver")
    for k in (ADMIN, ADULT, KID):
        client.get("/family/me", headers={"x-api-key": k})
    client.put("/family/members/u-kid", json={"role": "kid"}, headers={"x-api-key": ADMIN})
    return client, fake, app


@pytest.fixture()
def env(tmp_path):
    return make(tmp_path)


def share(client, fake, key=ADULT, n=2, **kw):
    ids = [fake.add(owner=fake.users[key]["id"]) for _ in range(n)]
    body = {"circle": "others", "asset_ids": ids, "expiry_days": 7, **kw}
    return client.post("/circles/shares", json=body, headers={"x-api-key": key})


def token_of(link: str) -> str:
    return link.rsplit("/s/", 1)[1]


def open_link(client, token, pin=None):
    return client.post(f"/s/{token}", data={"pin": pin} if pin else {}, follow_redirects=False)


def test_others_link_end_to_end(env, tmp_path):
    client, fake, app = env
    about = client.get("/circles", headers={"x-api-key": ADULT}).json()
    assert about["others"] == {"available": True, "reason": None}
    assert [c["name"] for c in about["circles"]] == ["family", "friends", "others"]
    r = share(client, fake, title="Beach day")
    assert r.status_code == 200, r.text
    out = r.json()
    assert out["state"] == "active" and out["count"] == 2 and out["link"].startswith("https://photos.example.org/s/")
    token = token_of(out["link"])
    assert len(token) == 43

    # Only the SHA-256 of the token is kept, never the token.
    db_bytes = b"".join(p.read_bytes() for p in tmp_path.glob("bippic.db*"))
    assert token.encode() not in db_bytes
    row = app.state.db.r.execute("SELECT token_hash FROM shares").fetchone()
    assert row["token_hash"] == hashlib.sha256(token.encode()).hexdigest()

    # Copies at rest are encrypted (not a JPEG on disk), and the original was never even asked for.
    files = sorted((tmp_path / "shares").rglob("*.enc"))
    assert len(files) == 2 and all(not f.read_bytes().startswith(b"\xff\xd8") for f in files)
    assert not any("/original" in p for p in fake.paths)

    # The landing page: no photo (chat apps' link previews see nothing and don't count).
    page = client.get(f"/s/{token}")
    assert page.status_code == 200 and "<img" not in page.text and "See the photos" in page.text
    assert page.headers["referrer-policy"] == "no-referrer" and "noindex" in page.headers["x-robots-tag"]
    assert "default-src 'none'" in page.headers["content-security-policy"] and "script" not in page.text
    assert "no-store" in page.headers["cache-control"]
    assert client.get(f"/s/{token}/p/0.jpg").status_code == 404           # no photo before opening

    opened = open_link(client, token)
    assert opened.status_code == 303
    page = client.get(f"/s/{token}")
    assert page.text.count("<img") == 2 and "Beach day" in page.text
    pic = client.get(f"/s/{token}/p/0.jpg")
    assert pic.status_code == 200 and pic.headers["content-type"] == "image/jpeg"
    assert "no-store" in pic.headers["cache-control"] and pic.headers["referrer-policy"] == "no-referrer"
    for leak in LEAKS:
        assert leak not in pic.content
    assert max(Image.open(io.BytesIO(pic.content)).size) == 1280
    assert client.get(f"/s/{token}/p/7.jpg").status_code == 404
    assert client.get(f"/s/{token}/p/..%2F..%2Fbippic.db").status_code == 404

    lst = client.get("/circles/shares", headers={"x-api-key": ADULT}).json()
    assert lst[0]["views"] == 1 and lst[0]["last_opened_at"] and lst[0]["title"] == "Beach day" and lst[0]["live"]
    log = client.get(f"/circles/shares/{out['id']}/log", headers={"x-api-key": ADULT}).json()
    assert [e["kind"] for e in log] == ["opened", "ready"]
    assert set(log[0]) == {"at", "kind"}                                      # nothing about the visitor
    # Someone else (not the admin) can't see or stop it.
    assert client.get(f"/circles/shares/{out['id']}/log", headers={"x-api-key": KID}).status_code == 404
    assert client.delete(f"/circles/shares/{out['id']}", headers={"x-api-key": KID}).status_code == 404


def test_expired_link_is_404_and_copies_deleted(env, tmp_path, monkeypatch):
    client, fake, app = env
    out = share(client, fake, expiry_days=1).json()
    token = token_of(out["link"])
    assert open_link(client, token).status_code == 303
    later = share_gateway.now() + 86400 + 1
    monkeypatch.setattr(share_gateway, "now", lambda: later)
    assert client.get(f"/s/{token}").status_code == 404
    assert client.get(f"/s/{token}/p/0.jpg").status_code == 404
    assert not (tmp_path / "shares" / str(out["id"])).exists()
    lst = client.get("/circles/shares", headers={"x-api-key": ADULT}).json()
    assert lst[0]["state"] == "expired" and not lst[0]["live"]


def test_revoke_one_and_stop_all(env, tmp_path):
    client, fake, app = env
    a, b = share(client, fake).json(), share(client, fake).json()
    c = share(client, fake, key=ADMIN).json()
    assert client.delete(f"/circles/shares/{a['id']}", headers={"x-api-key": ADULT}).json()["ok"]
    assert client.get(f"/s/{token_of(a['link'])}").status_code == 404
    assert not (tmp_path / "shares" / str(a["id"])).exists()
    # An adult's "Stop all" stops their own links only...
    assert client.post("/circles/shares/stop-all", headers={"x-api-key": ADULT}).json()["stopped"] == 1
    assert client.get(f"/s/{token_of(b['link'])}").status_code == 404
    assert client.get(f"/s/{token_of(c['link'])}").status_code == 200
    # ...the admin's stops every link of the family.
    d = share(client, fake).json()
    assert len(client.get("/circles/shares", headers={"x-api-key": ADMIN}).json()) == 4
    assert client.post("/circles/shares/stop-all", headers={"x-api-key": ADMIN}).json()["stopped"] == 2
    assert client.get(f"/s/{token_of(c['link'])}").status_code == 404 and client.get(f"/s/{token_of(d['link'])}").status_code == 404
    assert not list((tmp_path / "shares").rglob("*.enc"))


def test_pin_is_asked_and_wrong_pins_lock(env, monkeypatch):
    client, fake, app = env
    out = share(client, fake, pin="4321").json()
    token = token_of(out["link"])
    assert app.state.db.r.execute("SELECT pin_hash FROM shares").fetchone()["pin_hash"].startswith("$argon2id$")
    assert 'name="pin"' in client.get(f"/s/{token}").text
    assert open_link(client, token).status_code == 403                 # no PIN
    for _ in range(3):
        assert open_link(client, token, "0000").status_code == 403
    assert open_link(client, token, "1111").status_code == 429         # 5th wrong: paused 15 minutes
    assert open_link(client, token, "4321").status_code == 429         # even the right one waits
    t = share_gateway.now() + share_gateway.PIN_PAUSE + 1
    monkeypatch.setattr(share_gateway, "now", lambda: t)
    assert open_link(client, token, "4321").status_code == 303
    assert client.get(f"/s/{token}/p/0.jpg").status_code == 200
    kinds = [e["kind"] for e in client.get(f"/circles/shares/{out['id']}/log", headers={"x-api-key": ADULT}).json()]
    assert kinds.count("wrong_pin") == 5 and "paused" in kinds


def test_too_many_wrong_pins_end_the_link(env, monkeypatch, tmp_path):
    client, fake, app = env
    out = share(client, fake, pin="2468").json()
    token = token_of(out["link"])
    clock = [share_gateway.now()]
    monkeypatch.setattr(share_gateway, "now", lambda: clock[0])
    for i in range(share_gateway.PIN_TRIES_TOTAL):
        clock[0] += share_gateway.PIN_PAUSE + 1                         # past every pause
        open_link(client, token, "9999")
    assert open_link(client, token, "2468").status_code == 404
    assert client.get("/circles/shares", headers={"x-api-key": ADULT}).json()[0]["state"] == "locked"
    assert not (tmp_path / "shares" / str(out["id"])).exists()


def test_view_limit(env, monkeypatch, tmp_path):
    client, fake, app = env
    out = share(client, fake, view_limit=1).json()
    token = token_of(out["link"])
    assert "1 more time" in client.get(f"/s/{token}").text
    assert open_link(client, token).status_code == 303
    assert client.get(f"/s/{token}/p/1.jpg").status_code == 200       # the last view can still be looked at...
    other = TestClient(app, base_url="https://testserver")
    assert open_link(other, token).status_code == 404                  # ...but nobody can open it again
    t = share_gateway.now() + share_gateway.SESSION_SECONDS + 1
    monkeypatch.setattr(share_gateway, "now", lambda: t)
    assert client.get(f"/s/{token}/p/1.jpg").status_code == 404
    assert client.get("/circles/shares", headers={"x-api-key": ADULT}).json()[0]["state"] == "used_up"
    assert not (tmp_path / "shares" / str(out["id"])).exists()


def test_kids_get_ask_a_parent(env):
    client, fake, app = env
    assert client.get("/circles", headers={"x-api-key": KID}).json()["others"]["available"] is False
    r = share(client, fake, key=KID)
    assert r.status_code == 403 and "Ask a parent" in r.json()["detail"]


def test_only_own_photos_and_no_videos(env):
    client, fake, app = env
    theirs = fake.add(owner="u-admin")
    fake.assets[theirs]["shared"] = True                               # in an album shared with the adult
    mine = fake.add()
    r = client.post("/circles/shares", json={"asset_ids": [mine, theirs]}, headers={"x-api-key": ADULT})
    assert r.status_code == 403 and "your own photos" in r.json()["detail"]
    video = fake.add(kind="VIDEO")
    r = client.post("/circles/shares", json={"asset_ids": [mine, video]}, headers={"x-api-key": ADULT})
    assert r.status_code == 200 and r.json()["count"] == 1 and r.json()["videos_left_out"] == 1
    r = client.post("/circles/shares", json={"asset_ids": [video]}, headers={"x-api-key": ADULT})
    assert r.status_code == 422
    r = client.post("/circles/shares", json={"asset_ids": ["../../etc"]}, headers={"x-api-key": ADULT})
    assert r.status_code == 422


def test_looser_choices_are_refused(env):
    client, fake, app = env
    for extra in ({"expiry_days": 90}, {"overrides": {"max_px": 4000}}, {"overrides": {"gps": "exact"}},
                  {"overrides": {"download": True}}, {"pin": "12"}, {"view_limit": 0}):
        r = share(client, fake, **extra)
        assert r.status_code == 422, (extra, r.text)
    assert share(client, fake, overrides={"max_px": 800}).json()["policy"]["max_px"] == 800
    assert share(client, fake, circle="friends").status_code == 422             # Friends: /friends/shares
    assert share(client, fake, circle="family").status_code == 422


def test_home_wifi_and_tailscale_servers_refuse_outside_links(tmp_path):
    for url, word in (("https://192.168.1.20", "Home Wi-Fi"), ("https://box.tail0000.ts.net:8448", "Tailscale")):
        client, fake, app = make(tmp_path / word.replace(" ", ""), public_url=url)
        about = client.get("/circles", headers={"x-api-key": ADULT}).json()
        assert about["others"]["available"] is False and word in about["others"]["reason"]
        r = share(client, fake)
        assert r.status_code == 409 and word in r.json()["detail"]


def test_switch_off_means_no_routes(tmp_path):
    client, fake, app = make(tmp_path, on=False)
    assert client.get("/circles", headers={"x-api-key": ADULT}).status_code == 404
    assert share(client, fake).status_code in (404, 405)
    assert client.get("/s/" + "A" * 43).status_code == 404
    assert client.get("/family/me", headers={"x-api-key": ADULT}).status_code == 200     # the family works as before
    assert not (tmp_path / "shares").exists()
    tables = {r[0] for r in app.state.db.r.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
    assert "shares" not in tables


def test_unknown_or_malformed_tokens_get_the_same_404(env):
    client, fake, app = env
    a = client.get("/s/" + "A" * 43)
    b = client.get("/s/short")
    assert a.status_code == b.status_code == 404 and a.text == b.text
    assert a.headers["referrer-policy"] == "no-referrer"


def test_restart_forgets_links_being_prepared(tmp_path):
    client, fake, app = make(tmp_path)
    with app.state.db.tx() as c:
        c.execute("INSERT INTO shares (token_hash, owner_id, circle, policy, title, state, expires_at, created_at) "
                  "VALUES ('x', 'u-adult', 'others', ?, '', 'preparing', 9999999999, 1)", (json.dumps({}),))
    (tmp_path / "shares" / "999").mkdir()
    client2, _, app2 = make(tmp_path)
    assert app2.state.db.r.execute("SELECT state FROM shares WHERE token_hash = 'x'").fetchone()["state"] == "failed"
    assert not (tmp_path / "shares" / "999").exists()
