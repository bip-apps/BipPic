"""BipPic icons, in the Bip universe style (same family as BipPlay's "Pure Orbit").

Midnight navy, the glowing teal orbit with its purple sphere, and in the middle a glossy, beveled
stack of two photo cards: a teal one behind, a warm sunset one in front with an embossed
mountain and sun. The back of the orbit passes behind the cards, the front swoosh in front.

Run:  python branding/make_icons.py      (needs numpy + Pillow)
Writes: app/src/main/res (adaptive icon layers + in-app logo) and branding/preview.png
"""

from __future__ import annotations

import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SS = 2048  # working resolution for one 108dp square
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def lerp(a, b, t):
    return tuple(int(round(a[i] + (b[i] - a[i]) * t)) for i in range(len(a)))


def hex_rgb(h):
    h = h.lstrip("#")
    return tuple(int(h[i:i + 2], 16) for i in (0, 2, 4))


def gradient(size, c0, c1, angle_deg=90, alpha=255):
    w, h = size
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    a = math.radians(angle_deg)
    dx, dy = math.cos(a), math.sin(a)
    proj = (x - w / 2) * dx + (y - h / 2) * dy
    span = abs(w / 2 * dx) + abs(h / 2 * dy)
    t = np.clip((proj + span) / (2 * span), 0, 1)[..., None]
    c0, c1 = np.array(hex_rgb(c0), np.float32), np.array(hex_rgb(c1), np.float32)
    rgb = c0 + (c1 - c0) * t
    out = np.dstack([rgb, np.full((h, w, 1), alpha, np.float32)])
    return Image.fromarray(out.astype(np.uint8), "RGBA")


def radial(size, center, radius, color, alpha_max=255, power=1.6):
    w, h = size
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    d = np.sqrt((x - center[0]) ** 2 + (y - center[1]) ** 2) / radius
    a = np.clip(1 - d, 0, 1) ** power * alpha_max
    rgb = np.broadcast_to(np.array(hex_rgb(color), np.float32), (h, w, 3))
    return Image.fromarray(np.dstack([rgb, a[..., None]]).astype(np.uint8), "RGBA")


def with_mask(img, mask):
    r, g, b, a = img.split()
    a = Image.fromarray((np.asarray(a, np.float32) * np.asarray(mask, np.float32) / 255).astype(np.uint8))
    return Image.merge("RGBA", (r, g, b, a))


def tint(mask, color, alpha=1.0):
    rgb = Image.new("RGB", mask.size, hex_rgb(color))
    a = mask.point(lambda v: int(v * alpha))
    return Image.merge("RGBA", (*rgb.split(), a))


def card_mask(size, cx, cy, w, h, radius, angle_deg):
    """A rounded rectangle centred at (cx, cy), rotated by angle_deg."""
    m = Image.new("L", size, 0)
    ImageDraw.Draw(m).rounded_rectangle([cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2], radius=radius, fill=255)
    return m.rotate(angle_deg, resample=Image.BICUBIC, center=(cx, cy))


def bevel(mask, u, light_color="#ffffff", shade_color="#03304a", strength=1.6):
    """Light on the top-left edges, shade on the bottom-right: the 3D look shared with BipPlay."""
    blur = mask.filter(ImageFilter.GaussianBlur(3.0 * u))
    a = np.asarray(blur, np.float32)
    shift = int(2.0 * u)
    light = np.clip(a - np.roll(np.roll(a, shift, 0), shift, 1), 0, 255)
    shade = np.clip(a - np.roll(np.roll(a, -shift, 0), -shift, 1), 0, 255)
    m = np.asarray(mask, np.float32) / 255
    li = tint(Image.fromarray((light * m * strength).clip(0, 255).astype(np.uint8)), light_color, 0.75)
    sh = tint(Image.fromarray((shade * m * strength).clip(0, 255).astype(np.uint8)), shade_color, 0.8)
    return li, sh


def drop_shadow(size, mask, u, dx=1.5, dy=4.0, blur=4.5, alpha=0.7):
    out = Image.new("RGBA", size, (0, 0, 0, 0))
    sh = tint(mask, "#00040e", alpha).filter(ImageFilter.GaussianBlur(blur * u))
    out.paste(sh, (int(dx * u), int(dy * u)), sh)
    return out


