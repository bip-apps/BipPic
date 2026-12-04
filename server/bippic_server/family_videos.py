"""The family's own videos for BipPlay ("Our videos", owner 2026-12-02), over the PRIVATE link only.

"The public can see my server videos???" No: each family sees only its own videos, from its own server.
BipPlay's home server (the family token, its profiles and kids rules) asks THIS server over the home
server's private Docker network, with the token both servers already share for circle invites
(``BIPPIC_BIPPLAY_INVITE_TOKEN`` here, ``BIPPLAY_INVITE_PAGE_TOKEN`` there). The BipPlay app never talks
to this server for these videos, and nobody else can:

- every route answers 404 unless the request carries that token (32+ characters) in ``X-BipPic-Videos``,
- and 404 when it carries ANY header a proxy adds (the Cloudflare tunnel, Tailscale serve, the Wi-Fi proxy,
  bip-home's Caddy): a request that came through the family's public address or a proxy is never served,
  even with the right token. Only a container on the private network reaches it as it is.

What is served: only VIDEOS of the family TV set (:meth:`TvService.allowed_ids`: shared with the
"Family TV" account, not archived or locked in Immich, not "Not on the family TV" (a photo, an album, a
person or a period hidden from a phone), not left out automatically (duplicates), and never the "Show on
TV" exception a single TV gets for a few hours). The Private vault is end-to-end encrypted and never in
Immich, so it can't be here. Kids (``audience=kid``): BipPic has no kid-only visibility rules of its own,
so a kid gets exactly the family TV set, which the family already curated for the living-room screen;
BipPlay's kids rules come on top (a parent's block still hides one).

Each item: id, when, where (town, country), shape, length, and whose it is (first name, only when more than
one person shares, as on the TV). The picture and the video are proxied by this server (Immich's preview
and its playback encode, with Range): no Immich address, key or original file ever leaves here.
"""
from __future__ import annotations

import hmac
import re
from typing import Optional

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import Response, StreamingResponse

HEADER = "X-BipPic-Videos"
AUDIENCES = ("family", "kid")
MAX_ITEMS = 1000
ASSET_ID = re.compile(r"^[0-9a-fA-F-]{36}$")
# Headers a proxy adds (Cloudflare tunnel, Tailscale serve, nginx / Caddy on the home Wi-Fi). BipPlay's
# server calls straight over the private Docker network and sends none of them.
PROXY_HEADERS = ("x-forwarded-for", "x-forwarded-proto", "x-forwarded-host", "x-real-ip", "forwarded", "via",
                 "cf-connecting-ip", "cf-ray", "cf-ipcountry", "cf-visitor", "cdn-loop",
                 "tailscale-user-login", "tailscale-user-name")


def allowed_videos(tv, audience: str) -> list[dict]:
    """The videos [audience] may see, newest first (see the module notes: kids = the family TV set)."""
    if audience not in AUDIENCES:
        return []
    ok = tv.allowed_ids()
    rows = [dict(r) for r in tv.db.r.execute(
        "SELECT id, owner, taken, city, country, ratio, dur FROM tv_assets WHERE video = 1 ORDER BY taken DESC").fetchall()
        if r["id"] in ok]
    names = {m["immich_id"]: (m["name"] or "").split(" ")[0] for m in
             tv.db.r.execute("SELECT immich_id, name FROM members WHERE status = 'active'").fetchall()}
    several = len({r["owner"] for r in rows}) > 1
    return [{"id": r["id"], "taken": r["taken"], "city": r["city"], "country": r["country"], "ratio": r["ratio"],
             "durationSec": int(r["dur"] or 0), "by": (names.get(r["owner"]) or None) if several else None}
            for r in rows[:MAX_ITEMS]]


def family_videos_router(tv, token: str) -> APIRouter:
    """[tv]: the family TV service (tvfeed.TvService); [token]: the token shared with BipPlay's server."""
    r = APIRouter()

    def private_link_only(request: Request) -> None:
        supplied = request.headers.get(HEADER) or ""
        if len(token) < 32 or not supplied or not hmac.compare_digest(supplied.encode(), token.encode()) \
                or any(h in request.headers for h in PROXY_HEADERS):
            raise HTTPException(404, "Not Found")

    def one(asset_id: str, audience: str) -> None:
        """404 unless this video may be seen by [audience] right now (checked on every request)."""
        if not ASSET_ID.match(asset_id or "") or audience not in AUDIENCES or asset_id not in tv.allowed_ids():
            raise HTTPException(404, "Not Found")
        row = tv.db.r.execute("SELECT video FROM tv_assets WHERE id = ?", (asset_id,)).fetchone()
        if row is None or not row["video"]:
            raise HTTPException(404, "Not Found")

    @r.get("/internal/videos", dependencies=[Depends(private_link_only)])
    def videos(audience: str = "family"):
        if audience not in AUDIENCES:
            raise HTTPException(404, "Not Found")
        items = allowed_videos(tv, audience)
        return {"items": items, "total": len(items)}

    @r.get("/internal/videos/{asset_id}/picture", dependencies=[Depends(private_link_only)])
    def picture(asset_id: str, audience: str = "family", size: str = "preview"):
        one(asset_id, audience)
        if size not in ("thumbnail", "preview"):
            raise HTTPException(404, "Not Found")
        resp = tv.immich("GET", f"/api/assets/{asset_id}/thumbnail?size={size}")
        if resp.status_code != 200:
            raise HTTPException(502, "picture unavailable")
        return Response(resp.content, media_type=resp.headers.get("content-type", "image/jpeg"),
                        headers={"Cache-Control": "private, max-age=86400"})

    @r.get("/internal/videos/{asset_id}/stream", dependencies=[Depends(private_link_only)])
    def stream(asset_id: str, request: Request, audience: str = "family"):
        one(asset_id, audience)
        headers = {"x-api-key": tv.kv("key") or ""}
        rng: Optional[str] = request.headers.get("range")
        if rng:
            headers["Range"] = rng
        try:
            upstream = tv.http.send(tv.http.build_request("GET", tv.cfg.immich_url + f"/api/assets/{asset_id}/video/playback",
                                                          headers=headers), stream=True)
        except Exception:
            raise HTTPException(502, "video unavailable")
        if upstream.status_code not in (200, 206):
            upstream.close()
            raise HTTPException(502, "video unavailable")
        passthrough = {k: v for k, v in upstream.headers.items()
                       if k.lower() in ("content-type", "content-length", "content-range", "accept-ranges")}

        def body():
            try:
                yield from upstream.iter_bytes(64 * 1024)
            finally:
                upstream.close()

        return StreamingResponse(body(), status_code=upstream.status_code, headers=passthrough)

    return r
