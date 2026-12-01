"""Family flow against fake Immich and Pocket ID servers (httpx.MockTransport)."""
import json
import uuid

import httpx
import pytest
from fastapi.testclient import TestClient

from bippic_server.family import FamilyConfig
from bippic_server.main import create_app

ADMIN_KEY = "key-admin"


class Fakes:
    """Minimal Immich + Pocket ID, recording what the server asked for."""

    def __init__(self):
        self.immich_users = {ADMIN_KEY: {"id": "u-admin", "email": "massi@example.org", "name": "Massi", "isAdmin": True}}
        self.created_immich = []
        self.deleted_immich = []
        self.pocket_users = {}
        self.tokens = []
        self.updated_immich = []          # (user id, body) of PUT /api/admin/users/{id}
        self.update_allowed = True        # False: the API key lacks adminUser.update
        self.passwords = {}               # user id -> current password (Immich's own sign-in)
        self.password_login = True        # Immich's "Password login" setting
        self.sessions = {}                # bearer token -> user id (open Immich sessions)
        self.api_keys = {}                # key id -> (user id, secret, body of POST /api/api-keys)

    def handler(self, request: httpx.Request) -> httpx.Response:
        url = str(request.url)
        body = json.loads(request.content) if request.content else {}
        if url.startswith("http://immich"):
            key = request.headers.get("x-api-key")
            path = request.url.path
            if path == "/api/users/me":
                u = self.immich_users.get(key)
                return httpx.Response(200, json=u) if u else httpx.Response(401)
            bearer = (request.headers.get("authorization") or "").removeprefix("Bearer ")
            if path == "/api/auth/login":
                assert key is None, "a sign-in as someone else never carries the admin key"
                u = next((u for u in self.immich_users.values() if u["email"] == body["email"]), None)
                if not self.password_login or u is None or self.passwords.get(u["id"]) != body["password"]:
                    return httpx.Response(401, json={"message": "Incorrect email or password"})
                token = f"sess-{uuid.uuid4().hex}"
                self.sessions[token] = u["id"]
                return httpx.Response(201, json={"accessToken": token, "userId": u["id"], "userEmail": u["email"],
                                                 "name": u["name"]})
            if path == "/api/auth/logout":
                self.sessions.pop(bearer, None)
                return httpx.Response(200, json={"successful": True})
            if path == "/api/api-keys" and request.method == "POST":
                uid = self.sessions.get(bearer)
                if uid is None:
                    return httpx.Response(401)
                kid_ = f"k-{uuid.uuid4().hex[:6]}"
                secret = f"phonekey-{uuid.uuid4().hex}"
                self.api_keys[kid_] = (uid, secret, body)
                self.immich_users[secret] = next(u for u in self.immich_users.values() if u["id"] == uid)
                return httpx.Response(201, json={"secret": secret, "apiKey": {"id": kid_, "name": body["name"]}})
            if path.startswith("/api/api-keys/") and request.method == "DELETE":
                kid_ = path.rsplit("/", 1)[1]
                uid = self.sessions.get(bearer)
                if uid is None or kid_ not in self.api_keys or self.api_keys[kid_][0] != uid:
                    return httpx.Response(404)
                self.immich_users.pop(self.api_keys.pop(kid_)[1], None)
                return httpx.Response(204)
            assert key == "immich-admin-secret", "admin calls must use the server's admin key"
            if path == "/api/admin/users" and request.method == "POST":
                uid = f"u-{uuid.uuid4().hex[:6]}"
                self.created_immich.append(body)
                self.passwords[uid] = body["password"]
                self.immich_users[f"key-{uid}"] = {"id": uid, "email": body["email"], "name": body["name"], "isAdmin": False}
                return httpx.Response(201, json={"id": uid})
            if path == "/api/admin/users" and request.method == "GET":
                return httpx.Response(200, json=[u for k, u in self.immich_users.items() if k != "immich-admin-secret"])
            if path.startswith("/api/admin/users/") and request.method == "PUT":
                if not self.update_allowed:
                    return httpx.Response(403, json={"message": "Missing required permission: adminUser.update"})
                self.updated_immich.append((path.rsplit("/", 1)[1], body))
                if "password" in body:
                    self.passwords[path.rsplit("/", 1)[1]] = body["password"]
                return httpx.Response(200, json={})
            if path.startswith("/api/admin/users/") and request.method == "DELETE":
                self.deleted_immich.append(path.rsplit("/", 1)[1])
                return httpx.Response(200, json={})
        if url.startswith("http://pocket"):
            assert request.headers.get("X-API-Key") == "pocket-secret"
            path = request.url.path
            if path == "/api/users" and request.method == "POST":
                pid = f"p-{uuid.uuid4().hex[:6]}"
                self.pocket_users[pid] = dict(body, id=pid)
                return httpx.Response(201, json=self.pocket_users[pid])
            if path == "/api/users" and request.method == "GET":
                q = request.url.params.get("search", "").lower()
                return httpx.Response(200, json={"data": [u for u in self.pocket_users.values() if q in u["email"].lower()],
                                                 "pagination": {}})
            if path.endswith("/one-time-access-token"):
                tok = f"tok{len(self.tokens)}"
                self.tokens.append((path, body))
                return httpx.Response(201, json={"token": tok})
            if path.startswith("/api/users/") and request.method == "GET":
                return httpx.Response(200, json=self.pocket_users[path.rsplit("/", 1)[1]])
            if path.startswith("/api/users/") and request.method == "PUT":
                self.pocket_users[path.rsplit("/", 1)[1]].update(body)
                return httpx.Response(200, json={})
        return httpx.Response(404)


