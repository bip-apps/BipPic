"""The "for friends" download page: /family/get (owner, 2026-11-30).

Two ways to share the family apps:
- **Household**: an invite (BipPic /join/<code>, BipPlay /join/bipplay/<code>): the person joins this
  home server.
- **Others** (this page): the public open-source apps, BipPlay and BipPic (github.com/bip-apps), with no
  link to this home, and bip-home, the one-command installer for their own server. Nothing here reaches the
  family's photos, videos or servers: the page only hands out the app files kept in <data>/app/public (the
  public releases, signed with the bip-apps key, so they update from GitHub too). A file that isn't there
  simply isn't offered.
"""
from __future__ import annotations

import html
from pathlib import Path

from fastapi import APIRouter, HTTPException
from fastapi.responses import FileResponse, HTMLResponse

GITHUB = "https://github.com/bip-apps"
INSTALL = "curl -fsSL https://raw.githubusercontent.com/bip-apps/bip-home/main/install.sh | bash"

# File name -> (title, what it is).
FILES = {
    "BipPlay.apk": ("BipPlay for phones", "Videos with no ads, kids mode, offline copies. Works on its own, no server needed."),
    "BipPlay-TV.apk": ("BipPlay for Fire TV", "The same on the TV. Install with the Downloader app (type this page's address)."),
    "BipPic.apk": ("BipPic for phones", "Private family photos and backup, on your own server (see below)."),
    "BipPic-TV.apk": ("BipPic for Fire TV", "Your family photos on the TV: slideshows, memories, maps. Needs your own server."),
}
TYPE = "application/vnd.android.package-archive"


def public_get_router(public_dir: Path) -> APIRouter:
    r = APIRouter()

    def available() -> list[str]:
        return [n for n in FILES if (public_dir / n).is_file()]

    @r.get("/family/get", response_class=HTMLResponse)
    def page():
        cards = "".join(
            f'<a class="c" href="/family/get/{html.escape(n)}"><b>{html.escape(FILES[n][0])}</b>'
            f'<span>{html.escape(FILES[n][1])}</span><i>Download</i></a>' for n in available())
        return HTMLResponse(f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Get BipPlay and BipPic</title>
<meta name="referrer" content="no-referrer"><meta name="robots" content="noindex">
<style>body{{margin:0;background:#0B0F14;color:#E8EDF3;font:16px/1.5 system-ui,sans-serif}}
main{{max-width:560px;margin:0 auto;padding:40px 22px}}h1{{font-size:30px;margin:0 0 8px}}h2{{font-size:20px;margin:34px 0 6px}}
p,li{{color:#9AA7B5}}b{{color:#E8EDF3}}a{{color:#FFD54F}}a.c{{display:block;text-decoration:none;background:#151C26;border-radius:18px;
padding:18px 20px;margin:14px 0;color:#E8EDF3}}a.c span{{display:block;color:#9AA7B5;margin:4px 0 10px}}
a.c i{{font-style:normal;font-weight:600;color:#0B0F14;background:#FFD54F;border-radius:999px;padding:6px 16px}}
pre{{background:#151C26;border-radius:12px;padding:14px 16px;overflow-x:auto;color:#E8EDF3;white-space:pre-wrap;word-break:break-all}}
ol{{padding-left:20px}}li{{margin:8px 0}}</style></head>
<body><main><h1>BipPlay &amp; BipPic</h1>
<p>Free, open-source apps for Android phones and Fire TV, with no ads and no tracking. They don't connect to anyone
else's home. Source code, releases and help: <a href="{GITHUB}">github.com/bip-apps</a>.</p>
{cards or "<p>No apps to download right now. Come back later, or get them from GitHub.</p>"}
<h2>Installing</h2>
<ol><li>Download the file and open it. Android asks once to allow installing apps from your browser.</li>
<li>On a Fire TV: install the free <b>Downloader</b> app, type this page's address, and pick the TV version.</li>
<li>Updates: from the same place, or from the releases on <a href="{GITHUB}">GitHub</a> (same signature).</li></ol>
<h2>Your own server</h2>
<p><b>BipPlay</b> works fully on its own. With your own small home server it also syncs your devices, lets the phone
send videos to the TV, checks kids' videos more carefully and keeps copies at home. <b>BipPic</b> keeps your photos
on your own server.</p>
<p>On a Linux computer that stays on at home, one command sets everything up (it asks 4 simple questions: your email,
time zone, which apps, and how your phones reach it: home Wi-Fi only, Tailscale, or your own domain):</p>
<pre>{html.escape(INSTALL)}</pre>
<p>Read first, requirements and help: <a href="{GITHUB}/bip-home">github.com/bip-apps/bip-home</a>.</p>
<p>Joining someone's household instead? Ask them for an <b>invite</b>: that link adds you to their family.</p>
</main></body></html>""", headers={"Cache-Control": "no-cache"})

    @r.get("/family/get/{name}")
    def app_file(name: str):
        if name not in FILES or not (public_dir / name).is_file():
            raise HTTPException(404, "Not available")
        return FileResponse(public_dir / name, media_type=TYPE, filename=name, headers={"Cache-Control": "no-cache"})

    return r