def render_mark(px, scale=1.0, center=(0.5, 0.5)):
    S = SS
    u = S / 108.0 * scale
    cx, cy = S * center[0], S * center[1]
    size = (S, S)

    # --- orbit (same geometry and colours as BipPlay) ---
    rot = math.radians(-22)
    rx, ry = 40 * u, 15.5 * u

    def orbit_pt(theta):
        x, y = rx * math.cos(theta), ry * math.sin(theta)
        return (cx + x * math.cos(rot) - y * math.sin(rot), cy + x * math.sin(rot) + y * math.cos(rot))

    def stroke(theta0, theta1, width_fn, color_fn, steps=2400):
        layer = Image.new("RGBA", size, (0, 0, 0, 0))
        d = ImageDraw.Draw(layer)
        for i in range(steps + 1):
            t = i / steps
            th = theta0 + (theta1 - theta0) * t
            x, y = orbit_pt(th)
            r = width_fn(t) * u / 2
            if r <= 0.2:
                continue
            d.ellipse([x - r, y - r, x + r, y + r], fill=color_fn(t))
        return layer

    back = stroke(math.radians(-25), math.radians(-200),
                  lambda t: 1.6 + 0.6 * math.sin(t * math.pi),
                  lambda t: (*lerp(hex_rgb("#2fd2ff"), hex_rgb("#2a62ff"), t), int(200 - 90 * t)))
    front = stroke(math.radians(160), math.radians(-25),
                   lambda t: 0.4 + 7.6 * math.sin(min(1, t * 1.25) * math.pi * 0.92) ** 1.3 if t < 0.8 else
                   max(1.6, 7.6 * math.sin(0.8 * 1.25 * math.pi * 0.92) ** 1.3 * (1 - (t - 0.8) * 3.2)),
                   lambda t: (*lerp(hex_rgb("#2a7dff"), hex_rgb("#3dffd5"), min(1, t * 1.5)), 255))

    # --- the photo cards (golden proportions: 34 x 34/φ ≈ 34 x 26.6, a landscape photo) ---
    cw, ch = 46 * u, 35.5 * u
    r = 6.5 * u
    bx, by, fx, fy = cx + 6 * u, cy - 5 * u, cx - 3 * u, cy + 2 * u
    back_mask = card_mask(size, bx, by, cw, ch, r, angle_deg=-14)     # teal, behind
    front_mask = card_mask(size, fx, fy, cw, ch, r, angle_deg=8)      # sunset, in front

    def thickness(cxx, cyy, angle, color_top, color_bottom, depth=3.2):
        # The card's edge: copies stacked down-right, darker towards the back -> a real 3D slab.
        layer = Image.new("RGBA", size, (0, 0, 0, 0))
        steps = 14
        for i in range(steps, 0, -1):
            t = i / steps
            m = card_mask(size, cxx + depth * u * t * 0.55, cyy + depth * u * t, cw, ch, r, angle)
            layer = Image.alpha_composite(layer, tint(m, "#%02x%02x%02x" % lerp(hex_rgb(color_top), hex_rgb(color_bottom), t)))
        return layer
    back_edge = thickness(bx, by, -14, "#0b7f99", "#03334a")
    front_edge = thickness(fx, fy, 8, "#c8355a", "#5a0d2a")

    back_base = with_mask(gradient(size, "#6bffe4", "#0796c4", angle_deg=65), back_mask)
    back_li, back_sh = bevel(back_mask, u)
    front_base = with_mask(gradient(size, "#ffd36e", "#ff4f7b", angle_deg=60), front_mask)
    front_li, front_sh = bevel(front_mask, u, shade_color="#5a0d2a", strength=2.2)
    back_li, back_sh = bevel(back_mask, u, strength=2.2)

    # Embossed mountain + sun on the front card (drawn upright, then rotated with the card).
    glyph = Image.new("L", size, 0)
    gd = ImageDraw.Draw(glyph)
    gx, gy = fx, fy
    gd.polygon([(gx - 17 * u, gy + 12 * u), (gx - 5 * u, gy - 3.5 * u), (gx + 2 * u, gy + 4.5 * u),
                (gx + 7.5 * u, gy - 1 * u), (gx + 17 * u, gy + 12 * u)], fill=255)
    gd.ellipse([gx + 6 * u, gy - 12.5 * u, gx + 13.5 * u, gy - 5 * u], fill=255)
    glyph = glyph.rotate(8, resample=Image.BICUBIC, center=(gx, gy))
    glyph = Image.fromarray((np.asarray(glyph, np.float32) * np.asarray(front_mask, np.float32) / 255).astype(np.uint8))
    glyph_fill = tint(glyph, "#fff6ea", 0.92)
    glyph_shadow = drop_shadow(size, glyph, u, dx=0.5, dy=1.2, blur=1.2, alpha=0.45)

    # Gloss over the top half of the front card.
    gloss_mask = Image.new("L", size, 0)
    ImageDraw.Draw(gloss_mask).ellipse([gx - 32 * u, gy - 38 * u, gx + 28 * u, gy - 3 * u], fill=255)
    gloss_mask = gloss_mask.filter(ImageFilter.GaussianBlur(2.5 * u))
    gloss = with_mask(Image.new("RGBA", size, (255, 255, 255, 255)), Image.fromarray(
        (np.asarray(gloss_mask, np.float32) * np.asarray(front_mask, np.float32) / 255 * 0.2).astype(np.uint8)))

    # --- the sphere riding the orbit ---
    ox, oy = orbit_pt(math.radians(-25))
    ox, oy = ox + 1.5 * u, oy - 2.5 * u
    orr = 6.2 * u
    sphere_mask = Image.new("L", size, 0)
    ImageDraw.Draw(sphere_mask).ellipse([ox - orr, oy - orr, ox + orr, oy + orr], fill=255)
    sphere = with_mask(radial(size, (ox - orr * 0.35, oy - orr * 0.4), orr * 1.9, "#efe2ff", 255, 0.55), sphere_mask)
    sphere_base = with_mask(Image.new("RGBA", size, (*hex_rgb("#6a3fe0"), 255)), sphere_mask)
    spec = radial(size, (ox - orr * 0.38, oy - orr * 0.45), orr * 0.42, "#ffffff", 235, 1.2)
    rim = with_mask(radial(size, (ox + orr * 0.5, oy + orr * 0.55), orr * 1.0, "#ff9cf2", 120, 1.4), sphere_mask)

    # --- glows ---
    glow_src = Image.alpha_composite(front, tint(front_mask, "#ff8a6b", 0.7))
    glow = glow_src.filter(ImageFilter.GaussianBlur(7 * u))
    bloom = radial(size, (cx, cy), 36 * u, "#ff7a6b", 70, 1.7)
    teal_bloom = radial(size, (cx + 6 * u, cy - 6 * u), 30 * u, "#18c9c0", 70, 1.7)
    sphere_glow = radial(size, (ox, oy), orr * 3.0, "#a77bff", 150, 1.8)

    out = Image.new("RGBA", size, (0, 0, 0, 0))
    for layer in (teal_bloom, bloom, glow, sphere_glow, back,
                  drop_shadow(size, back_mask, u, dy=6), back_edge, back_base, back_sh, back_li,
                  drop_shadow(size, front_mask, u, dy=6), front_edge, front_base, front_sh, front_li,
                  glyph_shadow, glyph_fill, gloss, front,
                  sphere_base, sphere, rim, spec):
        out = Image.alpha_composite(out, layer)
    return out.resize((px, px), Image.LANCZOS)


