"""Maps for the TV: where a photo was taken, and a place with all its photos.

The family server draws the map images itself (Pillow) from street-map tiles it downloads once and
keeps (owner decision 2026-11-25: a real street map, the TV never contacts an outside service). The
tile service only sees which map squares are asked for, never who, which photo or which TV.

Tiles: OpenStreetMap's own (free for light use with caching, which this is: one family, every
tile kept on disk), turned into a dark "night" map that suits the TV; credits drawn on every image.
Another raster tile service can be set with BIPPIC_MAP_TILES ("off" turns maps off). CARTO's dark
tiles were tried first (2026-11-25): they now need an API key.
"""
from __future__ import annotations

import io
import logging
import math
import os
import random
import threading
from collections import OrderedDict
from pathlib import Path
from typing import Optional

import httpx

log = logging.getLogger("bippic.maps")

DEFAULT_TILES = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
CREDIT = "© OpenStreetMap contributors"
TILE = 256
MAX_W, MAX_H = 1280, 720


def _xy(lat: float, lon: float, z: int) -> tuple[float, float]:
    """World pixel position (Web Mercator) at zoom z, TILE pixels per tile."""
    lat = max(min(lat, 85.05), -85.05)
    n = TILE * (2 ** z)
    x = (lon + 180.0) / 360.0 * n
    y = (1 - math.log(math.tan(math.radians(lat)) + 1 / math.cos(math.radians(lat))) / math.pi) / 2 * n
    return x, y


class MapMaker:
    def __init__(self, cache_dir: Path, tiles: Optional[str] = None, client: Optional[httpx.Client] = None):
        self.url = (tiles if tiles is not None else os.environ.get("BIPPIC_MAP_TILES", DEFAULT_TILES)).strip()
        self.enabled = self.url.lower() not in ("", "off", "none")
        self.dir = cache_dir
        self.http = client or httpx.Client(timeout=12, headers={"User-Agent": "BipPic family server (personal use)"})
        self.lock = threading.Lock()
        self.images: OrderedDict[str, bytes] = OrderedDict()

    # ---------------- tiles (downloaded once, kept on disk) ----------------

    def tile(self, z: int, x: int, y: int):
        from PIL import Image
        n = 2 ** z
        x %= n
        if not 0 <= y < n:
            return Image.new("RGB", (TILE, TILE), (14, 17, 22))
        path = self.dir / str(z) / str(x) / f"{y}.png"
        if not path.exists():
            url = self.url.format(s=random.choice("abc"), z=z, x=x, y=y)
            try:
                r = self.http.get(url)
                r.raise_for_status()
                path.parent.mkdir(parents=True, exist_ok=True)
                tmp = path.with_suffix(".part")
                tmp.write_bytes(r.content)
                tmp.replace(path)
            except Exception as e:
                log.warning("map tile %s/%s/%s unavailable: %s", z, x, y, e)
                return Image.new("RGB", (TILE, TILE), (14, 17, 22))
        try:
            return self._night(Image.open(path).convert("RGB").resize((TILE, TILE)))
        except Exception:
            path.unlink(missing_ok=True)
            return Image.new("RGB", (TILE, TILE), (14, 17, 22))

    @staticmethod
    def _night(img):
        """OpenStreetMap's bright map as a calm dark map (water, parks and roads stay distinct)."""
        from PIL import ImageOps
        g = ImageOps.invert(ImageOps.grayscale(img))
        return ImageOps.colorize(g, black="#0b1220", mid="#2a3a52", white="#c9d6e6")   # same mapping for every tile: no seams

    # ---------------- images ----------------

    def render(self, points: list[tuple[float, float]], w: int, h: int, focus: Optional[tuple[float, float]] = None,
               zoom: Optional[int] = None) -> bytes:
        """A PNG map, w x h, showing every point (dots) and [focus] (a pin), framed to fit them."""
        from PIL import Image, ImageDraw, ImageFont
        w, h = max(160, min(int(w), MAX_W)), max(90, min(int(h), MAX_H))
        pts = [p for p in points if p and abs(p[0]) <= 90 and abs(p[1]) <= 180] or ([focus] if focus else [])
        if not pts:
            raise ValueError("nothing to show")
        key = f"{w}x{h}:{zoom}:{focus}:{hash(tuple(sorted(pts)))}"
        with self.lock:
            if key in self.images:
                self.images.move_to_end(key)
                return self.images[key]
        if zoom is None:   # the closest zoom where everything fits, with a margin; streets for one place
            zoom = 15
            while zoom > 2:
                xs, ys = zip(*(_xy(a, b, zoom) for a, b in pts))
                if max(xs) - min(xs) <= w * 0.7 and max(ys) - min(ys) <= h * 0.7:
                    break
                zoom -= 1
            zoom = min(zoom, 13 if len(pts) > 1 else 12)
        cx, cy = _xy(*focus, zoom) if focus else (
            (lambda xs, ys: ((min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2))(*zip(*(_xy(a, b, zoom) for a, b in pts))))
        left, top = cx - w / 2, cy - h / 2
        img = Image.new("RGB", (w, h))
        for tx in range(int(left // TILE), int((left + w) // TILE) + 1):
            for ty in range(int(top // TILE), int((top + h) // TILE) + 1):
                img.paste(self.tile(zoom, tx, ty), (int(tx * TILE - left), int(ty * TILE - top)))
        d = ImageDraw.Draw(img, "RGBA")
        s = max(1.0, w / 640)
        for a, b in pts:                                   # every photo: a small teal dot
            px, py = _xy(a, b, zoom)
            px, py = px - left, py - top
            r = 5 * s
            d.ellipse([px - r, py - r, px + r, py + r], fill=(61, 255, 213, 210), outline=(5, 10, 28, 255), width=max(1, int(s)))
        if focus:                                          # this photo: a pin
            px, py = _xy(*focus, zoom)
            px, py = px - left, py - top
            r = 13 * s
            d.ellipse([px - r * 2.2, py - r * 2.2, px + r * 2.2, py + r * 2.2], fill=(255, 179, 71, 60))
            d.ellipse([px - r, py - r, px + r, py + r], fill=(255, 179, 71, 255), outline=(255, 255, 255, 255), width=int(3 * s))
        try:
            font = ImageFont.load_default(size=int(11 * s))
        except TypeError:
            font = ImageFont.load_default()
        tw = d.textlength(CREDIT, font=font)
        d.rectangle([w - tw - 10 * s, h - 17 * s, w, h], fill=(0, 0, 0, 140))
        d.text((w - tw - 5 * s, h - 15 * s), CREDIT, font=font, fill=(210, 220, 230, 255))
        out = io.BytesIO()
        img.save(out, "PNG", optimize=True)
        data = out.getvalue()
        with self.lock:
            self.images[key] = data
            while len(self.images) > 200:
                self.images.popitem(last=False)
        return data
