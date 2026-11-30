"""The "for friends" download page: only the clean builds kept in <data>/app/public."""
from pathlib import Path

from fastapi.testclient import TestClient

from bippic_server.main import create_app


def test_friends_page_offers_only_the_public_files(tmp_path: Path):
    app = create_app(tmp_path, "admin-token-that-is-long-enough-123456")
    c = TestClient(app)
    page = c.get("/family/get")
    assert page.status_code == 200 and "No apps to download" in page.text
    pub = tmp_path / "app" / "public"
    pub.mkdir(parents=True)
    (pub / "BipPlay.apk").write_bytes(b"apk")
    (tmp_path / "app" / "BipPic.apk").write_bytes(b"family build")       # the household build: never here
    page = c.get("/family/get").text
    assert "/family/get/BipPlay.apk" in page and "/family/get/BipPic.apk" not in page
    assert c.get("/family/get/BipPlay.apk").content == b"apk"
    assert c.get("/family/get/BipPic.apk").status_code == 404
    assert c.get("/family/get/..%2Fapp%2FBipPic.apk").status_code == 404
    assert c.get("/family/get/version.json").status_code == 404


def test_friends_page_points_to_the_public_apps_and_bip_home(tmp_path: Path):
    """Others get the public apps (github.com/bip-apps) and the bip-home installer (owner, 2026-11-30)."""
    app = create_app(tmp_path, "admin-token-that-is-long-enough-123456")
    c = TestClient(app)
    pub = tmp_path / "app" / "public"
    pub.mkdir(parents=True)
    (pub / "BipPlay.apk").write_bytes(b"apk")
    (pub / "Household.apk").write_bytes(b"any other file: never offered here")   # only the listed public apps
    page = c.get("/family/get").text
    assert "/family/get/BipPlay.apk" in page and "Household" not in page
    assert "raw.githubusercontent.com/bip-apps/bip-home/main/install.sh" in page and "github.com/bip-apps" in page
    assert c.get("/family/get/Household.apk").status_code == 404
    assert c.get("/family/get/BipPlay.apk").headers["content-type"] == "application/vnd.android.package-archive"


def test_family_needs_its_own_addresses(monkeypatch):
    """No built-in addresses: a server never points at someone else's (owner, 2026-11-30)."""
    import pytest
    from bippic_server import main
    monkeypatch.setenv("BIPPIC_IMMICH_ADMIN_KEY", "k")
    monkeypatch.setenv("BIPPIC_POCKETID_API_KEY", "k")
    monkeypatch.delenv("BIPPIC_PUBLIC_URL", raising=False)
    monkeypatch.setenv("BIPPIC_POCKETID_PUBLIC_URL", "https://auth.example.org")
    with pytest.raises(RuntimeError, match="BIPPIC_PUBLIC_URL"):
        main.build_app()
