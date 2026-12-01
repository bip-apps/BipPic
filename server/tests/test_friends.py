"""Circles step 2: Friends (friends.py). Friends are invited like adults, approved by the admin, get a BipPic-only
key (never an Immich account), and see only cleaned copies of what adults share with Friends."""
import io
import json
import re
import uuid

import httpx
import pytest
from fastapi.routing import APIRoute
from fastapi.testclient import TestClient
from PIL import Image

from bippic_server import friends as friends_mod
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app
from test_circles import LEAKS, dirty_jpeg

ADMIN, ADULT, ADULT2, KID = "key-admin", "key-adult", "key-adult2", "key-kid"


class FakeImmich:
    """Immich as each person sees it: their assets (with Immich's own place names) and albums."""

    def __init__(self):
        self.users = {ADMIN: {"id": "u-admin", "email": "admin@example.org", "name": "Ana Admin"},
                      ADULT: {"id": "u-adult", "email": "bo@example.org", "name": "Bo Bear"},
                      ADULT2: {"id": "u-adult2", "email": "di@example.org", "name": "Di Dot"},
                      KID: {"id": "u-kid", "email": "kid@example.org", "name": "Cy"}}
        self.assets, self.albums = {}, {}
        self.seen_keys = []
        self.paths = []
        self.original = dirty_jpeg(3000, 1500)

    def add(self, owner="u-adult", kind="IMAGE", album=None, city="Lyon", country="France") -> str:
        aid = str(uuid.uuid4())
        self.assets[aid] = {"id": aid, "ownerId": owner, "type": kind, "fileCreatedAt": "2024-05-06T07:08:09.000Z",
                            "exifInfo": {"city": city, "state": "Auvergne-Rhone-Alpes", "country": country,
                                         "latitude": 45.7640, "longitude": 4.8357, "make": "SecretCam",
                                         "dateTimeOriginal": "2024-05-06T07:08:09.000Z"}}
        if album:
            self.albums.setdefault(album, []).append(aid)
        return aid

    def handler(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        key = request.headers.get("x-api-key")
        self.seen_keys.append(key)
        self.paths.append(str(request.url))
        if path == "/api/users/me":
            u = self.users.get(key)
            return httpx.Response(200, json=u) if u else httpx.Response(401)
        if key not in self.users:
            return httpx.Response(401)
        if path == "/api/search/metadata":
            body = json.loads(request.content)
            ids = self.albums.get(body["albumIds"][0])
            if ids is None:
                return httpx.Response(400)
            return httpx.Response(200, json={"assets": {"items": [self.assets[a] for a in ids], "nextPage": None}})
        m = re.fullmatch(r"/api/assets/([0-9a-f-]{36})(/.*)?", path)
        if m:
            a = self.assets.get(m.group(1))
            if a is None or a["ownerId"] != self.users[key]["id"]:
                return httpx.Response(400, json={"message": "no access"})
            if m.group(2) is None:
                return httpx.Response(200, json=a)
            if m.group(2) == "/original":
                return httpx.Response(200, content=self.original)
            if m.group(2) == "/thumbnail":
                return httpx.Response(200, content=dirty_jpeg(1440, 720))
        return httpx.Response(404)


def make(tmp_path, on=True):
    fake = FakeImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url="https://photos.example.org", admin_email="admin@example.org", tv_sync=False,
                       circles=on, circles_background=False, client=httpx.Client(transport=httpx.MockTransport(fake.handler)))
    app = create_app(tmp_path, "a" * 40, cfg)
    client = TestClient(app, base_url="https://testserver")
    for k in (ADMIN, ADULT, ADULT2, KID):
        client.get("/family/me", headers=h(k))
    client.put("/family/members/u-kid", json={"role": "kid"}, headers=h(ADMIN))
    return client, fake, app


def h(key):
    return {"x-api-key": key}


@pytest.fixture()
def env(tmp_path):
    return make(tmp_path)


def code_of(url: str) -> str:
    return url.rsplit("/join/", 1)[1]


