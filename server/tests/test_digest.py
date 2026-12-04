"""The weekly family digest (digest.py): only the family TV set, cut per member, kids get the simple version."""
import time
import uuid
from datetime import datetime, timezone

import httpx

from bippic_server import digest as digest_mod
from bippic_server.db import now
from bippic_server.digest import DAY_MS, EMPTY, EMPTY_WITH_MEMORIES, week_end
from test_friends import ADMIN, ADULT, ADULT2, KID, h, make, new_friend

OWNERS = {ADMIN: "u-admin", ADULT: "u-adult", ADULT2: "u-adult2", KID: "u-kid"}


def env(tmp_path):
    client, fake, app = make(tmp_path)
    # Everyone joined long ago (make() just created them), except where a test says otherwise.
    with app.state.db.tx() as c:
        c.execute("UPDATE members SET created_at = ?", (now() - 90 * 86400,))
    return client, app


def add(app, taken: int, owner="u-adult", video=False, auto=None) -> str:
    aid = str(uuid.uuid4())
    with app.state.db.tx() as c:
        c.execute("INSERT INTO tv_assets (id, owner, taken, video, city, ratio, auto, seen_at) VALUES (?,?,?,?,?,?,?,?)",
                  (aid, owner, taken, int(video), "Lyon", 1.5, auto, now()))
    app.state.tv.invalidate()
    return aid


def fresh(app):
    """Forget built digests (the tests change the data between calls)."""
    app.state.digest._cache.clear()
    app.state.tv.invalidate()


def week(client, key=ADULT, tz=0) -> dict:
    r = client.get(f"/family/digest?tz={tz}", headers=h(key))
    assert r.status_code == 200, r.text
    return r.json()


def now_digest(client, key=ADULT) -> dict:
    r = client.post("/family/digest/now", headers=h(key))
    assert r.status_code == 200, r.text
    return r.json()


def in_week(i: int) -> int:
    """A time inside the current weekly period (UTC), [i] hours after it starts."""
    end = week_end(int(time.time() * 1000), 0)
    return end - 7 * DAY_MS + 3_600_000 * (i + 1)


def ids(d: dict, k="highlights") -> set:
    return {x["id"] for x in d[k]}


def setup(tmp_path):
    return env(tmp_path)


# ---------------------------------------------------------------- the period

def test_week_ends_on_sunday_evening_local_time():
    # Wednesday 2026-12-02 12:00 UTC -> Sunday 2026-11-29 18:00 UTC.
    wed = int(datetime(2026, 12, 2, 12, tzinfo=timezone.utc).timestamp() * 1000)
    assert week_end(wed, 0) == int(datetime(2026, 11, 29, 18, tzinfo=timezone.utc).timestamp() * 1000)
    # Sunday 17:59 local is still last week; 18:00 starts the new one. Paris (UTC+1): 18:00 local = 17:00 UTC.
    sun = int(datetime(2026, 12, 6, 16, 59, tzinfo=timezone.utc).timestamp() * 1000)
    assert week_end(sun, 60) == int(datetime(2026, 11, 29, 17, tzinfo=timezone.utc).timestamp() * 1000)
    assert week_end(sun + 60_000, 60) == int(datetime(2026, 12, 6, 17, tzinfo=timezone.utc).timestamp() * 1000)


# ---------------------------------------------------------------- only the family TV set

def test_only_what_the_family_tv_may_show(tmp_path):
    client, app = setup(tmp_path)
    good = [add(app, in_week(i)) for i in range(4)]
    blurry = add(app, in_week(5), auto="blurry")
    shot = add(app, in_week(6), auto="screenshot")
    hidden = add(app, in_week(7))
    client.post("/family/tv-hide", json={"asset_ids": [hidden], "label": "1 photo"}, headers=h(ADULT2))
    d = week(client)
    assert ids(d) == set(good)
    assert d["photos"] == 4 and d["videos"] == 0
    # A whole period hidden from the TV: none of it either.
    with app.state.db.tx() as c:
        c.execute("INSERT INTO tv_rules (owner, kind, value, label, created_at) VALUES (?,?,?,?,?)",
                  ("u-adult", "range", f"{in_week(0) - 1}:{in_week(1) + 1}", "two hours", now()))
    fresh(app)
    d = week(client)
    assert ids(d) == set(good[2:]) and d["photos"] == 2
    for x in (blurry, shot, hidden, good[0], good[1]):
        assert client.get(f"/family/digest/photo/{x}", headers=h(ADULT)).status_code == 404


