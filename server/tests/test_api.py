"""End-to-end tests: a fake phone encrypts like the real app (libsodium via PyNaCl)."""
import base64
import hashlib
import json
import os
from pathlib import Path

import nacl.pwhash
import nacl.secret
import nacl.utils
from nacl.bindings import (
    crypto_secretstream_xchacha20poly1305_init_pull,
    crypto_secretstream_xchacha20poly1305_init_push,
    crypto_secretstream_xchacha20poly1305_pull,
    crypto_secretstream_xchacha20poly1305_push,
    crypto_secretstream_xchacha20poly1305_state,
    crypto_secretstream_xchacha20poly1305_TAG_FINAL,
    crypto_secretstream_xchacha20poly1305_TAG_MESSAGE,
)
from nacl.public import PrivateKey
import pytest
from fastapi.testclient import TestClient

from bippic_server.main import create_app

ADMIN = "a" * 40
SECRET_MARKER = b"BIPPIC-PLAINTEXT-MARKER"   # must never reach the server's disk
CHUNK = 64 * 1024                                # small chunks so tests use several parts


def b64(b: bytes) -> str:
    return base64.b64encode(b).decode()


def seal(data: bytes, key: bytes) -> dict:
    nonce = nacl.utils.random(24)
    return {"enc": b64(nacl.secret.SecretBox(key).encrypt(data, nonce).ciphertext), "nonce": b64(nonce)}


def unseal(sealed: dict, key: bytes) -> bytes:
    return nacl.secret.SecretBox(key).decrypt(base64.b64decode(sealed["enc"]), base64.b64decode(sealed["nonce"]))


def encrypt_stream(data: bytes, key: bytes) -> bytes:
    state = crypto_secretstream_xchacha20poly1305_state()
    out = bytearray(crypto_secretstream_xchacha20poly1305_init_push(state, key))
    chunks = [data[i:i + CHUNK] for i in range(0, len(data), CHUNK)] or [b""]
    for i, c in enumerate(chunks):
        tag = (crypto_secretstream_xchacha20poly1305_TAG_FINAL if i == len(chunks) - 1
               else crypto_secretstream_xchacha20poly1305_TAG_MESSAGE)
        out += crypto_secretstream_xchacha20poly1305_push(state, c, tag=tag)
    return bytes(out)


def decrypt_stream(blob: bytes, key: bytes) -> bytes:
    state = crypto_secretstream_xchacha20poly1305_state()
    crypto_secretstream_xchacha20poly1305_init_pull(state, blob[:24], key)
    out, pos, step = bytearray(), 24, CHUNK + 17
    while pos < len(blob):
        msg, tag = crypto_secretstream_xchacha20poly1305_pull(state, blob[pos:pos + step])
        out += msg
        pos += step
    assert tag == crypto_secretstream_xchacha20poly1305_TAG_FINAL
    return bytes(out)


@pytest.fixture()
def server(tmp_path: Path):
    return TestClient(create_app(tmp_path, ADMIN)), tmp_path


def admin_h():
    return {"Authorization": f"Bearer {ADMIN}"}


def new_phone(client, name="Massi"):
    r = client.post("/admin/people", json={"name": name}, headers=admin_h())
    assert r.status_code == 200
    code = r.json()["pairing_code"]
    r = client.post("/pair", json={"code": code.lower(), "device_name": f"{name}'s phone"})
    assert r.status_code == 200, r.text
    return {"Authorization": f"Bearer {r.json()['token']}"}, code


def set_up_keys(client, h):
    mk = nacl.utils.random(32)
    salt = nacl.utils.random(16)
    kek = nacl.pwhash.argon2id.kdf(32, b"correct horse battery", salt,
                                   opslimit=nacl.pwhash.argon2id.OPSLIMIT_INTERACTIVE,
                                   memlimit=nacl.pwhash.argon2id.MEMLIMIT_INTERACTIVE)
    recovery = nacl.utils.random(32)
    ident = PrivateKey.generate()
    body = {"master_key": seal(mk, kek), "kek_salt": b64(salt),
            "kek_ops_limit": nacl.pwhash.argon2id.OPSLIMIT_INTERACTIVE,
            "kek_mem_limit": nacl.pwhash.argon2id.MEMLIMIT_INTERACTIVE,
            "recovery_master_key": seal(mk, recovery), "public_key": b64(bytes(ident.public_key)),
            "private_key": seal(bytes(ident), mk)}
    assert client.put("/keys", json=body, headers=h).status_code == 200
    return mk, kek