def invite_friend(client, key=ADMIN, name="Fred Friend"):
    return client.post("/family/invites", json={"name": name, "role": "friend"}, headers=h(key))


def new_friend(client, name="Fred Friend", key=ADMIN) -> dict:
    """A friend invited by [key] (approved by the admin when needed) and their phone's key."""
    code = code_of(invite_friend(client, key, name).json()["url"])
    out = client.post(f"/join/{code}/friend", json={"device": "Pixel"}).json()
    if out["status"] == "pending":
        client.post(f"/family/requests/{out['request_id']}/approve", headers=h(ADMIN))
        out = client.post(f"/join/requests/{out['request_id']}/friend", json={"secret": out["secret"], "device": "Pixel"}).json()
    return out


def share(client, fake, key=ADULT, n=2, to="all", **kw):
    ids = [fake.add(owner=fake.users[key]["id"]) for _ in range(n)]
    return client.post("/friends/shares", json={"asset_ids": ids, "to": to, **kw}, headers=h(key))


# ---------- joining ----------

def test_admin_invites_a_friend_who_signs_in_at_once(env):
    client, fake, app = env
    inv = invite_friend(client).json()
    assert inv["approved"]
    code = code_of(inv["url"])
    assert client.get(f"/join/{code}/about").json() == {"kid": False, "name": "Fred Friend", "friend": True}
    page = client.get(f"/join/{code}").text
    assert "as a friend" in page and "No email, no password" in page
    # The email form refuses a friend invite (no email for friends).
    assert client.post(f"/join/{code}", json={"name": "x", "email": "x@example.org"}).status_code == 409
    r = client.post(f"/join/{code}/friend", json={"device": "Pixel 8"})
    assert r.status_code == 200 and r.headers["cache-control"] == "no-store"
    out = r.json()
    assert out["status"] == "signed_in" and out["friend_key"].startswith("friend-") and out["from"] == "Ana"
    me = client.get("/friends/me", headers=h(out["friend_key"])).json()
    assert me == {"name": "Fred Friend", "from": "Ana", "role": "friend"}
    # No Immich account, no Pocket ID user, and the key was never shown to Immich.
    assert not any("/api/admin/users" in p for p in fake.paths) and out["friend_key"] not in fake.seen_keys
    # Stored hashed only.
    assert out["friend_key"].encode() not in (app.state.db.conn.execute("SELECT group_concat(key_hash) FROM friend_devices")
                                              .fetchone()[0] or "").encode()
    assert client.post(f"/join/{code}/friend", json={"device": "Other"}).status_code == 404          # once only
    # Listed apart from the family.
    assert [f["name"] for f in client.get("/family/friends", headers=h(ADULT)).json()] == ["Fred Friend"]
    assert "Fred" not in client.get("/family/members", headers=h(ADULT)).text


def test_an_adults_friend_invite_waits_for_the_admin(env):
    client, fake, app = env
    inv = invite_friend(client, ADULT, "Gus").json()
    assert not inv["approved"]
    code = code_of(inv["url"])
    out = client.post(f"/join/{code}/friend", json={"device": "Pixel"}).json()
    assert out["status"] == "pending"
    rid, secret = out["request_id"], out["secret"]
    assert client.get(f"/join/requests/{rid}", params={"secret": secret}).json()["friend"] is True
    assert client.post(f"/join/requests/{rid}/friend", json={"secret": secret}).status_code == 409     # not yet
    reqs = client.get("/family/requests", headers=h(ADMIN)).json()
    assert reqs[0]["friend"] is True and reqs[0]["role"] == "friend" and reqs[0]["email"] == ""
    assert client.post(f"/family/requests/{rid}/approve", headers=h(ADULT)).status_code == 403        # admin only
    assert client.post(f"/family/requests/{rid}/approve", headers=h(ADMIN)).json()["ok"]
    got = client.post(f"/join/requests/{rid}/friend", json={"secret": secret, "device": "Pixel"}).json()
    assert got["status"] == "signed_in" and got["from"] == "Bo"
    assert client.post(f"/join/requests/{rid}/friend", json={"secret": secret}).status_code == 409    # once
    assert client.post(f"/join/requests/{rid}/password", json={"secret": secret, "password": "x" * 12}).status_code == 409
    assert client.get("/friends/me", headers=h(got["friend_key"])).status_code == 200