def background(px, rounded=False):
    """Midnight navy with a soft teal light from the top-left (identical to BipPlay)."""
    S = SS
    bg = gradient((S, S), "#14244d", "#050a1c", angle_deg=60)
    bg = Image.alpha_composite(bg, radial((S, S), (S * 0.22, S * 0.12), S * 0.9, "#1d6f8f", 70, 1.8))
    bg = Image.alpha_composite(bg, radial((S, S), (S * 0.85, S * 0.95), S * 0.7, "#2a1a6b", 60, 1.6))
    if rounded:
        mask = Image.new("L", (S, S), 0)
        r = S * 0.225
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=r, fill=255)
        bg = with_mask(bg, mask)
        rim = Image.new("L", (S, S), 0)
        ImageDraw.Draw(rim).rounded_rectangle([S * 0.006, S * 0.006, S * 0.994, S * 0.994], radius=r,
                                              outline=255, width=int(S * 0.008))
        top = with_mask(gradient((S, S), "#9fd8ff", "#1a2a55", 90, 110), rim)
        bg = Image.alpha_composite(bg, top)
    return bg.resize((px, px), Image.LANCZOS)


def save(img, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True)


def full_icon(px):
    return Image.alpha_composite(background(px, rounded=True), render_mark(px, scale=1.12))


