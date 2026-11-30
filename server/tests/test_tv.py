"""The family TV: everything except the exceptions, enforced by the server."""
import io
import json

import httpx
import numpy as np
import pytest
from PIL import Image
from fastapi.testclient import TestClient

from bippic_server.family import FamilyConfig
from bippic_server.main import create_app

ADMIN_KEY = "key-admin"
TV_KEY = "tv-secret"
IDS = {n: f"0000000{n}-0000-4000-8000-000000000000" for n in "12345"}
PEOPLE = {k: f"p000000{i}-0000-4000-8000-000000000000".replace("p", "a") for i, k in enumerate(["amina", "yanis", "hidden", "unnamed"])}


def png(sharp: bool) -> bytes:
    if sharp:
        a = (np.indices((64, 64)).sum(axis=0) % 2 * 255).astype(np.uint8)      # checkerboard: very sharp
    else:
        a = np.full((64, 64), 128, np.uint8)                                   # flat: blurry
    b = io.BytesIO(); Image.fromarray(a).save(b, "PNG"); return b.getvalue()


class FakeImmich:
    def __init__(self):
        self.partner_updates = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path, key = request.url.path, request.headers.get("x-api-key")
        body = json.loads(request.content) if request.content else {}
        if path == "/api/users/me":
            return httpx.Response(200, json={"id": "u-massi", "email": "massi@example.org", "name": "Massi"}) if key == ADMIN_KEY else httpx.Response(401)
        if path == "/api/admin/users" and request.method == "POST":
            return httpx.Response(201, json={"id": "u-tv"})
        if path == "/api/auth/login":
            return httpx.Response(201, json={"accessToken": "tv-session"})
        if path == "/api/api-keys":
            assert request.headers.get("authorization") == "Bearer tv-session"
            assert "asset.delete" not in body["permissions"] and "asset.upload" not in body["permissions"]   # look only
            return httpx.Response(201, json={"secret": TV_KEY})
        if path == "/api/auth/logout":
            return httpx.Response(200, json={})
        if key == "immich-admin":                                  # the server's admin key: people only (and favourites)
            if path == "/api/people":
                return httpx.Response(200, json={"people": [
                    {"id": PEOPLE["amina"], "name": "Amina", "isHidden": False},
                    {"id": PEOPLE["yanis"], "name": "Yanis", "isHidden": False},
                    {"id": PEOPLE["hidden"], "name": "Someone", "isHidden": True},
                    {"id": PEOPLE["unnamed"], "name": "", "isHidden": False}]})
            if path == "/api/search/metadata":
                if body.get("isFavorite"):
                    return httpx.Response(200, json={"assets": {"items": [], "nextPage": None}})
                who = {v: k for k, v in PEOPLE.items()}[body["personIds"][0]]
                ids = {"amina": "1235", "yanis": "24", "hidden": "1", "unnamed": "1"}[who]
                return httpx.Response(200, json={"assets": {"items": [{"id": IDS[n]} for n in ids], "nextPage": None}})
            if path == "/api/faces":
                return httpx.Response(200, json=[{"person": {"id": PEOPLE["amina"]}, "imageWidth": 64, "imageHeight": 64,
                                                  "boundingBoxX1": 20, "boundingBoxX2": 44, "boundingBoxY1": 20, "boundingBoxY2": 44}])
            return httpx.Response(404)
        assert key == TV_KEY, f"TV calls must use the TV key ({path})"
        if path == "/api/search/metadata":
            assert body.get("isFavorite") is True
            return httpx.Response(200, json={"assets": {"items": [{"id": IDS[n]} for n in "125"], "nextPage": None}})
        if path == "/api/partners":
            return httpx.Response(200, json=[{"id": "u-massi", "inTimeline": False}])
        if path.startswith("/api/partners/") and request.method == "PUT":
            self.partner_updates.append((path, body)); return httpx.Response(200, json={})
        if path == "/api/timeline/buckets":
            return httpx.Response(200, json=[{"timeBucket": "2026-07-01", "count": 5}])
        if path == "/api/timeline/bucket":
            t = ["2026-07-14T10:00:00Z", "2026-07-14T11:00:00Z", "2026-07-14T12:00:00Z", "2026-07-14T12:00:01Z", "2026-07-14T13:00:00Z"]
            return httpx.Response(200, json={"id": [IDS[n] for n in "12345"], "fileCreatedAt": t, "isImage": [True] * 5,
                                             "ownerId": ["u-massi"] * 5, "ratio": [1.5] * 5, "city": ["Algiers"] * 5})
        if path == "/api/search/smart":
            return httpx.Response(200, json={"assets": {"items": []}})
        for n, aid in IDS.items():
            if path == f"/api/assets/{aid}":
                name = "Screenshot_20260714.png" if n == "2" else f"IMG_{n}.jpg"
                return httpx.Response(200, json={"originalFileName": name, "originalMimeType": "image/png" if n == "2" else "image/jpeg",
                                                 "exifInfo": {"make": "" if n == "2" else "Motorola", "fileSizeInByte": 1000,
                                                              **({"latitude": 36.75, "longitude": 3.06, "country": "Algeria"}
                                                                 if n in "135" else {})}})
            if path == f"/api/assets/{aid}/thumbnail":
                return httpx.Response(200, content=png(sharp=n != "4"), headers={"content-type": "image/png"})
        return httpx.Response(404)