def test_a_friends_new_phone(env):
    client, fake, app = env
    f = new_friend(client, key=ADULT)
    inv = client.post(f"/family/friends/{f['friend_id']}/sign-in-code", headers=h(ADULT2))
    assert inv.status_code == 403                                     # not who invited them
    inv = client.post(f"/family/friends/{f['friend_id']}/sign-in-code", headers=h(ADULT)).json()
    second = client.post(f"/join/{code_of(inv['url'])}/friend", json={"device": "Tablet"}).json()
    assert second["friend_id"] == f["friend_id"] and second["friend_key"] != f["friend_key"]
    assert client.get("/family/friends", headers=h(ADULT)).json()[0]["phones"] == 2


# ---------- a friend reaches the friend gateway, nothing else ----------

FRIEND_ROUTES = {"/friends/me", "/friends/albums", "/friends/albums/{sid}", "/friends/albums/{sid}/p/{n}.jpg",
                 "/friends/albums/{sid}/p/{n}/like", "/friends/albums/{sid}/comments"}


def test_a_friend_cannot_reach_any_other_route(env):
    client, fake, app = env
    f = new_friend(client)
    key = f["friend_key"]
    anon = TestClient(app, base_url="https://testserver")
    # The family's "who is calling" (an Immich key): every route that depends on it, even through admin().
    member_fn = next(r for r in app.routes if getattr(r, "path", "") == "/family/me").dependant.dependencies[0].call
    checked, family_checked = 0, [0]
    for route in app.routes:
        if not isinstance(route, APIRoute) or route.path in FRIEND_ROUTES:
            continue
        path = re.sub(r"\{(\w+)\}", lambda m: "1" if m.group(1) in ("sid", "rid", "n", "person_id", "device_id",
                                                                       "album_id", "file_id", "phone_id", "tv_id", "rid")
                      else "x", route.path)
        for method in route.methods:
            if method == "HEAD":
                continue
            friend_r = client.request(method, path, headers={"x-api-key": key, "Authorization": f"Bearer {key}"}, json={})
            nobody = anon.request(method, path, json={})
            checked += 1
            # A friend never gets more than someone with no key at all...
            if friend_r.status_code < 400:
                assert nobody.status_code == friend_r.status_code, (method, route.path, friend_r.status_code)
            # ...and every family route says no.
            needs_member = any(d.call is member_fn for d in _all_deps(route.dependant))
            family_checked[0] += needs_member
            if needs_member:
                assert friend_r.status_code == 403, (method, route.path, friend_r.status_code, friend_r.text)
    assert checked > 60 and family_checked[0] > 30
    assert key not in fake.seen_keys                      # never sent to Immich


def _all_deps(dep):
    for d in dep.dependencies:
        yield d
        yield from _all_deps(d)


def test_family_keys_are_not_friend_keys(env):
    client, fake, app = env
    assert client.get("/friends/albums", headers=h(ADULT)).status_code == 401
    assert client.get("/friends/me").status_code == 401


# ---------- what friends get ----------