def tv_banner(width_px=640, height_px=360):
    """Fire TV / Android TV banner (320 x 180 dp): a wide tile, not a square icon. The 3D mark on the
    left, "BipPic" in Manrope ExtraBold, and a quiet "TV · Family photos" line, on midnight navy."""
    W, H = width_px * 2, height_px * 2
    bg = gradient((W, H), "#14244d", "#050a1c", angle_deg=30)
    bg = Image.alpha_composite(bg, radial((W, H), (W * 0.2, H * 0.25), W * 0.55, "#1d6f8f", 80, 1.8))
    bg = Image.alpha_composite(bg, radial((W, H), (W * 0.95, H * 1.0), W * 0.5, "#2a1a6b", 70, 1.6))
    mark = render_mark(int(H * 0.95), scale=1.05)
    bg.alpha_composite(mark, (int(-H * 0.02), 0))
    font_path = os.path.join(ROOT, "app", "src", "main", "res", "font", "manrope.ttf")
    title = ImageFont.truetype(font_path, int(H * 0.22))
    try:
        title.set_variation_by_axes([800])          # ExtraBold
    except Exception:
        pass
    sub = ImageFont.truetype(font_path, int(H * 0.075))
    try:
        sub.set_variation_by_axes([600])
    except Exception:
        pass
    d = ImageDraw.Draw(bg)
    x = int(H * 0.93)
    d.text((x, int(H * 0.47)), "BipPic", font=title, fill=(255, 255, 255, 255), anchor="ls")
    # Small pill "TV" + tagline.
    px, py = x + 4, int(H * 0.63)
    tw = d.textlength("TV", font=sub)
    d.rounded_rectangle([px, py - sub.size * 0.95, px + tw + sub.size * 0.9, py + sub.size * 0.35], radius=sub.size * 0.6,
                        fill=(61, 255, 213, 255))
    d.text((px + sub.size * 0.45, py), "TV", font=sub, fill=(5, 10, 28, 255), anchor="ls")
    d.text((px + tw + sub.size * 1.4, py), "Family photos", font=sub, fill=(190, 214, 235, 255), anchor="ls")
    # Gentle rounded corners like the launcher's tiles.
    mask = Image.new("L", (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, W - 1, H - 1], radius=int(H * 0.06), fill=255)
    return with_mask(bg, mask).resize((width_px, height_px), Image.LANCZOS)