@pytest.fixture()
def env(tmp_path):
    fakes = Fakes()
    apk = tmp_path / "BipPic.apk"
    apk.write_bytes(b"PK-fake-apk")
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url="https://photos.example.org", admin_email="Massi@example.org", apk_path=apk, tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(fakes.handler)))
    return TestClient(create_app(tmp_path, "a" * 40, cfg)), fakes


def h(key):
    return {"x-api-key": key}


def code_of(url):
    return url.rsplit("/", 1)[1]


def join(client, code, name="Lina", email="lina@example.org"):
    return client.post(f"/join/{code}", json={"name": name, "email": email})


def test_admin_invite_is_approved_in_advance_and_gives_a_passkey_link(env):
    client, fakes = env
    me = client.get("/family/me", headers=h(ADMIN_KEY)).json()
    assert me["role"] == "admin"                       # the configured admin email, case-insensitive
    inv = client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    assert inv["approved"] and inv["url"].startswith("https://photos.example.org/join/")
    code = code_of(inv["url"])
    page = client.get(f"/join/{code}")
    assert page.status_code == 200 and "Hi Lina" in page.text and "Massi" in page.text
    assert client.get(f"/join/{code}/BipPic.apk").content == b"PK-fake-apk"
    r = join(client, code).json()
    assert r["status"] == "approved"
    assert fakes.created_immich[0]["email"] == "lina@example.org" and fakes.created_immich[0]["notify"] is False
    st = client.get(f"/join/requests/{r['request_id']}?secret={r['secret']}").json()
    assert st["setup_url"].startswith("https://auth.example.org/lc/tok")
    assert fakes.tokens[0][1] == {"ttl": 900}
    client.post(f"/join/requests/{r['request_id']}/done?secret={r['secret']}")
    assert "setup_url" not in client.get(f"/join/requests/{r['request_id']}?secret={r['secret']}").json()
    names = [m["name"] for m in client.get("/family/members", headers=h(ADMIN_KEY)).json()]
    assert names == ["Massi", "Lina"]