def test_friends_preset_size_no_gps_no_camera_town_caption(env, tmp_path):
    client, fake, app = env
    f = new_friend(client)
    r = share(client, fake, title="Holidays")
    assert r.status_code == 200, r.text
    out = r.json()
    assert out["state"] == "active" and out["count"] == 2 and out["policy"]["max_px"] == 2048 and out["policy"]["gps"] == "city"
    assert any("/original" in p for p in fake.paths)          # sharper than the 1440 px preview

    albums = client.get("/friends/albums", headers=h(f["friend_key"])).json()
    assert [(a["title"], a["from"], a["download"], a["comments"], a["cover"]) for a in albums] == [("Holidays", "Bo", False, True, 0)]
    a = client.get(f"/friends/albums/{out['id']}", headers=h(f["friend_key"])).json()
    assert a["from"] == "Bo" and "Bear" not in json.dumps(a)                 # the sharer's first name only
    item = a["items"][0]
    assert item["date"] == "2024-05-06" and item["place"] == "Lyon, France"
    assert "45.76" not in json.dumps(a) and "asset" not in json.dumps(a)     # no coordinates, no Immich ids
    pic = client.get(f"/friends/albums/{out['id']}/p/0.jpg", headers=h(f["friend_key"]))
    assert pic.status_code == 200 and pic.headers["content-disposition"] == "inline"
    im = Image.open(io.BytesIO(pic.content))
    assert max(im.size) == 2048 and im.size == (1024, 2048)                 # orientation applied, 2048 px
    exif = im.getexif()
    assert exif.get_ifd(0x8769).get(36867) == "2024:05:06 07:08:09"          # date kept
    assert not exif.get_ifd(0x8825) and 271 not in exif and 272 not in exif  # no GPS, no camera
    for leak in LEAKS:
        if leak not in (b"Exif", b"2024:05:06"):
            assert leak not in pic.content, leak
    # View only: no download unless the sharer allowed it.
    assert client.get(f"/friends/albums/{out['id']}/p/0.jpg?download=1", headers=h(f["friend_key"])).status_code == 403
    dl = share(client, fake, download=True).json()
    got = client.get(f"/friends/albums/{dl['id']}/p/0.jpg?download=1", headers=h(f["friend_key"]))
    assert got.status_code == 200 and got.headers["content-disposition"].startswith("attachment")
    # Encrypted at rest.
    files = sorted((tmp_path / "friends").rglob("*.enc"))
    assert len(files) == 4 and all(not p.read_bytes().startswith(b"\xff\xd8") for p in files)
    assert client.get(f"/friends/albums/{out['id']}/p/9.jpg", headers=h(f["friend_key"])).status_code == 404


def test_looser_than_friends_is_refused(env):
    client, fake, app = env
    for extra in ({"overrides": {"max_px": 4000}}, {"overrides": {"gps": "exact"}}, {"overrides": {"camera": True}},
                  {"overrides": {"people": True}}, {"expiry_days": 365}):
        assert share(client, fake, **extra).status_code == 422, extra
    assert share(client, fake, overrides={"max_px": 1280}).json()["policy"]["max_px"] == 1280
    assert share(client, fake, expiry_days=7).json()["expires_at"] is not None


def test_all_friends_or_chosen_friends(env):
    client, fake, app = env
    a, b = new_friend(client, "Al"), new_friend(client, "Bea")
    only_a = share(client, fake, to=[a["friend_id"]]).json()
    everyone = share(client, fake).json()
    assert {x["id"] for x in client.get("/friends/albums", headers=h(a["friend_key"])).json()} == {only_a["id"], everyone["id"]}
    assert {x["id"] for x in client.get("/friends/albums", headers=h(b["friend_key"])).json()} == {everyone["id"]}
    assert client.get(f"/friends/albums/{only_a['id']}", headers=h(b["friend_key"])).status_code == 404
    assert client.get(f"/friends/albums/{only_a['id']}/p/0.jpg", headers=h(b["friend_key"])).status_code == 404
    # "All friends" includes friends who join later.
    c = new_friend(client, "Cal")
    assert [x["id"] for x in client.get("/friends/albums", headers=h(c["friend_key"])).json()] == [everyone["id"]]
    assert share(client, fake, to=["f-0000000000000000"]).status_code == 422
    lst = client.get("/friends/shares", headers=h(ADULT)).json()
    mine = next(s for s in lst if s["id"] == only_a["id"])
    assert not mine["everyone"] and [t["name"] for t in mine["to"]] == ["Al"]


