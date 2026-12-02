"""Photo frames ("Grandparents mode"): a frame-only key, only what the family TV may show, night hours, hearts."""
import httpx
import pytest
from fastapi.testclient import TestClient

from bippic_server import frames
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app
from test_tv import ADMIN_KEY, IDS, FakeImmich

KID_KEY = "key-kid"
ALBUM = "a1b2c3d4-0000-4000-8000-000000000000"


class FrameImmich(FakeImmich):
    """The TV test's Immich, plus a kid and one album (photos 1 and 3) the admin can see."""

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path, key = request.url.path, request.headers.get("x-api-key")
        assert not (key or "").startswith("frame-"), "a frame key must never reach Immich"
        if path == "/api/users/me" and key == KID_KEY:
            return httpx.Response(200, json={"id": "u-kid", "email": "kid@example.org", "name": "Cy"})
        if key == ADMIN_KEY and path == f"/api/albums/{ALBUM}":
            return httpx.Response(200, json={"albumName": "Summer at Grandma's"})
        if key == ADMIN_KEY and path.startswith("/api/albums/"):
            return httpx.Response(404)
        if key == ADMIN_KEY and path == "/api/search/metadata":
            import json
            assert json.loads(request.content)["albumIds"] == [ALBUM]
            return httpx.Response(200, json={"assets": {"items": [{"id": IDS["1"]}, {"id": IDS["3"]}], "nextPage": None}})
        return super().__call__(request)


ME = {"x-api-key": ADMIN_KEY}


@pytest.fixture()
def env(tmp_path):
    fake = FrameImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin", pocket_url="http://pocket",
                       pocket_api_key="p", pocket_public_url="https://auth", public_url="https://photos.example.org",
                       admin_email="massi@example.org", tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(fake)))
    app = create_app(tmp_path, "a" * 40, cfg)
    client = TestClient(app)
    app.state.tv.sync_once()           # photos 1, 3, 5 on the family TV (2: screenshot, 4: blurry burst)
    return client, app


def add(client, **kw) -> dict:
    body = {"name": "Grandma's tablet", "place": "away", **kw}
    r = client.post("/family/frames", json=body, headers=ME)
    assert r.status_code == 200, r.text
    return r.json()


def link(client, code: str) -> dict:
    r = client.post("/family/frameapp/link", json={"code": code, "device": "Lenovo Tab"})
    assert r.status_code == 200, r.text
    return {"x-api-key": r.json()["frame_key"]}


def shown(client, fk) -> set:
    f = client.get("/family/frameapp/feed", headers=fk).json()
    return {i["id"] for i in f["recent"] + f["memories"]}


def test_frame_key_reads_the_frame_feed_and_posts_hearts_only(env):
    client, app = env
    new = add(client)
    assert new["link"].startswith("bippic://frame?s=https%3A%2F%2Fphotos.example.org&c=") and len(new["code"]) == 10
    assert new["reach"]["remote"] is True and new["reach"]["note"] is None
    fk = link(client, new["code"])
    assert fk["x-api-key"].startswith("frame-") and len(fk["x-api-key"]) > 40
    # The code works once.
    assert client.post("/family/frameapp/link", json={"code": new["code"]}).status_code == 404

    assert shown(client, fk) == {IDS["1"], IDS["3"], IDS["5"]}
    assert client.get(f"/family/frameapp/photo/{IDS['1']}", headers=fk).status_code == 200
    assert client.post(f"/family/frameapp/heart/{IDS['1']}", headers=fk).status_code == 200

    # Nothing else opens with it: family routes (403, never sent to Immich), TV routes, the vault, circles.
    for method, path in [("GET", "/family/me"), ("GET", "/family/members"), ("GET", "/family/frames"),
                         ("POST", "/family/frames"), ("GET", "/family/tv-hidden"), ("POST", "/family/tv-hide"),
                         ("GET", "/family/privacy"), ("GET", "/family/frames/hearts"), ("GET", f"/family/frames/hearts/{IDS['1']}"),
                         ("POST", "/family/tv-cast"), ("GET", "/family/app/BipPic.apk")]:
        r = client.request(method, path, headers=fk, json={})
        assert r.status_code == 403, (path, r.status_code)
    assert client.get("/family/tvapp/feed", headers={"x-tv-token": fk["x-api-key"]}).status_code == 401
    assert client.get("/me", headers={"Authorization": "Bearer " + fk["x-api-key"]}).status_code == 401
    # And a family member's key is not a frame key.
    assert client.get("/family/frameapp/feed", headers=ME).status_code == 401
    assert client.get("/family/frameapp/feed").status_code == 401