def test_hidden_after_it_was_built_disappears_at_once(tmp_path):
    client, app = setup(tmp_path)
    a, b, c = (add(app, in_week(i)) for i in range(3))
    assert ids(week(client)) == {a, b, c}
    client.post("/family/tv-hide", json={"asset_ids": [b], "label": "1 photo"}, headers=h(ADULT))
    d = week(client)                                     # the built week is kept, but filtered again
    assert ids(d) == {a, c} and d["photos"] == 2


def test_videos_count_but_are_not_highlights(tmp_path):
    client, app = setup(tmp_path)
    p = add(app, in_week(1))
    add(app, in_week(2), video=True)
    d = week(client)
    assert ids(d) == {p} and d["photos"] == 1 and d["videos"] == 1


# ---------------------------------------------------------------- scoring and spread

def test_favourites_hearts_and_people_come_first_and_say_why(tmp_path):
    client, app = setup(tmp_path)
    # 3 days x 6 photos: more than 12, so the score and the spread decide.
    plain = [add(app, in_week(d * 24 + i)) for d in range(3) for i in range(6)]
    fav, loved, people = plain[0], plain[7], plain[13]
    app.state.tv._favorites = {fav}
    app.state.tv._people = [{"id": "p1", "name": "Amina", "assets": {people}}, {"id": "p2", "name": "Yanis", "assets": {people}}]
    with app.state.db.tx() as c:
        c.execute("INSERT INTO frame_hearts (frame_id, frame_name, asset_id, owner, at) VALUES (1, 'Grandma''s TV', ?, 'u-adult', ?)",
                  (loved, now()))
    fresh(app)
    d = week(client)
    why = {x["id"]: x["why"] for x in d["highlights"]}
    assert len(d["highlights"]) == 12
    assert why[fav] == ["favorite"] and why[loved] == ["loved"] and why[people] == ["people"]
    assert d["cover"] == fav                                   # the best one (favourite +3) is the cover
    assert [x["taken"] for x in d["highlights"]] == sorted(x["taken"] for x in d["highlights"])   # told in order
    # Spread: every day has some.
    days = {datetime.fromtimestamp(x["taken"] / 1000, tz=timezone.utc).date() for x in d["highlights"]}
    assert len(days) >= 3


def test_spread_across_members(tmp_path):
    client, app = setup(tmp_path)
    mine = [add(app, in_week(i), owner="u-adult") for i in range(20)]
    theirs = [add(app, in_week(30 + i), owner="u-adult2") for i in range(3)]
    d = week(client)
    assert set(theirs) <= ids(d)                         # newest-first alone would have kept only one person's
    assert {x["by"] for x in d["highlights"]} == {"Bo", "Di"}


# ---------------------------------------------------------------- numbers, people, memories

