"""Kids with no email and no password (owner, 2026-12-01): a kid's sign-in QR code signs their phone in."""
from test_family import ADMIN_KEY, code_of, env, h, join  # noqa: F401  (env: the shared fixture)


def kid_code(client, key=ADMIN_KEY, name="Sam", **extra):
    return client.post("/family/invites", json={"name": name, "role": "kid", "no_email": True, **extra}, headers=h(key))


def redeem(client, code, device="Pixel 8"):
    return client.post(f"/join/{code}/kid", json={"device": device})


def adult(client, fakes, name="Yanis", email="yanis@example.org"):
    """An adult in the family (invited by the admin), and their own key."""
    code = code_of(client.post("/family/invites", json={"name": name, "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    join(client, code, name, email)
    return next(k for k, u in fakes.immich_users.items() if u["email"] == email)


def test_admin_adds_a_kid_and_their_phone_is_signed_in_at_once(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    inv = kid_code(client, age=8).json()
    assert inv["approved"] and inv["no_email"] and inv["qr_link"] == inv["url"]
    code = code_of(inv["url"])
    import time
    assert inv["expires_at"] - time.time() <= 30 * 60 + 5                     # short-lived
    page = client.get(f"/join/{code}").text
    assert "No email, no password" in page and "30 minutes" in page and "passkey" not in page
    assert client.get(f"/join/{code}/about").json() == {"kid": True, "name": "Sam"}
    assert fakes.created_immich == []                                         # nothing made before the scan
    r = redeem(client, code)
    assert r.status_code == 200 and r.headers["cache-control"] == "no-store"
    out = r.json()
    assert out["status"] == "signed_in" and out["name"] == "Sam" and out["key"].startswith("phonekey-")
    made = fakes.created_immich[0]
    assert made["email"].endswith("@family.invalid") and made["email"].startswith("kid-") and made["notify"] is False
    assert len(made["password"]) >= 40
    assert fakes.pocket_users == {}                                           # no passkey account at all
    assert fakes.sessions == {}                                               # the server's sign-in was ended
    (_, _, body), = fakes.api_keys.values()
    assert body["name"].startswith("BipPic · Pixel 8") and "asset.upload" in body["permissions"]
    assert "apiKey.create" not in body["permissions"] and "all" not in body["permissions"]
    # The phone's key works, as a kid.
    me = client.get("/family/me", headers=h(out["key"])).json()
    assert me["role"] == "kid" and me["name"] == "Sam" and me["email"] == "" and me["no_email"] is True
    # Once only.
    assert redeem(client, code).status_code == 404
    assert client.get(f"/join/{code}/about").status_code == 404


def test_the_placeholder_email_is_never_shown(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    key = redeem(client, code_of(kid_code(client).json()["url"])).json()["key"]
    yanis = adult(client, fakes)
    for who in (key, yanis, ADMIN_KEY):
        text = client.get("/family/members", headers=h(who)).text
        assert "family.invalid" not in text and "kid-" not in text
        assert "family.invalid" not in client.get("/family/me", headers=h(who)).text
    sam = next(m for m in client.get("/family/members", headers=h(yanis)).json() if m["name"] == "Sam")
    assert sam["email"] == "" and sam["no_email"] is True and sam["role"] == "kid"


def test_a_kid_code_expires_after_30_minutes(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(kid_code(client).json()["url"])
    from bippic_server import family as fam
    old = fam.now
    try:
        fam.now = lambda: old() + 31 * 60
        assert redeem(client, code).status_code == 404
        assert client.get(f"/join/{code}/about").status_code == 404
    finally:
        fam.now = old
    assert fakes.created_immich == []


def test_wrong_codes_are_locked_out(env):
    client, _ = env
    for i in range(10):
        assert redeem(client, f"wrong-code-{i:04d}").status_code == 404
    assert redeem(client, "wrong-code-last").status_code == 429              # 10 tries an hour per address
    client.get("/family/me", headers=h(ADMIN_KEY))
    good = code_of(kid_code(client).json()["url"])
    assert redeem(client, good).status_code == 429                           # even a good one, until the hour is over


def test_an_ordinary_invite_is_not_a_kid_code_and_the_other_way_round(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    inv = code_of(client.post("/family/invites", json={"name": "Lina", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    assert client.get(f"/join/{inv}/about").json() == {"kid": False, "name": "Lina"}
    assert redeem(client, inv).status_code == 409
    assert join(client, inv).json()["status"] == "approved"                  # still usable the usual way
    kid = code_of(kid_code(client).json()["url"])
    res = join(client, kid, "Sam", "sam@example.org")                         # an older app's profile form
    assert res.status_code == 409 and "Update BipPic" in res.json()["detail"]
    assert redeem(client, kid).json()["status"] == "signed_in"               # the refusal didn't use it up
    # Only a kid joins with no email; nobody picks an internal sign-in name.
    assert client.post("/family/invites", json={"name": "X", "role": "adult", "no_email": True},
                       headers=h(ADMIN_KEY)).status_code == 422
    other = code_of(client.post("/family/invites", json={"name": "Z", "role": "adult"}, headers=h(ADMIN_KEY)).json()["url"])
    assert join(client, other, "Z", "kid-0011223344556677@family.invalid").status_code == 422


def test_a_new_phone_for_the_same_kid_and_signing_a_lost_phone_out(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    first = redeem(client, code_of(kid_code(client).json()["url"]), "Old phone").json()
    sam_id = first["user_id"]
    again = client.post(f"/family/members/{sam_id}/sign-in-code", headers=h(ADMIN_KEY)).json()
    assert again["no_email"] and again["approved"]
    assert client.get(f"/join/{code_of(again['url'])}/about").json() == {"kid": True, "name": "Sam"}
    second = redeem(client, code_of(again["url"]), "New phone").json()
    assert second["status"] == "signed_in" and second["user_id"] == sam_id and second["key"] != first["key"]
    assert len(fakes.created_immich) == 1                                     # the same account, not a new one
    assert fakes.sessions == {}
    phones = client.get(f"/family/members/{sam_id}/phones", headers=h(ADMIN_KEY)).json()
    assert [p["name"] for p in phones] == ["Old phone", "New phone"]
    # The old phone is lost: signed out alone.
    old = phones[0]["id"]
    assert client.delete(f"/family/members/{sam_id}/phones/{old}", headers=h(ADMIN_KEY)).json() == {"ok": True}
    assert client.get("/family/me", headers=h(first["key"])).status_code == 401
    assert first["key"] not in fakes.immich_users                             # its key is gone from Immich too
    assert client.get("/family/me", headers=h(second["key"])).status_code == 200
    assert [p["name"] for p in client.get(f"/family/members/{sam_id}/phones", headers=h(ADMIN_KEY)).json()] == ["New phone"]
    assert client.delete(f"/family/members/{sam_id}/phones/{old}", headers=h(ADMIN_KEY)).status_code == 404
    assert fakes.sessions == {}


def test_who_may_make_kid_codes_and_manage_a_kids_phones(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    kid_key = redeem(client, code_of(kid_code(client).json()["url"])).json()["key"]
    sam_id = client.get("/family/me", headers=h(kid_key)).json()["id"]
    assert kid_code(client, key=kid_key).status_code == 403                  # kids can't invite
    yanis = adult(client, fakes)
    # Not the admin: no new code for an existing kid, no phones list, no sign-out.
    assert client.post(f"/family/members/{sam_id}/sign-in-code", headers=h(yanis)).status_code == 403
    assert client.post(f"/family/members/{sam_id}/sign-in-code", headers=h(kid_key)).status_code == 403
    assert client.get(f"/family/members/{sam_id}/phones", headers=h(yanis)).status_code == 403
    assert client.delete(f"/family/members/{sam_id}/phones/1", headers=h(yanis)).status_code == 403
    # Only for a kid with no email: never resets the sign-in of someone who has their own.
    assert client.post("/family/members/u-admin/sign-in-code", headers=h(ADMIN_KEY)).status_code == 404
    yanis_id = client.get("/family/me", headers=h(yanis)).json()["id"]
    assert client.post(f"/family/members/{yanis_id}/sign-in-code", headers=h(ADMIN_KEY)).status_code == 404
    assert fakes.updated_immich == [] or all(uid == sam_id for uid, _ in fakes.updated_immich)


def test_an_adults_kid_code_waits_for_the_admin(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    yanis = adult(client, fakes)
    inv = kid_code(client, key=yanis, name="Nour").json()
    assert inv["approved"] is False
    before = len(fakes.created_immich)
    r = redeem(client, code_of(inv["url"])).json()
    assert r["status"] == "pending" and "key" not in r and len(fakes.created_immich) == before
    rid, secret = r["request_id"], r["secret"]
    key = lambda s=secret: client.post(f"/join/requests/{rid}/kid", json={"secret": s, "device": "Galaxy"})
    assert key().status_code == 409                                           # not approved yet
    st = client.get(f"/join/requests/{rid}?secret={secret}").json()
    assert st == {"status": "pending", "name": "Nour", "email": "", "kid": True}
    pending = client.get("/family/requests", headers=h(ADMIN_KEY)).json()
    assert pending[0]["no_email"] is True and pending[0]["email"] == "" and pending[0]["invited_by"] == "Yanis"
    assert client.post(f"/family/requests/{rid}/approve", headers=h(ADMIN_KEY)).status_code == 200
    assert fakes.created_immich[-1]["email"].endswith("@family.invalid")
    assert [u["email"] for u in fakes.pocket_users.values()] == ["yanis@example.org"]   # no passkey account for Nour
    st = client.get(f"/join/requests/{rid}?secret={secret}").json()
    assert st["status"] == "approved" and "setup_url" not in st
    assert key(s="wrong").status_code == 404
    # Never a password for a kid's account.
    assert client.post(f"/join/requests/{rid}/password", json={"secret": secret, "password": "x" * 12}).status_code == 409
    out = key().json()
    assert out["status"] == "signed_in" and out["name"] == "Nour"
    assert client.get("/family/me", headers=h(out["key"])).json()["role"] == "kid"
    assert key().status_code == 409                                           # once only


def test_kid_sign_in_needs_immichs_password_login_and_leaves_nothing_half_made(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    code = code_of(kid_code(client).json()["url"])
    fakes.password_login = False
    res = redeem(client, code)
    assert res.status_code == 503 and "Password Login" in res.json()["detail"]
    made = next(u["id"] for u in fakes.immich_users.values() if u["email"] == fakes.created_immich[0]["email"])
    assert fakes.deleted_immich == [made]                                      # the empty account went again
    assert [m["name"] for m in client.get("/family/members", headers=h(ADMIN_KEY)).json()] == ["Massi"]
    fakes.password_login = True
    fakes.update_allowed = False
    res = redeem(client, code)                                                 # the code was not used up
    assert res.status_code == 503 and "adminUser.update" in res.json()["detail"]
    fakes.update_allowed = True
    assert redeem(client, code).json()["status"] == "signed_in"


def test_old_kids_with_an_email_keep_working(env):
    client, fakes = env
    client.get("/family/me", headers=h(ADMIN_KEY))
    inv = client.post("/family/invites", json={"name": "Sara", "role": "kid"}, headers=h(ADMIN_KEY)).json()
    assert inv["no_email"] is False and inv["expires_at"] > __import__("time").time() + 47 * 3600
    r = join(client, code_of(inv["url"]), "Sara", "massi+sara@example.org").json()
    assert r["status"] == "approved"
    st = client.get(f"/join/requests/{r['request_id']}?secret={r['secret']}").json()
    assert st["setup_url"] and st["email"] == "massi+sara@example.org"
    sara = next(m for m in client.get("/family/members", headers=h(ADMIN_KEY)).json() if m["name"] == "Sara")
    assert sara["email"] == "massi+sara@example.org" and sara["no_email"] is False