def upload(client, h, blob: bytes, part=100_000) -> str:
    oid = client.post("/uploads", headers=h).json()["id"]
    parts = [blob[i:i + part] for i in range(0, len(blob), part)]
    for n, p in enumerate(parts):
        assert client.put(f"/uploads/{oid}/parts/{n}", content=p, headers=h).status_code == 200
    r = client.post(f"/uploads/{oid}/complete", json={"parts": len(parts)}, headers=h)
    assert r.status_code == 200, r.text
    return oid


def back_up_photo(client, h, mk, album_id, ck, photo: bytes, name="IMG_0001.jpg"):
    fk = nacl.utils.random(32)
    content = upload(client, h, encrypt_stream(photo, fk))
    thumb = upload(client, h, encrypt_stream(photo[:2000], fk))
    meta = json.dumps({"name": name, "taken": "2026-07-14T18:03:00", "gps": [36.75, 3.06]}).encode()
    dedup = hashlib.blake2b(photo, key=mk, digest_size=32).hexdigest()
    r = client.post("/files", json={"album_id": album_id, "content_id": content, "thumb_id": thumb,
                                    "key": seal(fk, ck), "meta": seal(meta, fk), "dedup_hash": dedup},
                    headers=h)
    return r, fk, dedup


def new_album(client, h, mk, name=b"Camera"):
    ck = nacl.utils.random(32)
    r = client.post("/albums", json={"key": seal(ck, mk), "meta": seal(name, ck)}, headers=h)
    assert r.status_code == 200
    return r.json()["id"], ck


# ---------- tests ----------

def test_health_needs_no_token(server):
    client, _ = server
    assert client.get("/health").json()["status"] == "ok"


def test_admin_and_device_tokens_are_checked(server):
    client, _ = server
    assert client.post("/admin/people", json={"name": "x"}).status_code == 401
    assert client.post("/admin/people", json={"name": "x"},
                       headers={"Authorization": "Bearer nope"}).status_code == 401
    assert client.get("/me", headers={"Authorization": "Bearer nope"}).status_code == 401


def test_pairing_code_works_once_and_guessing_is_slowed(server):
    client, _ = server
    h, code = new_phone(client)
    assert client.get("/me", headers=h).json()["name"] == "Massi"
    assert client.post("/pair", json={"code": code, "device_name": "again"}).status_code == 403
    for _ in range(4):
        client.post("/pair", json={"code": "WRONGCOD", "device_name": "x"})
    assert client.post("/pair", json={"code": "WRONGCOD", "device_name": "x"}).status_code == 429


def test_short_admin_token_refused(tmp_path):
    with pytest.raises(RuntimeError):
        create_app(tmp_path, "short")


def test_keys_are_set_once_and_unlock_with_passphrase(server):
    client, _ = server
    h, _ = new_phone(client)
    mk, kek = set_up_keys(client, h)
    got = client.get("/keys", headers=h).json()
    assert unseal(got["master_key"], kek) == mk
    again = {**got, "kek_ops_limit": got["kek_ops_limit"], "kek_mem_limit": got["kek_mem_limit"]}
    assert client.put("/keys", json=again, headers=h).status_code == 409


def test_backup_sync_download_round_trip(server):
    client, data_dir = server
    h, _ = new_phone(client)
    mk, _ = set_up_keys(client, h)
    album_id, ck = new_album(client, h, mk)
    photo = SECRET_MARKER + os.urandom(300_000) + SECRET_MARKER
    r, fk, dedup = back_up_photo(client, h, mk, album_id, ck, photo)
    assert r.status_code == 200, r.text
    file_id = r.json()["id"]

    # A second phone of the same person syncs and decrypts everything.
    s = client.get("/sync?since=0", headers=h).json()
    assert [a["id"] for a in s["albums"]] == [album_id] and not s["more"]
    album = s["albums"][0]
    ck2 = unseal(album["key"], mk)
    assert unseal(album["meta"], ck2) == b"Camera"
    f = s["files"][0]
    fk2 = unseal(f["key"], ck2)
    assert json.loads(unseal(f["meta"], fk2))["name"] == "IMG_0001.jpg"
    blob = client.get(f"/files/{file_id}/content", headers=h).content
    assert decrypt_stream(blob, fk2) == photo

    # Video seeking: byte ranges.
    r = client.get(f"/files/{file_id}/content", headers={**h, "Range": "bytes=24-123"})
    assert r.status_code == 206 and r.content == blob[24:124]
    assert r.headers["content-range"] == f"bytes 24-123/{len(blob)}"
    assert client.get(f"/files/{file_id}/content", headers={**h, "Range": "bytes=-10"}).content == blob[-10:]

    # Same photo again: refused as a duplicate.
    r, _, _ = back_up_photo(client, h, mk, album_id, ck, photo)
    assert r.status_code == 409
    assert client.get(f"/files/exists?dedup_hash={dedup}", headers=h).json()["file_id"] == file_id

    # Nothing in clear anywhere on the server's disk.
    for p in data_dir.rglob("*"):
        if p.is_file():
            raw = p.read_bytes()
            assert SECRET_MARKER not in raw and b"IMG_0001" not in raw and b"Camera" not in raw, p


