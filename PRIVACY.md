# Privacy

BipPic is made to keep your family's photos at home. In short: **no tracking, no analytics, no
ads, no crash reporters, no Google services, no account with us.** The people who make BipPic
never receive anything from your apps or your server.

## What the phone app connects to

- **Your own server**, at the address(es) you type on first launch or that come in your invite
  link or QR code (the app asks before connecting to a new one): the BipPic server, and Immich behind the same address. This is where your photos, videos,
  albums, family list, notifications and app updates come from. HTTPS only; only the system's
  certificate authorities are trusted.
- **Pocket ID on your server**, when you sign in: the passkey page opens in your browser.
- **OpenFreeMap** (`tiles.openfreemap.org`), only when you open the **Places map**: the map
  background is loaded from there. OpenFreeMap sees your phone's IP address and which map area is
  shown, never your photos or where they were taken (the photo markers are drawn on the phone).

Nothing else. The phone reads your photos to back them up and keeps its keys in Android's
Keystore. The **private vault** is encrypted on the phone before upload; your server can't read it.
Android's cloud backup of the app is turned off.

## What the TV app connects to

- **Your own server** only (the address you type once). Maps on the TV are drawn by your server.
  Bip's words (and voice clips, when the build has them) are inside the app.

## What the BipPic server connects to

- **Immich** and **Pocket ID**, on your own computer (inside Docker).
- **A BipPlay server on the same computer**, only if you link them for "Photos and videos"
  invites: over a private Docker network, with its own separate token, to make and check the video
  half of an invite. Nothing goes outside your computer for this.
- **A map tile service**, only to draw the TV's maps: by default OpenStreetMap's tile server
  (`tile.openstreetmap.org`). It only sees which map squares are asked for, never who asks, which
  photo or which TV. Tiles are downloaded once and kept on disk. You can choose another provider
  with `BIPPIC_MAP_TILES`, or turn maps off with `BIPPIC_MAP_TILES=off`.

The server listens only on `127.0.0.1`. How the internet reaches it (for example a Cloudflare
Tunnel) is your choice; see [server/SETUP.md](server/SETUP.md). Your tunnel or proxy provider carries
the encrypted connection.

## Pages anyone with the link can open

If the internet reaches your server (a tunnel or your own domain), a few pages answer without an
account: **invite pages** (`/join/<code>`, showing the invited person's first name and the inviter's name,
until the invite is used or expires), and the optional **"for friends" download page** (the public apps, no link to your
photos). Invite and kid sign-in codes work once and expire; only a hash of them is kept. Share an
invite only with the person it is for.

## Your data

Everything lives on your server: in Immich's library, in the BipPic server's `data/` folder and in
Pocket ID's `data/` folder. You decide who joins (invites approved by the admin), and you can remove
people and devices at any time. Back these folders up; nobody else has a copy.

## Changes

Features in preview may add data flows; they are described in their release notes and added here
when they are released. Questions: [GitHub Issues](https://github.com/bip-apps/BipPic/issues).
The legal side (no warranty, backups, your responsibility): [LEGAL.md](LEGAL.md).
