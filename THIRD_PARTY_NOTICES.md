# Third-party notices

BipPic is licensed under the **GNU AGPL-3.0-or-later** (see [LICENSE](LICENSE)). It includes or
uses the following parts, each under its own license. Versions are the ones pinned in
`gradle/libs.versions.toml`, `app/build.gradle.kts`, `tv/build.gradle.kts` and
`server/requirements*.txt`; the libraries also bring their own dependencies, which carry their
own notices inside the built apps.

## Bundled in the Android apps (`app`, `tv`)

| Part | Used by | License |
|---|---|---|
| Kotlin standard library, kotlinx.coroutines | app, tv | Apache-2.0 |
| AndroidX Core, Activity Compose, Lifecycle | app, tv | Apache-2.0 |
| Jetpack Compose (UI, Material 3, Material Icons Extended) | app, tv | Apache-2.0 |
| AndroidX Media3 (ExoPlayer, UI, DataSource, OkHttp DataSource) | app, tv | Apache-2.0 |
| AndroidX WorkManager, ExifInterface, Browser (Custom Tabs) | app | Apache-2.0 |
| [OkHttp](https://square.github.io/okhttp/) | app, tv | Apache-2.0 |
| [Coil](https://coil-kt.github.io/coil/) | app, tv | Apache-2.0 |
| [ZXing core](https://github.com/zxing/zxing) | app, tv | Apache-2.0 |
| [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) | app | Apache-2.0 |
| [MapLibre Native for Android](https://github.com/maplibre/maplibre-native) | app | BSD-2-Clause |
| [lazysodium-android](https://github.com/terl/lazysodium-android) | app | MPL-2.0 |
| [libsodium](https://libsodium.org) (native library inside lazysodium-android) | app | ISC |
| [JNA](https://github.com/java-native-access/jna) | app | Apache-2.0 or LGPL-2.1-or-later (used under Apache-2.0) |

### Fonts

| Font | Files | License |
|---|---|---|
| [Inter](https://github.com/rsms/inter) | `app/src/main/res/font/inter.ttf`, `tv/src/main/res/font/inter.ttf` | SIL Open Font License 1.1 |
| [Manrope](https://github.com/googlefonts/manrope) | `app/src/main/res/font/manrope.ttf`, `tv/src/main/res/font/manrope.ttf` | SIL Open Font License 1.1 |

The full font licenses are in `app/src/main/assets/licenses/`.

### Bip the robot

Bip's model, images and animations (`tv/src/main/assets/bip/*.webp`) and his lines
(`tv/src/main/assets/bip/lines.json`) were made by the BipPic author and are licensed under
[Creative Commons Attribution 4.0 International (CC BY 4.0)](https://creativecommons.org/licenses/by/4.0/).
Credit: "Bip by the BipPic project".

### Bip's voice

The voice clips in `tv/src/main/assets/bip/voice/` are listed with their source voices and licenses in
`tv/src/main/assets/bip/voice/VOICE_CREDITS.md`.

## Maps

- **Phone app (Places map):** map style and vector tiles from [OpenFreeMap](https://openfreemap.org),
  based on [OpenMapTiles](https://openmaptiles.org). Map data
  © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under the
  Open Database License (ODbL). The attribution is shown by the map's (i) button (MapLibre default).
- **TV maps (drawn by the server):** raster tiles from OpenStreetMap's tile server by default.
  "© OpenStreetMap contributors" is drawn on every map image; map data under the ODbL.
  OpenStreetMap's tiles are a donated service with a
  [tile usage policy](https://operations.osmfoundation.org/policies/tiles/): light use only, a valid
  User-Agent, and caching. The BipPic server downloads each tile once and keeps it on disk, which fits
  one household's use. For heavier use, set `BIPPIC_MAP_TILES` to another raster tile provider
  (respecting its terms), or `BIPPIC_MAP_TILES=off` to turn maps off.

## Server (`server/`)

| Package | Used for | License |
|---|---|---|
| [FastAPI](https://fastapi.tiangolo.com) (with Starlette and Pydantic) | web API | MIT (Starlette: BSD-3-Clause, Pydantic: MIT) |
| [Uvicorn](https://www.uvicorn.org) | web server | BSD-3-Clause |
| [HTTPX](https://www.python-httpx.org) | talking to Immich, Pocket ID, tile service | BSD-3-Clause |
| [NumPy](https://numpy.org) | TV image processing | BSD-3-Clause (bundled parts: 0BSD, MIT, Zlib, CC0-1.0) |
| [Pillow](https://python-pillow.org) | images and map drawing | MIT-CMU (HPND) |
| [PyNaCl](https://github.com/pyca/pynacl) (tests only) | libsodium for the tests | Apache-2.0 |
| [pytest](https://pytest.org) (tests only) | tests | MIT |

The Docker image is based on the official `python:3.13-slim` image (Debian packages under their own
licenses).

## Used alongside (separate programs, not included or distributed)

| Program | Role | License |
|---|---|---|
| [Immich](https://immich.app) | photo library, AI, search | AGPL-3.0 |
| [Pocket ID](https://pocket-id.org) | passkey sign-in (OIDC) | BSD-2-Clause |

BipPic talks to them over their network APIs; you install them yourself (see `server/SETUP.md`).

## Trademarks

Immich, Pocket ID, Android, Google, Fire TV, Amazon, Tailscale, Cloudflare, OpenStreetMap and other
names are trademarks of their respective owners. BipPic is not affiliated with, endorsed by or
sponsored by any of them; the names are used only to describe what BipPic works with. See
[LEGAL.md](LEGAL.md).