def test_resumable_upload_reports_missing_parts(server):
    client, _ = server
    h, _ = new_phone(client)
    oid = client.post("/uploads", headers=h).json()["id"]
    client.put(f"/uploads/{oid}/parts/0", content=b"a" * 10, headers=h)
    client.put(f"/uploads/{oid}/parts/2", content=b"c" * 10, headers=h)
    assert client.get(f"/uploads/{oid}", headers=h).json()["parts_received"] == [0, 2]
    r = client.post(f"/uploads/{oid}/complete", json={"parts": 3}, headers=h)
    assert r.status_code == 409 and r.json()["detail"]["missing"] == [1]
    client.put(f"/uploads/{oid}/parts/1", content=b"x" * 10, headers=h)
    client.put(f"/uploads/{oid}/parts/1", content=b"b" * 10, headers=h)   # resent: replaces
    assert client.post(f"/uploads/{oid}/complete", json={"parts": 3}, headers=h).json()["size"] == 30


def test_trash_restore_delete_and_tombstone(server):
    client, data_dir = server
    h, _ = new_phone(client)
    mk, _ = set_up_keys(client, h)
    album_id, ck = new_album(client, h, mk)
    r, _, _ = back_up_photo(client, h, mk, album_id, ck, os.urandom(5000))
    fid = r.json()["id"]
    cursor = client.get("/sync?since=0", headers=h).json()["cursor"]
    assert client.delete(f"/files/{fid}", headers=h).status_code == 409        # not in trash yet
    assert client.post(f"/files/{fid}/trash", headers=h).status_code == 200
    assert client.post(f"/files/{fid}/restore", headers=h).status_code == 200
    client.post(f"/files/{fid}/trash", headers=h)
    assert client.delete(f"/files/{fid}", headers=h).status_code == 200
    s = client.get(f"/sync?since={cursor}", headers=h).json()
    assert s["files"][-1] == {"id": fid, "seq": s["files"][-1]["seq"], "deleted": True}
    assert not list((data_dir / "objects").rglob("*.*")) and not any(
        p.is_file() for p in (data_dir / "objects").rglob("*"))
    assert client.get(f"/files/{fid}/content", headers=h).status_code == 404
    assert client.delete(f"/albums/{album_id}", headers=h).status_code == 200


def test_people_cannot_see_each_other(server):
    client, _ = server
    h1, _ = new_phone(client, "Massi")
    h2, _ = new_phone(client, "Lina")
    mk, _ = set_up_keys(client, h1)
    album_id, ck = new_album(client, h1, mk)
    r, _, _ = back_up_photo(client, h1, mk, album_id, ck, os.urandom(5000))
    fid = r.json()["id"]
    assert client.get(f"/files/{fid}/content", headers=h2).status_code == 404
    assert client.get("/sync?since=0", headers=h2).json() == {"albums": [], "files": [], "cursor": 0, "more": False}
    assert client.post(f"/files/{fid}/trash", headers=h2).status_code == 404
    oid = client.post("/uploads", headers=h1).json()["id"]
    assert client.put(f"/uploads/{oid}/parts/0", content=b"x", headers=h2).status_code == 404
    # Lina can fetch Massi's public key (for sharing later), nothing else.
    assert client.get("/people/1/public-key", headers=h2).status_code == 200


def test_upload_ids_cannot_escape_the_data_folder(server):
    client, _ = server
    h, _ = new_phone(client)
    assert client.get("/uploads/..%2F..%2Fbippic.db", headers=h).status_code == 404
    assert client.put("/uploads/../x/parts/0", content=b"x", headers=h).status_code in (404, 405)


def test_revoked_device_is_locked_out(server):
    client, _ = server
    h, _ = new_phone(client)
    me = client.get("/me", headers=h).json()
    assert client.delete(f"/devices/{me['device_id']}", headers=h).status_code == 200
    assert client.get("/me", headers=h).status_code == 401