def test_removing_a_friend_revokes_at_once(env):
    client, fake, app = env
    f = new_friend(client, key=ADULT)
    s = share(client, fake, to=[f["friend_id"]]).json()
    client.post(f"/friends/albums/{s['id']}/comments", json={"text": "Nice!"}, headers=h(f["friend_key"]))
    assert client.delete(f"/family/friends/{f['friend_id']}", headers=h(ADULT2)).status_code == 403
    assert client.delete(f"/family/friends/{f['friend_id']}", headers=h(KID)).status_code == 403
    assert client.delete(f"/family/friends/{f['friend_id']}", headers=h(ADULT)).json()["ok"]
    assert client.get("/friends/albums", headers=h(f["friend_key"])).status_code == 401
    assert client.get(f"/friends/albums/{s['id']}/p/0.jpg", headers=h(f["friend_key"])).status_code == 401
    assert client.get("/family/friends", headers=h(ADMIN)).json() == []
    act = client.get(f"/friends/shares/{s['id']}/activity", headers=h(ADULT)).json()
    assert act["comments"] == [] and act["views"] == []                   # their traces go with them
    # The admin can remove anyone's friend.
    g = new_friend(client, "Gil", key=ADULT)
    assert client.delete(f"/family/friends/{g['friend_id']}", headers=h(ADMIN)).json()["ok"]


def test_kids_cannot_share_with_friends(env):
    client, fake, app = env
    assert client.get("/circles", headers=h(KID)).json()["friends"] == {"available": False,
                                                                        "reason": "Ask a parent: kids can't share outside the family."}
    assert client.get("/circles", headers=h(ADULT)).json()["friends"]["available"] is True
    r = share(client, fake, key=KID)
    assert r.status_code == 403 and "Ask a parent" in r.json()["detail"]
    assert invite_friend(client, KID).status_code == 403
    assert client.get("/family/friends", headers=h(KID)).status_code == 403


def test_only_own_photos_and_albums(env):
    client, fake, app = env
    f = new_friend(client)
    theirs = fake.add(owner="u-admin")
    mine = fake.add()
    r = client.post("/friends/shares", json={"asset_ids": [mine, theirs]}, headers=h(ADULT))
    assert r.status_code == 403 and "your own photos" in r.json()["detail"]
    alb = str(uuid.uuid4())
    fake.add(album=alb)
    fake.add(album=alb, kind="VIDEO")
    other = fake.add(owner="u-admin", album=alb)
    fake.assets[other]["ownerId"] = "u-admin"
    r = client.post("/friends/shares", json={"album_id": alb, "title": "Trip"}, headers=h(ADULT)).json()
    assert r["count"] == 1 and r["videos_left_out"] == 1 and r["not_yours_left_out"] == 1
    # Update: the album's new photos are added, removed ones go.
    fake.add(album=alb)
    up = client.post(f"/friends/shares/{r['id']}/update", headers=h(ADULT)).json()
    assert up == {"added": 1, "removed": 0}
    assert len(client.get(f"/friends/albums/{r['id']}", headers=h(f["friend_key"])).json()["items"]) == 2
    first = fake.albums[alb][0]
    fake.albums[alb].remove(first)
    assert client.post(f"/friends/shares/{r['id']}/update", headers=h(ADULT)).json() == {"added": 0, "removed": 1}
    items = client.get(f"/friends/albums/{r['id']}", headers=h(f["friend_key"])).json()["items"]
    assert [i["n"] for i in items] == [1]
    assert client.post(f"/friends/shares/{r['id']}/update", headers=h(ADMIN)).status_code == 409     # not theirs
    assert client.post("/friends/shares", json={"asset_ids": [fake.add(kind="VIDEO")]}, headers=h(ADULT)).status_code == 422