def test_invite_from_a_family_member_needs_the_admin(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(client.post("/family/invites", json={"name": "Yanis", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    join(client, code, "Yanis", "yanis@example.org")
    yanis_key = next(k for k, u in fakes.immich_users.items() if u["email"] == "yanis@example.org")
    inv = client.post("/family/invites", json={"name": "Sara", "role": "kid"}, headers=h(yanis_key)).json()
    assert inv["approved"] is False
    r = join(client, code_of(inv["url"]), "Sara", "sara@example.org").json()
    assert r["status"] == "pending" and len(fakes.created_immich) == 1      # nothing created yet
    assert client.get("/family/requests", headers=h(yanis_key)).status_code == 403   # only the admin
    pending = client.get("/family/requests", headers=h(ADMIN_KEY)).json()
    assert pending[0]["name"] == "Sara" and pending[0]["invited_by"] == "Yanis"
    assert client.post(f"/family/requests/{pending[0]['id']}/approve", headers=h(ADMIN_KEY)).status_code == 200
    assert fakes.created_immich[-1]["email"] == "sara@example.org"
    roles = {m["name"]: m["role"] for m in client.get("/family/members", headers=h(ADMIN_KEY)).json()}
    assert roles == {"Massi": "admin", "Yanis": "adult", "Sara": "kid"}
    sara_key = next(k for k, u in fakes.immich_users.items() if u["email"] == "sara@example.org")
    assert client.post("/family/invites", json={"name": "X", "role": "adult"}, headers=h(sara_key)).status_code == 403


def test_refused_request_creates_nothing(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(client.post("/family/invites", json={"name": "Y", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    join(client, code, "Y", "y@example.org")
    ykey = next(k for k, u in fakes.immich_users.items() if u["email"] == "y@example.org")
    inv = client.post("/family/invites", json={"name": "Stranger", "role": "adult"}, headers=h(ykey)).json()
    r = join(client, code_of(inv["url"]), "Stranger", "s@example.org").json()
    rid = client.get("/family/requests", headers=h(ADMIN_KEY)).json()[0]["id"]
    assert client.post(f"/family/requests/{rid}/refuse", headers=h(ADMIN_KEY)).status_code == 200
    st = client.get(f"/join/requests/{r['request_id']}?secret={r['secret']}").json()
    assert st["status"] == "refused" and "setup_url" not in st
    assert [u["email"] for u in fakes.created_immich] == ["y@example.org"]


def test_invites_are_single_use_and_need_the_right_secret(env):
    client, _ = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    r = join(client, code).json()
    assert join(client, code, "Other", "o@example.org").status_code == 404      # used
    assert client.get(f"/join/{code}").status_code == 404
    assert client.get(f"/join/{code}/BipPic.apk").status_code == 404
    assert client.get(f"/join/requests/{r['request_id']}?secret=wrong").status_code == 404
    assert client.get("/join/not-a-code").status_code == 404
    # The same email can't join twice.
    code2 = code_of(client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    assert join(client, code2).status_code == 409


def test_unknown_keys_are_refused_and_admin_can_remove(env):
    client, fakes = env
    assert client.get("/family/me", headers=h("nope")).status_code == 401
    assert client.get("/family/me").status_code == 401
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    join(client, code)
    lina = next(m for m in client.get("/family/members", headers=h(ADMIN_KEY)).json() if m["name"] == "Lina")
    lina_key = next(k for k, u in fakes.immich_users.items() if u["email"] == "lina@example.org")
    assert client.delete(f"/family/members/{lina['id']}", headers=h(lina_key)).status_code == 403
    assert client.delete("/family/members/u-admin", headers=h(ADMIN_KEY)).status_code == 409
    assert client.delete(f"/family/members/{lina['id']}", headers=h(ADMIN_KEY)).status_code == 200
    assert fakes.deleted_immich == [lina["id"]]
    assert next(iter(fakes.pocket_users.values()))["disabled"] is True
    assert client.get("/family/me", headers=h(lina_key)).status_code == 403
    assert client.put("/family/members/u-admin", json={"role": "adult"}, headers=h(ADMIN_KEY)).status_code == 409


def test_app_update_only_for_members(env, tmp_path):
    client, _ = env
    assert client.get("/family/app").status_code == 401
    assert client.get("/family/app", headers=h(ADMIN_KEY)).status_code == 404      # no version.json yet
    (tmp_path / "version.json").write_text('{"versionCode": 42, "versionName": "0.2.0"}')
    assert client.get("/family/app", headers=h(ADMIN_KEY)).json() == {"versionCode": 42, "versionName": "0.2.0"}
    assert client.get("/family/app/BipPic.apk", headers=h(ADMIN_KEY)).content == b"PK-fake-apk"
    assert client.get("/family/app/BipPic.apk").status_code == 401


def test_tv_link_hands_the_key_over_once(env):
    client, _ = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    start = client.post("/family/tv-pair", json={"tv_name": "Living room"}).json()
    code, secret = start["code"], start["secret"]
    assert client.get(f"/family/tv-pair/{code}?secret={secret}").json() == {"status": "waiting"}
    assert client.get(f"/family/tv-pair/{code}?secret=wrong").status_code == 404
    assert client.post(f"/family/tv/{code}", json={}).status_code == 401       # needs a member
    r = client.post(f"/family/tv/{code.lower()}", json={}, headers=h(ADMIN_KEY))
    assert r.json() == {"ok": True, "tv": "Living room"}
    assert client.post(f"/family/tv/{code}", json={}, headers=h(ADMIN_KEY)).status_code == 404
    got = client.get(f"/family/tv-pair/{code}?secret={secret}").json()
    assert got["status"] == "linked" and len(got["token"]) > 30 and got["name"] == "Living room"
    assert client.get("/family/tvapp/feed", headers={"x-tv-token": got["token"]}).status_code == 200
    assert client.get("/family/tvapp/feed", headers={"x-tv-token": "nope"}).status_code == 401
    assert client.get(f"/family/tv-pair/{code}?secret={secret}").status_code == 404                        # gone from the server


def test_someone_with_an_existing_photo_account_is_linked_after_the_admin_says_yes(env):
    """Owner, 2026-11-25: Samira already had an Immich account; joining tried to create a second one
    with the same email and answered 502."""
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    fakes.immich_users["samira-own-key"] = {"id": "u-samira", "email": "samira@example.org", "name": "Samira",
                                             "isAdmin": False}
    inv = client.post("/family/invites", json={"name": "Samira", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    r = join(client, code_of(inv["url"]), "Samira", "Samira@Example.org")
    assert r.status_code == 200 and r.json()["status"] == "pending"          # an approved invite still waits
    assert fakes.created_immich == []
    pending = client.get("/family/requests", headers=h(ADMIN_KEY)).json()
    assert pending[0]["existing_account"] is True
    assert client.post(f"/family/requests/{pending[0]['id']}/approve", headers=h(ADMIN_KEY)).status_code == 200
    assert fakes.created_immich == []                                         # linked, not created again
    members = {m["name"]: m for m in client.get("/family/members", headers=h(ADMIN_KEY)).json()}
    assert members["Samira"]["id"] == "u-samira"
    st = client.get(f"/join/requests/{r.json()['request_id']}?secret={r.json()['secret']}").json()
    assert st["status"] == "approved" and st["setup_url"]                      # her passkey link
    # Her Pocket ID user already exists the second time: reused, not duplicated.
    before = len(fakes.pocket_users)
    inv2 = client.post("/family/invites", json={"name": "Samira", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    assert join(client, code_of(inv2["url"]), "Samira", "samira@example.org").status_code == 409  # already in
    assert len(fakes.pocket_users) == before


def test_invite_gives_an_app_link_and_the_page_offers_to_open_the_app(env):
    client, _ = env
    inv = client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    code = code_of(inv["url"])
    assert inv["app_link"] == f"bippic://join?s=https%3A%2F%2Fphotos.example.org&c={code}"
    assert inv["qr_link"] == inv["url"] == f"https://photos.example.org/join/{code}"        # no fingerprint, no fragment
    page = client.get(f"/join/{code}").text
    assert "Already have BipPic? Open it" in page
    assert f'href="bippic://join?s=https%3A%2F%2Fphotos.example.org&amp;c={code}"' in page


def test_home_wifi_only_server_puts_its_certificate_fingerprint_in_the_app_link(tmp_path):
    from bippic_server.family import app_link, tls_fingerprint
    fp = "AB:" * 31 + "CD"
    assert tls_fingerprint(fp) == "ab" * 31 + "cd"
    assert tls_fingerprint("") is None and tls_fingerprint(None) is None
    with pytest.raises(ValueError):
        tls_fingerprint("abc")
    with pytest.raises(ValueError):
        tls_fingerprint("z" * 64)
    fakes = Fakes()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url="https://192.168.1.20:8443", admin_email="Massi@example.org", tv_sync=False,
                       tls_fingerprint=tls_fingerprint(fp),
                       client=httpx.Client(transport=httpx.MockTransport(fakes.handler)))
    client = TestClient(create_app(tmp_path, "a" * 40, cfg))
    inv = client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    code = code_of(inv["url"])
    assert inv["app_link"] == f"bippic://join?s=https%3A%2F%2F192.168.1.20%3A8443&c={code}&fp={'ab' * 31}cd"
    assert inv["qr_link"] == f"https://192.168.1.20:8443/join/{code}#fp={'ab' * 31}cd"
    assert inv["url"] == f"https://192.168.1.20:8443/join/{code}"
    assert app_link("https://x.org", "a-b_c") == "bippic://join?s=https%3A%2F%2Fx.org&c=a-b_c"
    assert f"&amp;fp={'ab' * 31}cd" in client.get(f"/join/{code}").text


def test_approved_person_chooses_a_password_once(env):
    """"Home Wi-Fi only" circles have no passkeys: the approved person sets their own password."""
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    # Someone a member invited: pending until the admin says yes.
    code = code_of(client.post("/family/invites", json={"name": "Yanis", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    join(client, code, "Yanis", "yanis@example.org")
    ykey = next(k for k, u in fakes.immich_users.items() if u["email"] == "yanis@example.org")
    inv = client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ykey)).json()
    r = join(client, code_of(inv["url"])).json()
    rid, secret = r["request_id"], r["secret"]
    pw = lambda s=secret, p="a long password": client.post(f"/join/requests/{rid}/password", json={"secret": s, "password": p})
    assert pw().status_code == 409                                      # not approved yet
    client.post(f"/family/requests/{rid}/approve", headers=h(ADMIN_KEY))
    assert pw(s="wrong").status_code == 404
    assert pw(p="short").status_code == 422                             # at least 10 characters
    fakes.update_allowed = False
    res = pw()
    assert res.status_code == 503 and "adminUser.update" in res.json()["detail"]
    fakes.update_allowed = True
    res = pw()
    assert res.status_code == 200 and res.json()["email"] == "lina@example.org"
    lina_id = next(u["id"] for u in fakes.immich_users.values() if u["email"] == "lina@example.org")
    assert fakes.updated_immich == [(lina_id, {"password": "a long password", "shouldChangePassword": False})]
    assert pw(p="another long one").status_code == 409                  # once only
    assert len(fakes.updated_immich) == 1
    assert "setup_url" not in client.get(f"/join/requests/{rid}?secret={secret}").json()


def test_password_never_replaces_an_existing_account_or_comes_too_late(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    fakes.immich_users["samira-own-key"] = {"id": "u-samira", "email": "samira@example.org", "name": "Samira",
                                             "isAdmin": False}
    inv = client.post("/family/invites", json={"name": "Samira", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    r = join(client, code_of(inv["url"]), "Samira", "samira@example.org").json()
    client.post(f"/family/requests/{r['request_id']}/approve", headers=h(ADMIN_KEY))
    res = client.post(f"/join/requests/{r['request_id']}/password", json={"secret": r["secret"], "password": "x" * 12})
    assert res.status_code == 409 and fakes.updated_immich == []
    # Approved more than 2 days ago: too late.
    inv = client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()
    r = join(client, code_of(inv["url"])).json()
    from bippic_server import family as fam
    old = fam.now
    try:
        fam.now = lambda: old() + 3 * 24 * 3600
        res = client.post(f"/join/requests/{r['request_id']}/password", json={"secret": r["secret"], "password": "x" * 12})
    finally:
        fam.now = old
    assert res.status_code == 410 and fakes.updated_immich == []



def test_the_pin_only_goes_on_links_to_a_home_ip_address():
    """Home Wi-Fi AND Tailscale/domain on one server: never pin the home certificate on a named address."""
    from bippic_server.family import app_link, qr_link
    fp = "cd" * 32
    assert qr_link("https://192.168.1.20:7444", "CODE", fp).endswith(f"#fp={fp}")
    assert f"&fp={fp}" in app_link("https://192.168.1.20:7444", "CODE", fp)
    assert "#fp=" not in qr_link("https://photos.example.org", "CODE", fp)
    assert "&fp=" not in app_link("https://home.tail1234.ts.net:8443", "CODE", fp)


def test_a_child_can_join_with_a_parents_email_plus_a_name(env):
    """Owner's first-use test guide, 2026-12-01: the profile form needs an email, even for a child.
    Every account needs its own (it is the sign-in name), so a parent's exact email is refused with
    a hint, and the same email with +name is a separate account."""
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    inv = client.post("/family/invites", json={"name": "Sam", "role": "kid"}, headers=h(ADMIN_KEY)).json()
    code = code_of(inv["url"])
    refused = join(client, code, "Sam", "massi@example.org")
    assert refused.status_code == 409 and "+name" in refused.json()["detail"]
    r = join(client, code, "Sam", "Massi+Sam@example.org")                # the invite was not used up by the refusal
    assert r.status_code == 200 and r.json()["status"] == "approved"
    assert fakes.created_immich[-1]["email"] == "massi+sam@example.org"
    roles = {m["name"]: m["role"] for m in client.get("/family/members", headers=h(ADMIN_KEY)).json()}
    assert roles["Sam"] == "kid"
