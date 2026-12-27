# BipPic

A private photo app for your family, on **your own home server**. BipPic is an Android phone app
and a Fire TV / Android TV app built on top of [Immich](https://immich.app), plus a small server
that adds what a family needs: passkey sign-in, invites, roles for adults and kids, a family TV
and an end-to-end encrypted private vault.

No cloud account, no ads, no tracking. Your photos stay on your server.

> BipPic is an independent project. It works with Immich and Pocket ID but is not made by or
> affiliated with their teams.

> **Free, open source, no warranty.** BipPic is free forever: no ads, no tracking, no payments, no
> account with us. It is provided "as is", without warranty; you run it, and your own server, at your
> own risk, and you keep your own backups.
> [Legal notice](LEGAL.md) · [Privacy](PRIVACY.md) · [Security](SECURITY.md) · [License (AGPL-3.0-or-later)](LICENSE)

## Download the apps

| Distribution | Phone and TV |
|---|---|
| New public preview (fresh install only) | [BipPic 0.11.0](https://github.com/bip-apps/BipPic/releases/tag/v0.11.0-migration.1) |
| Previous stable | [BipPic 0.10.0](https://github.com/bip-apps/BipPic/releases/tag/v0.10.0) |

Both phone and TV APKs and SHA-256 checksums are available from the preview release page.
**Already have BipPic? Keep your current installation.** The preview was signed with a new public-release key and cannot update older installations in place. Uninstalling can erase local-only data. Do not uninstall just to try the preview. Physical phone/TV acceptance remains pending. The default branch continues to describe the stable source; the preview source is [here](https://github.com/bip-apps/BipPic/tree/release/public-0.11.0).

Official installation guide: [Bip apps](https://bip-apps.github.io/) · [TV installation](https://bip-apps.github.io/tv/).

## Features

**Phone app** (Android 10+)
- One timeline: this phone's photos and your server's, grouped by day and place.
- Automatic backup of new photos and videos, in original quality.
- Free up space: removes old photos from the phone once they are safely on the server
  (always through Android's own confirmation).
- Search, People, Places on a map, Memories, slideshows.
- Shared albums, "Send to family", "Show on TV".
- **Private vault**: encrypted on the phone with libsodium; the server only stores data it can't read.
- Notifications and app updates from your own server (no Google services).

**Family**
- Sign in with a **passkey** through [Pocket ID](https://pocket-id.org).
- **Invites**: the admin sends a link, the new person installs the app and creates a passkey,
  the admin approves. Roles: admin, adult, kid.

**TV app** (Fire TV / Android TV, Android 9+)
- The family's photos and videos, memories, places and a screensaver, made for the remote.
- Linked once from a phone by scanning a code on the TV.
- Bip, a small robot who comments on new photos and memories.

## How it fits together

```
 Phones (BipPic)  ──┐
                    ├──►  your HTTPS address (e.g. a Cloudflare Tunnel)  ──►  Immich         (photos, AI, search)
 TVs (BipPic TV)  ──┘                                                  ├─►  BipPic server  (family, invites, TV, vault)
                                                                       └─►  Pocket ID      (passkeys)
```

Everything runs in Docker on one home computer next to Immich. The BipPic server only listens on
`127.0.0.1`; the internet reaches it through your tunnel or reverse proxy.

## Server setup

Follow **[server/SETUP.md](server/SETUP.md)** step by step (Docker, Immich, a secure address,
Pocket ID, the BipPic server, the apps). The `server/` folder of this repository is the server kit
that the guide talks about.

## Build the apps

Requirements: JDK 17+ and the Android SDK (set `ANDROID_HOME` or a `local.properties` with `sdk.dir`).

```bash
./gradlew :app:assembleDebug :tv:assembleDebug      # app.bippic and app.bippic.tv
./gradlew :app:assembleRelease :tv:assembleRelease
```

On first launch the phone app and the TV app ask for your server's address. Family members who
join with an invite link don't type anything.

**Signing:** without a key, builds use Android's debug key, which is fine for trying it out. For
your family, make your own key and set `BIPPIC_KEYSTORE`, `BIPPIC_KEYSTORE_PASSWORD`,
`BIPPIC_KEY_ALIAS` and `BIPPIC_KEY_PASSWORD` (environment variables or a `keystore.properties`
file, never committed). Updates only install over an app signed with the same key.

## Server tests

```bash
cd server
python -m venv .venv && .venv/bin/pip install -r requirements-dev.txt
.venv/bin/python -m pytest -q
```

## Layout

| Folder | What |
|---|---|
| `app/` | Android phone app (Kotlin, Jetpack Compose) |
| `tv/` | Fire TV / Android TV app |
| `server/` | BipPic server (Python, FastAPI, SQLite), Docker Compose files for it and Pocket ID, `SETUP.md` |
| `branding/` | Icons and the script that draws them |

## Privacy

What the apps and the server connect to, in plain words: [PRIVACY.md](PRIVACY.md).

## Contributing

Issues and pull requests are welcome ([GitHub Issues](https://github.com/bip-apps/BipPic/issues)).
Security problems: please report them privately, see [SECURITY.md](SECURITY.md). The apps and the server share one version, in `VERSION`.
Describe every user-visible change under `## [Unreleased]` in `CHANGELOG.md`.

## License

BipPic is free software under the **GNU Affero General Public License v3.0 or later**
([LICENSE](LICENSE)). You may use, study, change and share it. If you run a changed version for
other people (for example as a server they use over a network), you must offer them your changed
source code under the same license.

Bip the robot (model and animations) is licensed under CC BY 4.0. Third-party libraries, fonts,
map data and the services BipPic works with are listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). What the project promises and doesn't (no warranty,
trademarks, your responsibility, kids features, copyright concerns): [LEGAL.md](LEGAL.md).
