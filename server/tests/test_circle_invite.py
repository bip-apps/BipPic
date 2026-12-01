"""Circle invites: one QR code (BipPic's invite page) for the family photos and BipPlay's videos."""
import time
import urllib.parse

import httpx
import pytest
from fastapi.testclient import TestClient

from bippic_server.bipplay_invite import BipPlay, circle_code
from bippic_server.family import FamilyConfig
from bippic_server.main import create_app
from test_family import ADMIN_KEY, Fakes, code_of, h, join

TOKEN = "k" * 40                       # the shared token (BIPPIC_BIPPLAY_INVITE_TOKEN = BIPPLAY_INVITE_PAGE_TOKEN)


class FakeBipPlay:
    """BipPlay's server as seen over the private network: its invites by code, and who asked for what."""

    def __init__(self):
        self.invites = {}
        self.created = []
        self.down = False

    def add(self, code, name="Lina", kind="kid", age=6, photos=False):
        link = f"bipplay://invite?c={code}&s=https%3A%2F%2Fhome.example.ts.net"
        if kind == "kid":
            link += f"&k=kid&n={urllib.parse.quote(name)}&a={age}"
        self.invites[code] = {"name": name, "kind": kind, "age": age, "by": "Nadia", "photos": photos,
                              "expiresAt": int(time.time()) + 7 * 86400, "server": "https://home.example.ts.net",
                              "app_link": link}

    def handler(self, request: httpx.Request) -> httpx.Response:
        if self.down:
            raise httpx.ConnectError("down")
        if request.headers.get("x-bipplay-invite-page") != TOKEN:
            return httpx.Response(404)
        path = request.url.path
        if path == "/invites/internal" and request.method == "POST":
            import json
            body = json.loads(request.content)
            self.created.append(body)
            self.add(body["code"], body["name"], body["kind"], body.get("age"))
            return httpx.Response(200, json={"app_link": self.invites[body["code"]]["app_link"], "expiresAt": 1})
        if path.startswith("/invites/page/"):
            code = path.split("/")[3]
            return httpx.Response(200, json=self.invites[code]) if code in self.invites else httpx.Response(404)
        return httpx.Response(404)


@pytest.fixture()
def circle(tmp_path):
    fakes, bt = Fakes(), FakeBipPlay()
    apk = tmp_path / "BipPic.apk"
    apk.write_bytes(b"PK-fake-apk")
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url="https://photos.example.org", admin_email="Massi@example.org", apk_path=apk, tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(fakes.handler)))
    link = BipPlay("http://bipplay-server:8787", TOKEN, httpx.Client(transport=httpx.MockTransport(bt.handler)))
    return TestClient(create_app(tmp_path, "a" * 40, cfg, link)), fakes, bt


def invite(client, **body):
    return client.post("/family/invites", json={"name": "Lina", "role": "kid", **body}, headers=h(ADMIN_KEY))


def test_circle_code_is_the_same_on_both_servers():
    """BipPlay's bipplay_server.invites.circle_code must give exactly this too (its test checks the same)."""
    assert circle_code(TOKEN, "photo-code-1234567890") == "9iSd3oaSKW14cN_maDjU5cxj5WFdJ1ta"


def test_photos_and_videos_in_one_qr_code(circle):
    client, _, bt = circle
    assert client.get("/family/me", headers=h(ADMIN_KEY)).json()["can_invite_videos"] is True
    assert invite(client, videos=True, age=30).status_code == 422                     # kids' ages: 3 to 17
    inv = invite(client, videos=True, age=6).json()
    code = code_of(inv["url"])
    assert inv["videos"] and inv["qr_link"] == inv["url"] == f"https://photos.example.org/join/{code}"   # the one QR
    # BipPlay was asked for the video half, with the code worked out from this one, and the kid's age.
    assert bt.created == [{"code": circle_code(TOKEN, code), "name": "Lina", "kind": "kid", "age": 6, "by": "Massi"}]
    assert inv["videos_link"].startswith(f"bipplay://invite?c={circle_code(TOKEN, code)}&")

    page = client.get(f"/join/{code}")
    assert page.status_code == 200 and page.headers["cache-control"] == "no-store"
    assert "1 · Photos: BipPic" in page.text and "2 · Videos: BipPlay" in page.text
    assert f'href="/join/{code}/BipPic.apk"' in page.text and "bippic://join?" in page.text
    vcode = circle_code(TOKEN, code)
    assert f'/join/bipplay/{vcode}/BipPlay.apk' in page.text
    assert f"intent://invite?c={vcode}&amp;s=https%3A%2F%2Fhome.example.ts.net&amp;k=kid&amp;n=Lina&amp;a=6" in page.text
    assert "Kids mode starts at once" in page.text

    # BipPlay's own scanner, given the page link: its app link.
    assert client.get(f"/join/{code}/videos").json() == {"app_link": bt.invites[vcode]["app_link"]}
    # BipPic's join: the kid's request (role kid), and the BipPlay link to offer next.
    r = join(client, code).json()
    assert r["status"] == "approved" and r["videos_link"] == bt.invites[vcode]["app_link"]


