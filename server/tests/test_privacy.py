"""Privacy check (GET /family/privacy): read-only counts with the same permission rules as the screens it sums up."""
import httpx
from fastapi.routing import APIRoute
from fastapi.testclient import TestClient

from bippic_server import privacy
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app
from test_friends import ADMIN, ADULT, ADULT2, KID, FakeImmich, h, make, new_friend, share

FP = "ab" * 32


def link(client, fake, key=ADULT, days=7):
    ids = [fake.add(owner=fake.users[key]["id"])]
    r = client.post("/circles/shares", json={"circle": "others", "asset_ids": ids, "expiry_days": days}, headers=h(key))
    assert r.status_code == 200, r.text
    return r.json()


def check(client, key):
    r = client.get("/family/privacy", headers=h(key))
    assert r.status_code == 200, r.text
    return r.json()


def test_nothing_shared_is_all_private(tmp_path):
    client, fake, app = make(tmp_path)
    p = check(client, ADULT)
    assert p["circles"] is True and p["role"] == "adult"
    assert p["outside"]["total"] == 0 and p["outside"]["scope"] == "own"
    assert p["people"] == {"members": 4, "admins": ["Ana Admin"], "adults": 2, "kids": 1, "friends": 0, "frames": []}
    assert p["server"] == {"access": "domain", "outside_links": True, "pinned": False}


def test_adult_sees_own_admin_sees_family(tmp_path):
    client, fake, app = make(tmp_path)
    fred = new_friend(client, "Fred Friend")
    link(client, fake, ADULT, days=1)
    link(client, fake, ADULT, days=30)
    link(client, fake, ADULT2, days=7)
    assert share(client, fake, ADULT2, to=[fred["friend_id"]]).status_code == 200
    assert share(client, fake, ADMIN, to="all").status_code == 200

    bo = check(client, ADULT)["outside"]
    assert bo["links"]["live"] == 2 and bo["friends"]["live"] == 0 and bo["total"] == 2
    assert isinstance(bo["links"]["soonest_end"], int)
    di = check(client, ADULT2)["outside"]
    assert di["links"]["live"] == 1 and di["friends"] == {**di["friends"], "live": 1, "everyone": False, "to": ["Fred Friend"]}
    ana = check(client, ADMIN)
    assert ana["outside"]["scope"] == "family" and ana["outside"]["total"] == 5
    assert ana["outside"]["links"]["live"] == 3 and ana["outside"]["friends"]["live"] == 2
    assert ana["outside"]["friends"]["everyone"] is True
    assert ana["people"]["friends"] == 1 and ana["people"]["pending"] == 0 and ana["people"]["kid_phones"] == 0
    # The admin-only counts are never sent to adults.
    assert "pending" not in check(client, ADULT)["people"] and "kid_phones" not in check(client, ADULT)["people"]


def test_soonest_end_and_last_opened(tmp_path):
    client, fake, app = make(tmp_path)
    short = link(client, fake, ADULT, days=1)
    link(client, fake, ADULT, days=30)
    o = check(client, ADULT)["outside"]["links"]
    assert o["soonest_end"] == short["expires_at"] and o["last_opened_at"] is None
    token = short["link"].rsplit("/s/", 1)[1]
    client.post(f"/s/{token}", data={}, follow_redirects=False)
    o = check(client, ADULT)["outside"]["links"]
    assert o["last_opened_at"] is not None and o["views"] == 1


def test_stopped_and_expired_dont_count(tmp_path, monkeypatch):
    client, fake, app = make(tmp_path)
    a = link(client, fake, ADULT, days=1)
    link(client, fake, ADULT, days=30)
    client.delete(f"/circles/shares/{a['id']}", headers=h(ADULT))
    assert check(client, ADULT)["outside"]["links"]["live"] == 1
    # Past its end but not swept yet: not counted as shared.
    real = privacy.now
    monkeypatch.setattr(privacy, "now", lambda: real() + 31 * 86400)
    assert check(client, ADULT)["outside"]["total"] == 0
    monkeypatch.setattr(privacy, "now", real)
    client.post("/circles/shares/stop-all", headers=h(ADULT))
    assert share(client, fake, ADULT).status_code == 200
    client.post("/friends/shares/stop-all", headers=h(ADULT))
    assert check(client, ADULT)["outside"]["total"] == 0


def test_pending_requests_for_the_admin(tmp_path):
    client, fake, app = make(tmp_path)
    code = client.post("/family/invites", json={"name": "Gus", "role": "friend"}, headers=h(ADULT)).json()["url"].rsplit("/join/", 1)[1]
    assert client.post(f"/join/{code}/friend", json={"device": "Pixel"}).json()["status"] == "pending"
    assert check(client, ADMIN)["people"]["pending"] == 1


def test_kid_gets_the_simple_version(tmp_path):
    client, fake, app = make(tmp_path)
    link(client, fake, ADULT)
    p = check(client, KID)
    assert p["role"] == "kid" and p["outside"] is None
    assert set(p["people"]) == {"members", "admins", "adults", "kids"}


def test_friend_phone_is_refused(tmp_path):
    client, fake, app = make(tmp_path)
    fred = new_friend(client)
    assert client.get("/family/privacy", headers=h(fred["friend_key"])).status_code == 403
    assert client.get("/family/privacy").status_code == 401


def test_only_get(tmp_path):
    client, fake, app = make(tmp_path)
    methods = {m for r in app.routes if isinstance(r, APIRoute) and r.path == "/family/privacy" for m in r.methods}
    assert methods == {"GET"}
    assert client.post("/family/privacy", headers=h(ADULT)).status_code == 405


def test_circles_off_still_answers_without_outside(tmp_path):
    client, fake, app = make(tmp_path, on=False)
    p = check(client, ADMIN)
    assert p["circles"] is False and p["outside"] is None
    assert "friends" not in p["people"] and p["people"]["members"] == 4 and p["people"]["pending"] == 0


def make_at(tmp_path, public_url, fp=None):
    fake = FakeImmich()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="k" * 20, pocket_url="http://pocket",
                       pocket_api_key="p" * 20, pocket_public_url="https://auth.example.org", public_url=public_url,
                       admin_email="admin@example.org", tv_sync=False, tls_fingerprint=fp,
                       client=httpx.Client(transport=httpx.MockTransport(fake.handler)))
    return TestClient(create_app(tmp_path, "a" * 40, cfg), base_url="https://testserver")


def test_how_the_server_is_reached(tmp_path):
    p = check(make_at(tmp_path / "a", "https://192.168.1.20:8443", FP), ADULT)["server"]
    assert p == {"access": "home_wifi", "outside_links": False, "pinned": True}
    assert check(make_at(tmp_path / "b", "https://box.tail1234.ts.net"), ADULT)["server"]["access"] == "tailscale"
    assert check(make_at(tmp_path / "c", "https://100.101.102.103"), ADULT)["server"]["access"] == "tailscale"
    assert check(make_at(tmp_path / "d", "https://photos.lan"), ADULT)["server"]["access"] == "home_network"
    # A fingerprint is only pinned on an IP address (a domain has a real certificate).
    assert check(make_at(tmp_path / "e", "https://photos.example.org", FP), ADULT)["server"]["pinned"] is False


def test_access_rules_match_the_link_gateway():
    from bippic_server.share_gateway import internet_reachable
    for url in ("https://192.168.1.2", "https://100.64.1.1", "https://x.ts.net", "https://nas.local", "https://localhost",
                "https://photos.example.org"):
        assert (privacy.access_of(url) == privacy.DOMAIN) == internet_reachable(url)[0], url