def test_owner_sees_views_likes_and_comments(env):
    client, fake, app = env
    a, b = new_friend(client, "Al Alpha"), new_friend(client, "Bea Beta")
    s = share(client, fake).json()
    client.get(f"/friends/albums/{s['id']}", headers=h(a["friend_key"]))
    client.get(f"/friends/albums/{s['id']}", headers=h(a["friend_key"]))
    assert client.post(f"/friends/albums/{s['id']}/p/0/like", headers=h(a["friend_key"])).json() == {"liked": True, "likes": 1}
    assert client.post(f"/friends/albums/{s['id']}/comments", json={"text": "Lovely"}, headers=h(a["friend_key"])).json()["ok"]
    assert client.post(f"/friends/shares/{s['id']}/comments", json={"text": "Thanks"}, headers=h(ADULT)).json()["ok"]
    assert client.post(f"/friends/albums/{s['id']}/comments", json={"text": "x" * 281}, headers=h(a["friend_key"])).status_code == 422
    lst = client.get("/friends/shares", headers=h(ADULT)).json()[0]
    assert [(v["name"], v["count"]) for v in lst["views"]] == [("Al Alpha", 2)] and lst["likes"] == 1 and lst["comments"] == 2
    act = client.get(f"/friends/shares/{s['id']}/activity", headers=h(ADULT)).json()
    assert [(c["by"], c["text"]) for c in act["comments"]] == [("Al Alpha", "Lovely"), ("Bo", "Thanks")]
    assert act["likes"] == [{"n": 0, "count": 1}]
    # Another friend sees the comment, never the other friend's name.
    seen = client.get(f"/friends/albums/{s['id']}", headers=h(b["friend_key"])).json()
    assert [(c["by"], c["text"]) for c in seen["comments"]] == [("A friend", "Lovely"), ("Bo", "Thanks")]
    assert "Al" not in json.dumps(seen) and seen["items"][0]["likes"] == 1 and seen["items"][0]["liked"] is False
    mine = client.get(f"/friends/albums/{s['id']}", headers=h(a["friend_key"])).json()
    assert mine["comments"][0]["by"] == "You" and mine["items"][0]["liked"] is True
    # Someone else's shares: not visible to another adult; the admin sees them all.
    assert client.get(f"/friends/shares/{s['id']}/activity", headers=h(ADULT2)).status_code == 404
    assert len(client.get("/friends/shares", headers=h(ADMIN)).json()) == 1


def test_stop_stop_all_and_expiry(env, tmp_path, monkeypatch):
    client, fake, app = env
    f = new_friend(client)
    s1, s2 = share(client, fake).json(), share(client, fake).json()
    s3 = share(client, fake, key=ADMIN, expiry_days=1).json()
    assert client.delete(f"/friends/shares/{s1['id']}", headers=h(ADULT)).json()["ok"]
    assert client.get(f"/friends/albums/{s1['id']}", headers=h(f["friend_key"])).status_code == 404
    assert not (tmp_path / "friends" / str(s1["id"])).exists()
    assert client.post("/friends/shares/stop-all", headers=h(ADULT)).json()["stopped"] == 1
    assert [x["id"] for x in client.get("/friends/albums", headers=h(f["friend_key"])).json()] == [s3["id"]]
    later = friends_mod.now() + 86400 + 1
    monkeypatch.setattr(friends_mod, "now", lambda: later)
    assert client.get("/friends/albums", headers=h(f["friend_key"])).json() == []
    states = {x["id"]: x["state"] for x in client.get("/friends/shares", headers=h(ADMIN)).json()}
    assert states == {s1["id"]: "stopped", s2["id"]: "stopped", s3["id"]: "expired"}
    assert not list((tmp_path / "friends").rglob("*.enc"))


def test_circles_off_no_friends_at_all(tmp_path):
    client, fake, app = make(tmp_path, on=False)
    assert invite_friend(client).status_code == 422
    assert client.get("/friends/albums", headers=h("anything")).status_code == 404
    assert client.get("/family/friends", headers=h(ADULT)).status_code == 404
    assert client.post("/join/x/friend", json={}).status_code in (404, 405)
    tables = {r[0] for r in app.state.db.r.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
    assert not {t for t in tables if t.startswith("friend")}
    assert not (tmp_path / "friends").exists()
    assert client.get("/family/me", headers=h(ADULT)).status_code == 200