def tv_icon_mark(px):
    """TV launcher layer: the BipPic mark inside a TV screen (bezel, glass, stand) with a "TV" tag,
    so the square icon reads as a TV app wherever a launcher shows it (owner, 2026-11-25). Kept inside
    the adaptive-icon safe zone (the central 66 of 108)."""
    S = SS
    out = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    x0, y0, x1, y1 = S * 0.20, S * 0.27, S * 0.80, S * 0.66
    r = S * 0.045
    body = Image.new("L", (S, S), 0)
    ImageDraw.Draw(body).rounded_rectangle([x0, y0, x1, y1], radius=r, fill=255)
    out = Image.alpha_composite(out, drop_shadow((S, S), body, S / 108, dy=3.0, blur=4.0, alpha=0.6))
    out = Image.alpha_composite(out, with_mask(gradient((S, S), "#dbe9ff", "#7f93b8", 90), body))
    glass = Image.new("L", (S, S), 0)
    b = S * 0.022
    ImageDraw.Draw(glass).rounded_rectangle([x0 + b, y0 + b, x1 - b, y1 - b], radius=r * 0.6, fill=255)
    out = Image.alpha_composite(out, with_mask(gradient((S, S), "#10224a", "#050a1c", 60), glass))
    mark = render_mark(int(S * 0.44), scale=1.0)
    m = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    m.alpha_composite(mark, (int(S * 0.28), int(S * 0.245)))
    out = Image.alpha_composite(out, with_mask(m, glass))
    stand = Image.new("L", (S, S), 0)
    d = ImageDraw.Draw(stand)
    d.polygon([(S * 0.46, y1), (S * 0.54, y1), (S * 0.57, S * 0.72), (S * 0.43, S * 0.72)], fill=255)
    d.rounded_rectangle([S * 0.36, S * 0.715, S * 0.64, S * 0.74], radius=S * 0.01, fill=255)
    out = Image.alpha_composite(out, with_mask(gradient((S, S), "#c9d8f2", "#6d80a6", 90), stand))
    tag = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    td = ImageDraw.Draw(tag)
    font = ImageFont.truetype(os.path.join(ROOT, "app", "src", "main", "res", "font", "manrope.ttf"), int(S * 0.075))
    try:
        font.set_variation_by_axes([800])
    except Exception:
        pass
    tx0, ty0, tx1, ty1 = S * 0.62, S * 0.21, S * 0.79, S * 0.31
    td.rounded_rectangle([tx0, ty0, tx1, ty1], radius=(ty1 - ty0) / 2, fill=(61, 255, 213, 255))
    td.text(((tx0 + tx1) / 2, (ty0 + ty1) / 2 + S * 0.002), "TV", font=font, fill=(5, 10, 28, 255), anchor="mm")
    out = Image.alpha_composite(out, tag)
    return out.resize((px, px), Image.LANCZOS)


def main():
    res = os.path.join(ROOT, "app", "src", "main", "res")
    for dens, k in DENSITIES.items():
        n = int(108 * k)
        save(background(n), os.path.join(res, f"drawable-{dens}", "ic_launcher_background.png"))
        save(render_mark(n, scale=0.78), os.path.join(res, f"drawable-{dens}", "ic_launcher_foreground.png"))
    save(full_icon(512), os.path.join(res, "drawable-nodpi", "app_logo.png"))
    # Preview: big icon, small sizes, and the round launcher crop.
    sheet = Image.new("RGBA", (1400, 660), (238, 242, 247, 255))
    sheet.alpha_composite(full_icon(560), (50, 50))
    x = 660
    for px in (192, 96, 48):
        sheet.alpha_composite(full_icon(px), (x, 50)); x += px + 40
    circ = Image.alpha_composite(background(288), render_mark(288, scale=0.78)).crop((48, 48, 240, 240))
    cm = Image.new("L", (192, 192), 0)
    ImageDraw.Draw(cm).ellipse([0, 0, 191, 191], fill=255)
    sheet.alpha_composite(with_mask(circ, cm), (660, 330))
    save(sheet, os.path.join(ROOT, "branding", "preview.png"))
    save(full_icon(1024), os.path.join(ROOT, "branding", "bippic-icon-1024.png"))
    # TV: the banner (what Fire TV / Android TV show in the app row) and the same launcher layers.
    tv_res = os.path.join(ROOT, "tv", "src", "main", "res")
    # 320 x 180 dp at xhdpi, xxhdpi and xxxhdpi (sharp on 4K TVs).
    for dens, size in {"xhdpi": (640, 360), "xxhdpi": (960, 540), "xxxhdpi": (1280, 720)}.items():
        save(tv_banner(*size), os.path.join(tv_res, f"drawable-{dens}", "tv_banner.png"))
    save(tv_banner(960, 540), os.path.join(ROOT, "branding", "bippic-tv-banner.png"))
    for dens, k in DENSITIES.items():
        n = int(108 * k)
        save(background(n), os.path.join(tv_res, f"drawable-{dens}", "ic_launcher_background.png"))
        save(tv_icon_mark(n), os.path.join(tv_res, f"drawable-{dens}", "ic_launcher_foreground.png"))
    save(Image.alpha_composite(background(1024, rounded=True), tv_icon_mark(1024)),
         os.path.join(ROOT, "branding", "bippic-tv-icon-1024.png"))
    print("icons written")


if __name__ == "__main__":
    main()