def test_photos_only_and_who_may_ask_for_videos(circle, tmp_path):
    client, fakes, bt = circle
    inv = invite(client).json()                                    # "Photos only": BipPlay isn't asked
    assert inv["videos"] is False and "videos_link" not in inv and bt.created == []
    page = client.get(f"/join/{code_of(inv['url'])}").text
    assert "BipPlay" not in page and "Already have BipPic? Open it" in page
    assert client.get(f"/join/{code_of(inv['url'])}/videos").status_code == 404
    # An adult can invite to photos, not to videos (that would make a BipPlay invite without a parent).
    fakes.immich_users["key-adult"] = {"id": "u-adult", "email": "nadia@example.org", "name": "Nadia"}
    assert client.get("/family/me", headers=h("key-adult")).json()["can_invite_videos"] is False
    assert client.post("/family/invites", json={"name": "Sam", "role": "adult", "videos": True},
                       headers=h("key-adult")).status_code == 403


def test_without_bipplay_linked(tmp_path):
    fakes = Fakes()
    cfg = FamilyConfig(immich_url="http://immich", immich_admin_key="immich-admin-secret", pocket_url="http://pocket",
                       pocket_api_key="pocket-secret", pocket_public_url="https://auth.example.org",
                       public_url="https://photos.example.org", admin_email="Massi@example.org", tv_sync=False,
                       client=httpx.Client(transport=httpx.MockTransport(fakes.handler)))
    client = TestClient(create_app(tmp_path, "a" * 40, cfg))
    assert client.get("/family/me", headers=h(ADMIN_KEY)).json()["can_invite_videos"] is False
    assert invite(client, videos=True).status_code == 409


def test_each_half_is_used_and_expires_on_its_own(circle):
    client, _, bt = circle
    code = code_of(invite(client, videos=True, age=6).json()["url"])
    vcode = circle_code(TOKEN, code)

    # Videos used (or expired) first: the page still offers the photos, and says so for the videos.
    saved = bt.invites.pop(vcode)
    page = client.get(f"/join/{code}").text
    assert "Download BipPic" in page and "video part of this invite is used or expired" in page
    assert "intent://" not in page
    assert client.get(f"/join/{code}/videos").status_code == 404
    bt.invites[vcode] = saved

    # Photos used: the page now only offers the videos.
    assert join(client, code).status_code == 200
    page = client.get(f"/join/{code}").text
    assert "already used or expired" in page and "Download BipPic" not in page and "intent://invite?" in page
    assert client.get(f"/join/{code}/BipPic.apk").status_code == 404
    assert client.get(f"/join/{code}/videos").status_code == 200

    # BipPlay unreachable and the photo half used: nothing to show, try later.
    bt.down = True
    assert client.get(f"/join/{code}").status_code == 503
    bt.down = False
    # Both used: the page shows nothing at all.
    bt.invites.pop(vcode)
    assert client.get(f"/join/{code}").status_code == 404
    assert client.get(f"/join/{code}/videos").status_code == 404


def test_bipplay_down_when_inviting_gives_a_photos_only_invite(circle):
    client, _, bt = circle
    bt.down = True
    inv = invite(client, videos=True, age=6).json()
    assert inv["videos"] is False and "Photos only" in inv["videos_problem"]
    bt.down = False
    assert "BipPlay" not in client.get(f"/join/{code_of(inv['url'])}").text


def test_circle_invite_made_in_bipplay(circle):
    """BipPlay's "Also invite to photos": the photo half is made here when the page is first opened,
    and always waits for the admin's approval."""
    client, _, bt = circle
    photo_code = "Pc0de-made-in-bipplay-123"
    bt.add(circle_code(TOKEN, photo_code), name="Sam", kind="adult", photos=True)
    page = client.get(f"/join/{photo_code}")
    assert page.status_code == 200 and "Hi Sam" in page.text and "Nadia" in page.text
    assert "1 · Photos: BipPic" in page.text and "2 · Videos: BipPlay" in page.text
    r = join(client, photo_code, name="Sam", email="sam@example.org").json()
    assert r["status"] == "pending" and r["videos_link"].startswith("bipplay://invite?")
    reqs = client.get("/family/requests", headers=h(ADMIN_KEY)).json()
    assert [(x["name"], x["role"]) for x in reqs] == [("Sam", "adult")]

    # A BipPlay invite that isn't marked "photos" never makes a photo invite; unknown codes show nothing.
    other = "Pc0de-not-a-circle-12345"
    bt.add(circle_code(TOKEN, other), name="Eve", kind="adult", photos=False)
    assert client.get(f"/join/{other}").status_code == 404
    assert join(client, other, name="Eve", email="eve@example.org").status_code == 404
    assert client.get("/join/never-made-anywhere-1234").status_code == 404
    assert client.get("/join/never-made-anywhere-1234/videos").status_code == 404


def test_a_kid_sign_in_code_with_videos(circle):
    """Add a kid (no email) with "Photos and videos": one QR code, BipPlay in kids mode for their age."""
    client, fakes, bt = circle
    inv = invite(client, name="Sam", videos=True, age=8, no_email=True).json()
    assert inv["videos"] and inv["no_email"] and bt.created[-1]["kind"] == "kid" and bt.created[-1]["age"] == 8
    code = code_of(inv["url"])
    page = client.get(f"/join/{code}").text
    assert "No email, no password" in page and "Photos: 30 minutes; videos: 7 days" in page
    out = client.post(f"/join/{code}/kid", json={"device": "Tablet"}).json()
    assert out["status"] == "signed_in" and out["videos_link"].startswith("bipplay://invite?")
    assert fakes.created_immich[-1]["email"].endswith("@family.invalid")