@pytest.fixture()
def env(tmp_path):
    fake = FakeImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin", pocket_url="http://pocket",
                       pocket_api_key="p", pocket_public_url="https://auth", public_url="https://photos",
                       admin_email="massi@example.org", tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(fake)))
    app = create_app(tmp_path, "a" * 40, cfg)
    client = TestClient(app)
    # Link a TV.
    start = client.post("/family/tv-pair", json={"tv_name": "Living room"}).json()
    client.post(f"/family/tv/{start['code']}", json={}, headers={"x-api-key": ADMIN_KEY})
    token = client.get(f"/family/tv-pair/{start['code']}?secret={start['secret']}").json()["token"]
    return client, app, fake, {"x-tv-token": token}


def feed_ids(client, tv):
    return {i["id"] for s in client.get("/family/tvapp/feed", headers=tv).json()["sections"] for i in s["items"]}


def test_everything_except_the_exceptions(env):
    client, app, fake, tv = env
    app.state.tv.sync_once()
    assert fake.partner_updates == [("/api/partners/u-massi", {"inTimeline": True})]   # partner photos join the TV timeline
    shown = feed_ids(client, tv)
    assert IDS["1"] in shown and IDS["3"] in shown and IDS["5"] in shown
    assert IDS["2"] not in shown          # screenshot, automatic
    assert IDS["4"] not in shown          # the blurry one of a burst: only the best is kept

    me = {"x-api-key": ADMIN_KEY}
    client.post("/family/tv-hide", json={"asset_ids": [IDS["5"]], "label": "1 photo"}, headers=me)
    assert IDS["5"] not in feed_ids(client, tv)
    # Hidden means unreachable, even when the TV asks for it directly.
    assert client.get(f"/family/tvapp/asset/{IDS['5']}/preview", headers=tv).status_code == 404
    assert client.get(f"/family/tvapp/asset/{IDS['1']}/preview", headers=tv).status_code == 200

    hidden = client.get("/family/tv-hidden", headers=me).json()
    assert hidden["rules"][0]["count"] == 1 and hidden["automatic"]["screenshot"] == 1

    # "Show on TV" is an explicit choice: the TV may show that photo for a while.
    tvs = client.get("/family/tvs", headers=me).json()
    assert tvs[0]["name"] == "Living room" and tvs[0]["online"]
    client.post("/family/tv-cast", json={"tv_id": tvs[0]["id"], "asset_ids": [IDS["5"]], "mode": "photo"}, headers=me)
    cast = client.get("/family/tvapp/cast", headers=tv).json()["cast"]
    assert cast["asset_ids"] == [IDS["5"]] and cast["from"] == "Massi"
    assert client.get("/family/tvapp/cast", headers=tv).json()["cast"] is None        # delivered once
    assert client.get(f"/family/tvapp/asset/{IDS['5']}/preview", headers=tv).status_code == 200

    # Show the screenshot anyway, and un-hide the hidden one.
    client.post("/family/tv-unhide", json={"asset_ids": [IDS["2"], IDS["5"]]}, headers=me)
    shown = feed_ids(client, tv)
    assert IDS["2"] in shown and IDS["5"] in shown