def test_remove_revokes_at_once_and_a_new_device_replaces_the_old(env):
    client, app = env
    new = add(client)
    old = link(client, new["code"])
    code = client.post(f"/family/frames/{new['id']}/code", headers=ME).json()["code"]
    tablet = link(client, code)
    assert client.get("/family/frameapp/feed", headers=old).status_code == 401      # one device per frame
    assert client.get("/family/frameapp/feed", headers=tablet).status_code == 200
    listed = client.get("/family/frames", headers=ME).json()["frames"]
    assert listed[0]["linked"] is True and listed[0]["device"] == "tablet · Lenovo Tab" and listed[0]["last_seen"]
    assert client.delete(f"/family/frames/{new['id']}", headers=ME).status_code == 200
    assert client.get("/family/frameapp/feed", headers=tablet).status_code == 401
    assert client.get(f"/family/frameapp/photo/{IDS['1']}", headers=tablet).status_code == 401
    assert client.post(f"/family/frameapp/heart/{IDS['1']}", headers=tablet).status_code == 401
    assert client.get("/family/frames", headers=ME).json()["frames"] == []


def test_hidden_from_the_family_tv_never_reaches_a_frame(env):
    client, app = env
    fk = link(client, add(client)["code"])
    client.post("/family/tv-hide", json={"asset_ids": [IDS["5"]], "label": "1 photo"}, headers=ME)
    assert IDS["5"] not in shown(client, fk)
    assert client.get(f"/family/frameapp/photo/{IDS['5']}", headers=fk).status_code == 404
    assert client.post(f"/family/frameapp/heart/{IDS['5']}", headers=fk).status_code == 404
    # Automatic exceptions too (screenshot, blurry): not even asked for by id.
    assert client.get(f"/family/frameapp/photo/{IDS['2']}", headers=fk).status_code == 404
    # An album only narrows what the TV may show: photo 1 and 3 are in it; hiding 3 from the TV hides it here too.
    only = link(client, add(client, family=False, albums=[ALBUM])["code"])
    assert shown(client, only) == {IDS["1"], IDS["3"]}
    client.post("/family/tv-hide", json={"asset_ids": [IDS["3"]], "label": "1 photo"}, headers=ME)
    assert shown(client, only) == {IDS["1"]}
    assert client.get(f"/family/frameapp/photo/{IDS['5']}", headers=only).status_code == 404


def test_choosing_what_it_shows(env):
    client, app = env
    assert client.post("/family/frames", json={"name": "X", "family": False}, headers=ME).status_code == 422
    assert client.post("/family/frames", json={"name": "X", "albums": ["a0000000-0000-4000-8000-00000000dead"]},
                       headers=ME).status_code == 404                  # an album the caller can't see
    new = add(client, family=True, albums=[ALBUM])
    f = client.get("/family/frames", headers=ME).json()["frames"][0]
    assert f["family"] is True and f["albums"] == [{"id": ALBUM, "name": "Summer at Grandma's"}] and f["mine"] is True
    assert client.put(f"/family/frames/{new['id']}", json={"family": False, "albums": []}, headers=ME).status_code == 422
    assert client.put(f"/family/frames/{new['id']}", json={"family": False, "name": "Grandpa's TV"}, headers=ME).status_code == 200
    f = client.get("/family/frames", headers=ME).json()["frames"][0]
    assert f["name"] == "Grandpa's TV" and f["family"] is False


def test_night_hours(env):
    client, app = env
    assert client.post("/family/frames", json={"name": "X", "night_from": 22 * 60}, headers=ME).status_code == 422
    assert client.post("/family/frames", json={"name": "X", "night_from": 600, "night_to": 600}, headers=ME).status_code == 422
    assert client.post("/family/frames", json={"name": "X", "night_from": 1440, "night_to": 60}, headers=ME).status_code == 422
    new = add(client, night_from=22 * 60, night_to=7 * 60)
    fk = link(client, new["code"])
    night = client.get("/family/frameapp/feed", headers=fk).json()["night"]
    assert night == {"from": "22:00", "to": "07:00", "from_min": 1320, "to_min": 420}
    # Changed from the phone, never on the frame.
    assert client.put(f"/family/frames/{new['id']}", json={"night_from": 21 * 60 + 30, "night_to": 8 * 60}, headers=ME).status_code == 200
    assert client.get("/family/frameapp/feed", headers=fk).json()["night"]["from"] == "21:30"
    assert client.put(f"/family/frames/{new['id']}", json={"no_night": True}, headers=ME).status_code == 200
    assert client.get("/family/frameapp/feed", headers=fk).json()["night"] is None
    # The rule the frames apply: across midnight, and a plain daytime span.
    assert frames.is_night(23 * 60, 1320, 420) and frames.is_night(3 * 60, 1320, 420) and frames.is_night(1320, 1320, 420)
    assert not frames.is_night(420, 1320, 420) and not frames.is_night(12 * 60, 1320, 420)
    assert frames.is_night(13 * 60, 12 * 60, 14 * 60) and not frames.is_night(14 * 60, 12 * 60, 14 * 60)
    assert not frames.is_night(0, None, None) and not frames.is_night(0, 60, 60)