def test_numbers_who_added_joined_and_hearts_for_adults(tmp_path):
    client, app = setup(tmp_path)
    for i in range(5):
        add(app, in_week(i), owner="u-adult")
    for i in range(2):
        add(app, in_week(10 + i), owner="u-adult2")
    loved = add(app, in_week(20), owner="u-admin")
    end = week_end(int(time.time() * 1000), 0)
    with app.state.db.tx() as c:
        c.execute("UPDATE members SET created_at = ? WHERE immich_id = 'u-kid'", (end // 1000 - 3600,))
        c.execute("INSERT INTO frames (name, created_by, created_at) VALUES ('Grandma''s TV', 'u-adult', ?)", (end // 1000 - 7200,))
        c.execute("INSERT INTO frames (name, created_by, created_at) VALUES ('Old tablet', 'u-adult', ?)", (end // 1000 - 30 * 86400,))
        c.execute("INSERT INTO frame_hearts (frame_id, frame_name, asset_id, owner, at) VALUES (1, 'Grandma''s TV', ?, 'u-admin', ?)",
                  (loved, end // 1000 - 600))
    fresh(app)
    d = week(client)
    assert d["audience"] == "family" and d["kind"] == "week" and d["empty"] is False and d["message"] is None
    assert d["photos"] == 8 and d["people"] == 3
    assert d["by"] == [{"name": "Bo", "count": 5}, {"name": "Di", "count": 2}, {"name": "Ana", "count": 1}]
    assert d["joined"] == {"members": ["Cy"], "frames": ["Grandma's TV"]}
    assert d["hearts"] == {"total": 1, "mine": 0, "frames": ["Grandma's TV"]}
    assert week(client, ADMIN)["hearts"]["mine"] == 1
    # Never a member's email or Immich id.
    text = str(d)
    assert "u-adult" not in text and "@" not in text


def test_kids_get_just_the_highlights(tmp_path):
    client, app = setup(tmp_path)
    for i in range(20):
        add(app, in_week(i), owner="u-adult" if i % 2 else "u-adult2")
    with app.state.db.tx() as c:
        c.execute("INSERT INTO frames (name, created_by, created_at) VALUES ('Grandma''s TV', 'u-adult', ?)", (now() - 3600,))
    fresh(app)
    d = week(client, KID)
    assert d["audience"] == "kid"
    assert d["photos"] is None and d["videos"] is None and d["people"] is None and d["by"] is None and d["hearts"] is None
    assert "frames" not in d["joined"]
    assert 0 < len(d["highlights"]) <= 8
    assert len(week(client, ADULT)["highlights"]) == 12


def test_on_this_day_from_past_years(tmp_path):
    client, app = setup(tmp_path)
    add(app, in_week(1))
    d0 = datetime.fromtimestamp(in_week(30) / 1000, tz=timezone.utc)
    exact = int(d0.replace(year=d0.year - 2).timestamp() * 1000)
    other_day = int(d0.replace(year=d0.year - 3).timestamp() * 1000) - 60 * DAY_MS
    m1 = add(app, exact)
    add(app, other_day)
    hidden = add(app, int(d0.replace(year=d0.year - 4).timestamp() * 1000))
    client.post("/family/tv-hide", json={"asset_ids": [hidden], "label": "1 photo"}, headers=h(ADULT))
    d = week(client)
    assert [(x["id"], x["years_ago"]) for x in d["memories"]] == [(m1, 2)]


def test_empty_week_is_a_friendly_message(tmp_path):
    client, app = setup(tmp_path)
    d = week(client)
    assert d["empty"] is True and d["highlights"] == [] and d["photos"] == 0 and d["message"] == EMPTY
    d0 = datetime.fromtimestamp(in_week(30) / 1000, tz=timezone.utc)
    add(app, int(d0.replace(year=d0.year - 1).timestamp() * 1000))
    fresh(app)
    d = week(client)
    assert d["empty"] is True and len(d["memories"]) == 1 and d["message"] == EMPTY_WITH_MEMORIES
    assert week(client, KID)["message"] == EMPTY_WITH_MEMORIES


# ---------------------------------------------------------------- on demand, and who may ask

def test_on_demand_is_the_last_7_days_up_to_now(tmp_path):
    client, app = setup(tmp_path)
    t = int(time.time() * 1000)
    recent = add(app, t - 3 * 3_600_000)
    old = add(app, t - 9 * DAY_MS)
    d = now_digest(client)
    assert d["kind"] == "now" and recent in ids(d) and old not in ids(d)
    assert d["to"] - d["from"] == 7 * DAY_MS
    assert client.get("/family/digest/now", headers=h(ADULT)).status_code == 405


def test_on_demand_is_limited(tmp_path):
    client, app = setup(tmp_path)
    codes = [client.post("/family/digest/now", headers=h(ADULT)).status_code for _ in range(13)]
    assert codes[:12] == [200] * 12 and codes[12] == 429
    assert client.post("/family/digest/now", headers=h(ADULT2)).status_code == 200      # per person


def test_only_family_members(tmp_path):
    client, app = setup(tmp_path)
    p = add(app, in_week(1))
    week(client)
    # No key, a TV's token: refused.
    for method, path in (("GET", "/family/digest"), ("POST", "/family/digest/now"), ("GET", f"/family/digest/photo/{p}")):
        assert client.request(method, path).status_code == 401
        assert client.request(method, path, headers={"x-tv-token": "a" * 43}).status_code == 401
        assert client.request(method, path, headers=h("not-a-family-key")).status_code == 401
    # A friend's phone: 403 (and its key never reaches Immich).
    fred = new_friend(client)
    for method, path in (("GET", "/family/digest"), ("POST", "/family/digest/now"), ("GET", f"/family/digest/photo/{p}")):
        assert client.request(method, path, headers=h(fred["friend_key"])).status_code == 403
    # A photo frame's key: 403 too.
    new = client.post("/family/frames", json={"name": "Grandma's tablet"}, headers=h(ADULT)).json()
    fk = client.post("/family/frameapp/link", json={"code": new["code"], "device": "Tab"}).json()["frame_key"]
    for method, path in (("GET", "/family/digest"), ("POST", "/family/digest/now"), ("GET", f"/family/digest/photo/{p}")):
        assert client.request(method, path, headers=h(fk)).status_code == 403


def test_pictures_only_from_your_own_digest(tmp_path, monkeypatch):
    client, app = setup(tmp_path)
    p = add(app, in_week(1))
    q = add(app, in_week(100) - 30 * DAY_MS)           # not in any digest
    asked = []

    def fake(method, path, **kw):
        asked.append(path)
        return httpx.Response(200, content=b"jpeg", headers={"content-type": "image/jpeg"})
    monkeypatch.setattr(app.state.tv, "immich", fake)
    assert client.get(f"/family/digest/photo/{p}", headers=h(ADULT)).status_code == 404     # not given yet
    week(client)
    r = client.get(f"/family/digest/photo/{p}?size=preview", headers=h(ADULT))
    assert r.status_code == 200 and r.content == b"jpeg" and asked == [f"/api/assets/{p}/thumbnail?size=preview"]
    assert client.get(f"/family/digest/photo/{p}", headers=h(KID)).status_code == 404       # each member their own
    assert client.get(f"/family/digest/photo/{q}", headers=h(ADULT)).status_code == 404
    assert client.get(f"/family/digest/photo/{p}?size=original", headers=h(ADULT)).status_code == 404
    client.post("/family/tv-hide", json={"asset_ids": [p], "label": "1 photo"}, headers=h(ADULT))
    assert client.get(f"/family/digest/photo/{p}", headers=h(ADULT)).status_code == 404     # hidden since: gone


# ---------------------------------------------------------------- the family TV's "This week" row

def test_tv_this_week_row_only_allowed(tmp_path):
    client, app = setup(tmp_path)
    t = int(time.time() * 1000)
    shown = [add(app, t - DAY_MS * i - 3_600_000) for i in range(4)]
    hidden = add(app, t - 2 * 3_600_000)
    client.post("/family/tv-hide", json={"asset_ids": [hidden], "label": "1 photo"}, headers=h(ADULT))
    fresh(app)
    f = app.state.tv.feed()
    wk = [s for s in f["sections"] if s["kind"] == "week"]
    assert len(wk) == 1 and wk[0]["title"] == "This week"
    assert {i["id"] for i in wk[0]["items"]} == set(shown)


def test_module_writes_nothing(tmp_path):
    client, app = setup(tmp_path)
    add(app, in_week(1))
    tables = lambda: {r[0] for r in app.state.db.r.execute("SELECT name FROM sqlite_master WHERE type = 'table'").fetchall()}
    before = tables()
    week(client); now_digest(client)
    assert tables() == before and not any("digest" in t for t in before)
    assert digest_mod.HIGHLIGHTS == 12 and digest_mod.KID_HIGHLIGHTS == 8