def test_tv_endpoints_need_a_linked_tv(env):
    client, _, _, _ = env
    assert client.get("/family/tvapp/feed").status_code == 401
    assert client.get(f"/family/tvapp/asset/{IDS['1']}/preview", headers={"x-tv-token": "x"}).status_code == 401
    assert client.get("/family/tvs").status_code == 401


def test_admin_renames_and_unlinks_a_tv(env):
    client, _, _, tv = env
    me = {"x-api-key": ADMIN_KEY}
    tid = client.get("/family/tvs", headers=me).json()[0]["id"]
    assert client.put(f"/family/tvs/{tid}", json={"name": "Bedroom"}, headers=me).status_code == 200
    assert client.get("/family/tvs", headers=me).json()[0]["name"] == "Bedroom"
    assert client.delete(f"/family/tvs/{tid}", headers=me).status_code == 200
    assert client.get("/family/tvapp/feed", headers=tv).status_code == 401           # cut off at once


def test_server_side_link_token(tmp_path, monkeypatch):
    import subprocess, sys
    out = subprocess.run([sys.executable, "-m", "bippic_server.tvlink", "Living room"], capture_output=True, text=True,
                         env={**__import__("os").environ, "BIPPIC_DATA": str(tmp_path)}, check=True).stdout
    assert len(out) > 30 and out.strip() == out


def test_maps_only_for_photos_the_tv_may_show(env, tmp_path):
    """Owner, 2026-11-25: a real street map on the TV, drawn by the server from tiles it keeps."""
    from bippic_server.maps import MapMaker
    client, app, fake, tv = env
    asked = []

    def tiles(request):
        asked.append(request.url.path)
        b = io.BytesIO(); Image.new("RGB", (512, 512), (20, 30, 40)).save(b, "PNG")
        return httpx.Response(200, content=b.getvalue())

    app.state.tv.maps = MapMaker(tmp_path / "tiles", "https://tiles.example/{z}/{x}/{y}.png",
                                 httpx.Client(transport=httpx.MockTransport(tiles)))
    app.state.tv.sync_once()
    items = {i["id"]: i for s in client.get("/family/tvapp/feed", headers=tv).json()["sections"] for i in s["items"]}
    assert items[IDS["1"]]["geo"] is True and items[IDS["1"]]["country"] == "Algeria"
    r = client.get(f"/family/tvapp/map/asset/{IDS['1']}?w=640&h=360", headers=tv)
    assert r.status_code == 200 and r.headers["content-type"] == "image/png"
    assert Image.open(io.BytesIO(r.content)).size == (640, 360)
    n = len(asked)
    client.get(f"/family/tvapp/map/asset/{IDS['1']}?w=640&h=360", headers=tv)
    assert len(asked) == n                                              # tiles kept: not downloaded again
    assert client.get(f"/family/tvapp/map/place?city=Algiers", headers=tv).status_code == 200
    client.post("/family/tv-hide", json={"asset_ids": [IDS["5"]], "label": "1 photo"}, headers={"x-api-key": ADMIN_KEY})
    assert client.get(f"/family/tvapp/map/asset/{IDS['5']}", headers=tv).status_code == 404   # hidden: no map either
    assert client.get(f"/family/tvapp/map/asset/{IDS['5']}", headers={"x-tv-token": "x"}).status_code == 401
    assert client.get(f"/family/tvapp/map/place?city=Nowhere", headers=tv).status_code == 404


