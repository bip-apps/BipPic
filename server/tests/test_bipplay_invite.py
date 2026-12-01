"""BipPlay invite pages: shown and served only for invites BipPlay's server says are valid."""
import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient

from bippic_server.bipplay_invite import bipplay_router

TOKEN = "t" * 40


def make(valid=True, app_ready=True):
    seen = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.headers.get("x-bipplay-invite-page") != TOKEN:
            return httpx.Response(404)
        path = request.url.path
        if path == "/invites/page/good-code" and valid:
            return httpx.Response(200, json={"name": "Lina", "kind": "kid", "age": 6, "by": "Massi", "expiresAt": 1798000000,
                                             "server": "https://home.example.ts.net", "lan": "192.168.50.2"})
        if path == "/invites/page/good-code/app" and valid and app_ready:
            return httpx.Response(200, content=b"PK-apk", headers={"content-length": "6"})
        return httpx.Response(404)

    app = FastAPI()
    app.include_router(bipplay_router("http://bipplay-server:8787", TOKEN,
                                      httpx.Client(transport=httpx.MockTransport(handler))))
    return TestClient(app), seen


def test_page_and_download():
    c, seen = make()
    page = c.get("/join/bipplay/good-code")
    assert page.status_code == 200 and "Hi Lina" in page.text and "safe for kids" in page.text
    assert "intent://invite?c=good-code&amp;s=https%3A%2F%2Fhome.example.ts.net&amp;l=192.168.50.2&amp;k=kid&amp;n=Lina&amp;a=6" in page.text
    assert "Kids mode starts at once" in page.text
    assert page.headers["cache-control"] == "no-store"
    apk = c.get("/join/bipplay/good-code/BipPlay.apk")
    assert apk.content == b"PK-apk" and apk.headers["content-type"] == "application/vnd.android.package-archive"
    assert all(r.headers["x-bipplay-invite-page"] == TOKEN for r in seen)


def test_invalid_or_unreachable():
    c, _ = make(valid=False)
    assert c.get("/join/bipplay/good-code").status_code == 404
    assert c.get("/join/bipplay/good-code/BipPlay.apk").status_code == 404
    assert c.get("/join/bipplay/" + "x" * 80).status_code == 404

    def down(request):
        raise httpx.ConnectError("down")

    app = FastAPI()
    app.include_router(bipplay_router("http://bipplay-server:8787", TOKEN, httpx.Client(transport=httpx.MockTransport(down))))
    assert TestClient(app).get("/join/bipplay/good-code").status_code == 503
