"""The "for friends" download page: /family/get (owner, 2026-11-30).

Two ways to share the family apps:
- **Household**: an invite (BipPic /join/<code>): the person joins this
  home server.
- **Others** (this page): the apps with no link to this home: BipPlay works on its own; BipPic and
  BipPlay's extras need the friend's own server. Nothing here reaches the family's photos, videos or
  servers: the page only hands out the app files kept in <data>/app/public (the clean "open" builds,
  copied there at release time). A file that isn't there simply isn't offered.
"""
from __future__ import annotations

import html
from pathlib import Path

from fastapi import APIRouter, HTTPException
from fastapi.responses import FileResponse, HTMLResponse

# File name -> (title, what it is, who it's for).
FILES = {
    "BipPlay.apk": ("BipPlay for phones", "Videos with no ads, kids mode, offline copies. Works on its own, no server needed.", "phone"),
    "BipPlay-TV.apk": ("BipPlay for Fire TV", "The same on the TV. Install with the Downloader app (type this page's address).", "tv"),
    "BipPic.apk": ("BipPic for phones", "Private family photos and backup. Needs your own photo server (see below).", "phone"),
    "BipPic-TV.apk": ("BipPic for Fire TV", "Your family photos on the TV: slideshows, memories, maps. Needs your own server.", "tv"),
}
# Your own server (owner, 2026-11-30): the server part, with nothing about this home, and the step-by-step guide.
KITS = {
    "BipPlay-server-kit.zip": ("BipPlay home server", "BipPlay-server-guide.html",
                               "Sync, family profiles, safer kids mode, phone-to-TV and instant play. About 45 minutes."),
    "BipPic-server-kit.zip": ("BipPic photo server", "BipPic-server-guide.html",
                              "Your own private photo library (Immich) with BipPic's family features. About 1–2 hours."),
}
TYPES = {".apk": "application/vnd.android.package-archive", ".zip": "application/zip", ".html": "text/html; charset=utf-8"}


def pathlib_suffix(name: str) -> str:
    return "." + name.rsplit(".", 1)[-1].lower()


def public_get_router(public_dir: Path) -> APIRouter:
    r = APIRouter()

    def available() -> list[str]:
        return [n for n in FILES if (public_dir / n).is_file()]

    def allowed(name: str) -> bool:
        return name in FILES or name in KITS or name in {g for _, g, _ in KITS.values()}

    @r.get("/family/get", response_class=HTMLResponse)
    def page():
        cards = "".join(
            f'<a class="c" href="/family/get/{html.escape(n)}"><b>{html.escape(FILES[n][0])}</b>'
            f'<span>{html.escape(FILES[n][1])}</span><i>Download</i></a>' for n in available())
        kit_cards = "".join(
            f'<div class="c"><b>{html.escape(t)}</b><span>{html.escape(d)}</span>'
            f'<a class="g" href="/family/get/{html.escape(g)}">Read the step-by-step guide</a> '
            f'<a class="g" href="/family/get/{html.escape(n)}">Download the server kit</a></div>'
            for n, (t, g, d) in KITS.items() if (public_dir / n).is_file() and (public_dir / g).is_file())
        kits = ("<h2>Your own server</h2><p>For the extras, the server part runs on a computer at your home. "
                "Nothing in it is linked to anyone else's home.</p>" + kit_cards) if kit_cards else ""
        return HTMLResponse(f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Get BipPlay and BipPic</title>
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex">
<style>body{{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}}
main{{max-width:560px;margin:0 auto;padding:40px 22px}}h1{{font-size:30px;margin:0 0 8px}}h2{{font-size:20px;margin:34px 0 6px}}
p,li{{color:#9AA7B5}}b{{color:#E8EDF3}}a.c{{display:block;text-decoration:none;background:#151C26;border-radius:18px;
padding:18px 20px;margin:14px 0;color:#E8EDF3}}a.c span{{display:block;color:#9AA7B5;margin:4px 0 10px}}
a.c i{{font-style:normal;font-weight:600;color:#0B0F14;background:#FFD54F;border-radius:999px;padding:6px 16px}}
div.c{{background:#151C26;border-radius:18px;padding:18px 20px;margin:14px 0}}div.c span{{display:block;color:#9AA7B5;margin:4px 0 12px}}
a.g{{display:inline-block;color:#0B0F14;background:#FFD54F;border-radius:999px;padding:6px 16px;margin:4px 6px 0 0;font-weight:600;text-decoration:none}}
ol{{padding-left:20px}}li{{margin:8px 0}}</style></head>
<body><main><h1>BipPlay &amp; BipPic</h1>
<p>Free family apps for Android phones and Fire TV, with no ads and no tracking. These are the versions to share with
friends: they don't connect to anyone else's home.</p>
{cards or "<p>No apps to download right now. Come back later.</p>"}
{kits}
<h2>Installing</h2>
<ol><li>Download the file and open it. Android asks once to allow installing apps from your browser.</li>
<li>On a Fire TV: install the free <b>Downloader</b> app, type this page's address, and pick the TV version.</li></ol>
<h2>Want the extras?</h2>
<p><b>BipPlay</b> works fully on its own. With your own small home server it also syncs your devices, lets the
phone send videos to the TV, checks kids' videos more carefully and keeps copies at home.</p>
<p><b>BipPic</b> keeps your photos on your own server (Immich + the BipPic server, on any home computer that runs
Docker){" — see “Your own server” above" if kit_cards else "; ask the person who shared this page for the setup guide"}.
Once it runs, the app asks for your server's address the first time it opens.</p>
<p>Joining someone's household instead? Ask them for an <b>invite</b>: that link adds you to their family.</p>
</main></body></html>""", headers={"Cache-Control": "no-cache"})

    @r.get("/family/get/{name}")
    def app_file(name: str):
        if not allowed(name) or not (public_dir / name).is_file():
            raise HTTPException(404, "Not available")
        kind = TYPES[pathlib_suffix(name)]
        if name.endswith(".html"):           # the guides open in the browser
            return FileResponse(public_dir / name, media_type=kind, headers={"Cache-Control": "no-cache"})
        return FileResponse(public_dir / name, media_type=kind, filename=name, headers={"Cache-Control": "no-cache"})

    return r