def test_hearts_are_seen_by_the_family(env):
    client, app = env
    fk = link(client, add(client, name="Grandma's TV")["code"])
    feed = client.get("/family/frameapp/feed", headers=fk).json()
    assert feed["name"] == "Grandma's TV" and all(not i["loved"] for i in feed["recent"])
    assert client.post(f"/family/frameapp/heart/{IDS['3']}", headers=fk).status_code == 200
    assert client.post(f"/family/frameapp/heart/{IDS['3']}", headers=fk).status_code == 200      # once per photo
    loved = [i for i in client.get("/family/frameapp/feed", headers=fk).json()["recent"] if i["loved"]]
    assert [i["id"] for i in loved] == [IDS["3"]]
    # In the photo's details, for every family member (a kid too).
    for key in (ADMIN_KEY, KID_KEY):
        r = client.get(f"/family/frames/hearts/{IDS['3']}", headers={"x-api-key": key}).json()
        assert [x["frame"] for x in r] == ["Grandma's TV"]
    # A quiet count for the photo's owner, gone once seen.
    mine = client.get("/family/frames/hearts", headers=ME).json()
    assert mine["new"] == 1 and mine["hearts"][0]["asset_id"] == IDS["3"] and mine["hearts"][0]["frame"] == "Grandma's TV"
    assert client.get("/family/frames/hearts", headers={"x-api-key": KID_KEY}).json() == {"hearts": [], "new": 0}
    client.post("/family/frames/hearts/seen", headers=ME)
    assert client.get("/family/frames/hearts", headers=ME).json()["new"] == 0


def test_kids_ask_a_parent_and_the_privacy_check_lists_frames(env):
    client, app = env
    kid = {"x-api-key": KID_KEY}
    client.get("/family/me", headers=kid)
    with app.state.db.tx() as c:
        c.execute("UPDATE members SET role = 'kid' WHERE immich_id = 'u-kid'")
    assert client.post("/family/frames", json={"name": "X"}, headers=kid).status_code == 403
    assert client.get("/family/frames", headers=kid).status_code == 403
    add(client, name="Grandma's TV")
    add(client, name="Grandpa's tablet")
    assert client.get("/family/privacy", headers=ME).json()["people"]["frames"] == ["Grandma's TV", "Grandpa's tablet"]
    assert "frames" not in client.get("/family/privacy", headers=kid).json()["people"]


def test_a_tv_linked_as_a_frame(env):
    client, app = env
    new = add(client, name="Grandma's TV")
    start = client.post("/family/tv-pair", json={"tv_name": "Fire TV"}).json()
    assert client.post(f"/family/frames/{new['id']}/tv/{start['code']}", headers=ME).status_code == 200
    st = client.get(f"/family/tv-pair/{start['code']}?secret={start['secret']}").json()
    assert st["status"] == "linked" and st["kind"] == "frame" and st["name"] == "Grandma's TV"
    fk = {"x-api-key": st["token"]}
    assert shown(client, fk) == {IDS["1"], IDS["3"], IDS["5"]}
    assert client.get("/family/tvapp/feed", headers={"x-tv-token": st["token"]}).status_code == 401   # not a family TV
    # Handed over once.
    assert client.get(f"/family/tv-pair/{start['code']}?secret={start['secret']}").status_code == 404
    assert client.get("/family/frames", headers=ME).json()["frames"][0]["device"] == "tv · Fire TV"


def test_home_wifi_only_says_a_frame_elsewhere_needs_tailscale_or_a_domain(tmp_path):
    fake = FrameImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin", pocket_url="http://pocket",
                       pocket_api_key="p", pocket_public_url="https://auth", public_url="https://192.168.1.20:8443",
                       admin_email="massi@example.org", tv_sync=False, tls_fingerprint="ab" * 32,
                       client=httpx.Client(transport=httpx.MockTransport(fake)))
    client = TestClient(create_app(tmp_path, "a" * 40, cfg))
    r = client.post("/family/frames", json={"name": "Grandma's tablet", "place": "away"}, headers=ME).json()
    assert r["reach"] == {"access": "home_wifi", "remote": False, "note": frames.REMOTE_NOTE}
    assert r["link"].endswith("&fp=" + "ab" * 32)       # the tablet pins the home server's certificate