def test_two_trips_to_the_same_town_in_one_month_get_different_names():
    """Owner, 2026-11-30: two "San Francisco · November 2026" rows crashed the TV (same list key)."""
    from datetime import datetime
    from bippic_server.tvfeed import _trips
    def day(d, h):
        return int(datetime(2026, 11, d, h).timestamp() * 1000)
    rows = [{"city": "Home", "taken": day(1, 9) + i} for i in range(50)]      # more than the trips: home is clear
    rows += [{"city": "San Francisco", "taken": day(3, 10) + i * 60_000} for i in range(20)]
    rows += [{"city": "San Francisco", "taken": day(20, 10) + i * 60_000} for i in range(20)]
    titles = [t["title"] for t in _trips(rows)]
    assert len(titles) == 2 and len(set(titles)) == 2, titles
    assert all(t.startswith("San Francisco · Nov ") for t in titles), titles


def sections_by_kind(client, tv, kind):
    return [s for s in client.get("/family/tvapp/feed", headers=tv).json()["sections"] if s["kind"] == kind]


def test_people_and_favorites_only_with_photos_the_tv_may_show(env):
    """Owner, 2026-11-30: People and Favorites rows on the TV, never with a photo hidden from it."""
    client, app, fake, tv = env
    app.state.tv.people_min = 2                         # the test library is tiny (8 in real life)
    app.state.tv.sync_once()
    fav = sections_by_kind(client, tv, "favorites")
    assert [s["title"] for s in fav] == ["Favorites"]
    assert {i["id"] for i in fav[0]["items"]} == {IDS["1"], IDS["5"]}          # 2 is a screenshot: not on the TV

    people = sections_by_kind(client, tv, "person")
    assert [(s["title"], s["person"]) for s in people] == [("Amina", PEOPLE["amina"])]   # Yanis: only hidden photos
    assert {i["id"] for i in people[0]["items"]} == {IDS["1"], IDS["3"], IDS["5"]}
    face = client.get(f"/family/tvapp/person/{PEOPLE['amina']}/face", headers=tv)
    assert face.status_code == 200 and face.headers["content-type"] == "image/jpeg"
    assert Image.open(io.BytesIO(face.content)).size == (256, 256)
    for who in ("yanis", "hidden", "unnamed"):                                   # not on the TV: no face either
        assert client.get(f"/family/tvapp/person/{PEOPLE[who]}/face", headers=tv).status_code == 404
    assert client.get(f"/family/tvapp/person/{PEOPLE['amina']}/face", headers={"x-tv-token": "x"}).status_code == 401
    assert client.get(f"/family/tvapp/person/{PEOPLE['amina']}/face").status_code == 401

    # Hiding a photo takes it out of Favorites and People at once.
    me = {"x-api-key": ADMIN_KEY}
    client.post("/family/tv-hide", json={"asset_ids": [IDS["5"]], "label": "1 photo"}, headers=me)
    assert {i["id"] for i in sections_by_kind(client, tv, "favorites")[0]["items"]} == {IDS["1"]}
    assert {i["id"] for i in sections_by_kind(client, tv, "person")[0]["items"]} == {IDS["1"], IDS["3"]}
    # Hiding the person from the TV (from a phone): no tile, no face.
    client.post("/family/tv-hide", json={"asset_ids": [IDS["1"], IDS["3"]], "kind": "person", "value": PEOPLE["amina"],
                                         "label": "Amina"}, headers=me)
    assert sections_by_kind(client, tv, "person") == []
    assert client.get(f"/family/tvapp/person/{PEOPLE['amina']}/face", headers=tv).status_code == 404


def test_screensaver_starts_with_todays_memories():
    from bippic_server.tvfeed import _saver_order
    memory = [{"id": f"m{i}", "taken": 100 - i, "video": False} for i in range(3)]
    pool = memory + [{"id": f"x{i}", "taken": i, "video": False} for i in range(20)]
    out = _saver_order(memory, pool)
    assert [i["id"] for i in out[:3]] == ["m2", "m1", "m0"] and all(i.get("memory") for i in out[:3])
    assert len(out) == 23 and len({i["id"] for i in out}) == 23 and not any(i.get("memory") for i in out[3:])
