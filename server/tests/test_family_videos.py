"""'Our videos' for BipPlay: only the family TV set's videos, only over the private link with the shared token."""
import httpx
import pytest
from fastapi.testclient import TestClient

from bippic_server.bipplay_invite import BipPlay
from bippic_server.db import now
from bippic_server.family import FamilyConfig
from bippic_server.family_videos import HEADER
from bippic_server.main import create_app
from bippic_server.tvfeed import _seconds

TOKEN = "s" * 40
OK = {HEADER: TOKEN}
V = {n: f"0000000{n}-0000-4000-8000-00000000000v".replace("v", "0") for n in "1234567"}


def immich(request: httpx.Request) -> httpx.Response:
    path = request.url.path
    for n, aid in V.items():
        if path == f"/api/assets/{aid}/video/playback":
            body = b"0123456789" * 10
            rng = request.headers.get("range")
            if rng:
                return httpx.Response(206, content=body[:10], headers={"content-type": "video/mp4", "content-range": "bytes 0-9/100",
                                                                      "accept-ranges": "bytes"})
            return httpx.Response(200, content=body, headers={"content-type": "video/mp4"})
        if path == f"/api/assets/{aid}/thumbnail":
            return httpx.Response(200, content=b"JPEG" + n.encode(), headers={"content-type": "image/jpeg"})
    return httpx.Response(404)


@pytest.fixture()
def env(tmp_path):
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin", pocket_url="http://pocket",
                       pocket_api_key="p", pocket_public_url="https://auth", public_url="https://photos",
                       admin_email="massi@example.org", tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(immich)))
    app = create_app(tmp_path, "a" * 40, cfg, BipPlay("http://bipplay:8787", TOKEN))
    tv = app.state.tv
    rows = [  # id, video, taken, auto, city
        ("1", 1, 5000, None, "Algiers"),     # a video the TV shows
        ("2", 1, 9000, None, None),          # the newest video
        ("3", 0, 8000, None, "Algiers"),     # a photo: never here
        ("4", 1, 7000, "duplicate", None),   # left out automatically
        ("5", 1, 6000, None, None),          # hidden from a phone ("Not on the family TV")
        ("6", 1, 100, None, None),           # in a hidden period
        ("7", 1, 4000, None, None),          # hidden, but sent to one TV with "Show on TV": still not here
    ]
    with tv.db.tx() as c:
        for n, video, taken, auto, city in rows:
            c.execute("INSERT INTO tv_assets (id, owner, taken, video, city, ratio, auto, seen_at, dur) VALUES (?,?,?,?,?,?,?,?,?)",
                      (V[n], "u-massi", taken, video, city, 1.78, auto, now(), 12))
        rid = c.execute("INSERT INTO tv_rules (owner, kind, value, label, created_at) VALUES ('u-x','asset','','1',0)").lastrowid
        c.execute("INSERT INTO tv_hidden VALUES (?, ?)", (V["5"], rid))
        c.execute("INSERT INTO tv_hidden VALUES (?, ?)", (V["7"], rid))
        c.execute("INSERT INTO tv_rules (owner, kind, value, label, created_at) VALUES ('u-x','range','0:1000','old',0)")
        c.execute("INSERT INTO tv_cast (tv_id, asset_ids, mode, sender, created_at) VALUES (1, ?, 'photo', 'Massi', ?)",
                  (f'["{V["7"]}"]', now()))
    tv.invalidate()
    return TestClient(app), app


def ids(client, audience="family"):
    r = client.get(f"/internal/videos?audience={audience}", headers=OK)
    assert r.status_code == 200, r.text
    return [i["id"] for i in r.json()["items"]]


def test_only_the_family_tv_videos_newest_first(env):
    client, _ = env
    assert ids(client) == [V["2"], V["1"]]
    item = client.get("/internal/videos", headers=OK).json()["items"][1]
    assert item["city"] == "Algiers" and item["durationSec"] == 12 and item["by"] is None
    # Kids: the same curated family TV set (BipPic has no kid-only visibility rules).
    assert ids(client, "kid") == [V["2"], V["1"]]
    assert client.get("/internal/videos?audience=friend", headers=OK).status_code == 404


def test_hidden_excluded_photos_and_cast_are_unreachable(env):
    client, _ = env
    for n in "34567":
        assert client.get(f"/internal/videos/{V[n]}/stream", headers=OK).status_code == 404, n
        assert client.get(f"/internal/videos/{V[n]}/picture", headers=OK).status_code == 404, n
    assert client.get(f"/internal/videos/{V['1']}/picture?audience=kid", headers=OK).content == b"JPEG1"
    full = client.get(f"/internal/videos/{V['1']}/stream", headers=OK)
    assert full.status_code == 200 and len(full.content) == 100 and full.headers["content-type"] == "video/mp4"
    part = client.get(f"/internal/videos/{V['1']}/stream", headers={**OK, "Range": "bytes=0-9"})
    assert part.status_code == 206 and part.headers["content-range"] == "bytes 0-9/100"


def test_hiding_takes_effect_at_once(env):
    client, app = env
    with app.state.tv.db.tx() as c:
        c.execute("INSERT INTO tv_hidden VALUES (?, 1)", (V["1"],))
    app.state.tv.invalidate()
    assert ids(client) == [V["2"]]
    assert client.get(f"/internal/videos/{V['1']}/stream", headers=OK).status_code == 404


@pytest.mark.parametrize("header", ["X-Forwarded-For", "X-Forwarded-Proto", "X-Real-IP", "Forwarded", "CF-Connecting-IP",
                                    "Cf-Ray", "Tailscale-User-Login", "Via"])
def test_refused_through_any_proxy_even_with_the_token(env, header):
    client, _ = env
    h = {**OK, header: "1.2.3.4"}
    assert client.get("/internal/videos", headers=h).status_code == 404
    assert client.get(f"/internal/videos/{V['1']}/stream", headers=h).status_code == 404
    assert client.get(f"/internal/videos/{V['1']}/picture", headers=h).status_code == 404


def test_the_token_is_required(env):
    client, _ = env
    for h in ({}, {HEADER: "wrong"}, {HEADER: TOKEN[:-1]}, {"Authorization": "Bearer " + TOKEN}, {"x-api-key": "key-admin"}):
        assert client.get("/internal/videos", headers=h).status_code == 404
        assert client.get(f"/internal/videos/{V['1']}/stream", headers=h).status_code == 404


def test_absent_without_the_bipplay_link(tmp_path):
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="k", pocket_url="http://pocket", pocket_api_key="p",
                       pocket_public_url="https://auth", public_url="https://photos", admin_email="a@example.org",
                       tv_sync=False, client=httpx.Client(transport=httpx.MockTransport(immich)))
    client = TestClient(create_app(tmp_path, "a" * 40, cfg))
    assert client.get("/internal/videos", headers=OK).status_code == 404


def test_short_token_refused(tmp_path):
    with pytest.raises(RuntimeError):
        create_app(tmp_path, "a" * 40, None, BipPlay("http://bipplay:8787", "short"))


def test_immich_duration():
    assert _seconds("0:01:05.500000") == 66 and _seconds("1:00:00.0") == 3600
    assert _seconds(None) == 0 and _seconds("bad") == 0 and _seconds("0:00:00.00000") == 0
