"""Circles: who can see a photo, and what they get (owner, 2026-12-01).

Three circles, each with built-in rules the SERVER applies (the app never decides what leaves):

    |                | Family        | Friends (step 2)            | Others (step 1: links)          |
    | quality        | original      | large, 2048 px              | medium, 1280 px                 |
    | location       | exact         | town only (as text; no GPS) | removed                         |
    | camera, device | yes           | removed                     | removed                         |
    | people, faces  | yes           | removed                     | removed                         |
    | date taken     | yes           | yes                         | removed                         |
    | download       | yes           | the owner's choice (off)    | no (view only, best effort)     |
    | comments       | yes           | yes                         | no                              |
    | expiry         | never         | optional                    | always: 1, 7 or 30 days         |
    | extras         |               |                             | optional PIN, optional views    |
    | kids           | normal        | can't share                 | can't share ("Ask a parent")    |

This is the ONE place those rules live: :func:`resolve` turns a circle plus a share's own choices into
the :class:`Policy` of that share, and refuses any choice looser than its circle allows (a share may
be stricter than its circle, never looser). :func:`clean_image` applies a policy to a photo. The link
gateway (share_gateway.py) uses both; Friends (step 2) and BipPlay (step 3) are meant to reuse them.

"Town only" for Friends: the town is never written into the copy (no GPS at all); the page may show
Immich's own place name (Immich finds it offline, from its bundled place list) as a caption.
"""
from __future__ import annotations

import io
from dataclasses import asdict, dataclass, fields, replace
from typing import Optional

# Circles are for the public apps: a server has them on unless its .env says BIPPIC_CIRCLES=0. (The
# private source repository keeps this default off; its public export turns it on.)
CIRCLES_DEFAULT = True

FAMILY, FRIENDS, OTHERS = "family", "friends", "others"
GPS_LEVELS = ("none", "city", "exact")          # strictest first
ASK_A_PARENT = "Ask a parent: kids can't share outside the family."
MAX_PIXELS = 80_000_000                          # refuse decoding anything bigger (decompression bombs)


def circles_enabled(env) -> bool:
    """BIPPIC_CIRCLES=1/0 in the server's .env; unset: this build's default."""
    raw = (env.get("BIPPIC_CIRCLES") or "").strip().lower()
    if not raw:
        return CIRCLES_DEFAULT
    return raw in ("1", "true", "yes", "on")


class PolicyError(ValueError):
    """A share asked for something its circle doesn't allow. [kid]: refused because a kid asked."""

    def __init__(self, message: str, kid: bool = False):
        super().__init__(message)
        self.kid = kid


@dataclass(frozen=True)
class Policy:
    circle: str
    max_px: Optional[int]          # longest side of the copy; None: original quality
    gps: str                       # exact | city | none
    camera: bool                   # camera, lens, phone model, software
    people: bool                   # faces and names of people
    date: bool                     # the date the photo was taken
    download: bool                 # the viewer may download it
    comments: bool
    expiry_days: Optional[int]     # None: never expires
    pin: bool                      # a PIN is asked before anything is shown
    view_limit: Optional[int]      # the link stops after this many opens; None: no limit

    def as_dict(self) -> dict:
        return asdict(self)


@dataclass(frozen=True)
class Circle:
    name: str
    label: str
    summary: str                    # what it allows, in plain words (shown in the app's "Who can see this?")
    default: Policy                 # what a share gets when it asks for nothing special
    loosest: Policy                 # the loosest a share in this circle may ever be
    expiry_choices: tuple           # the expiries a share may pick (None: never); () = never, no choice
    extras: bool                    # optional PIN and view limit
    kids_can_share: bool
    by_link: bool                   # served by the link gateway (/s/<token>); Family: inside the family


def _p(circle, max_px, gps, camera, people, date, download, comments, expiry_days, pin=False, view_limit=None):
    return Policy(circle, max_px, gps, camera, people, date, download, comments, expiry_days, pin, view_limit)


_FAMILY = _p(FAMILY, None, "exact", True, True, True, True, True, None)
_FRIENDS = _p(FRIENDS, 2048, "city", False, False, True, False, True, None)
_OTHERS = _p(OTHERS, 1280, "none", False, False, False, False, False, 7)

CIRCLES: dict[str, Circle] = {
    FAMILY: Circle(FAMILY, "Family", "Everyone in your family: full quality, exact places, comments. Never expires.",
                   _FAMILY, _FAMILY, (), False, True, False),
    FRIENDS: Circle(FRIENDS, "Friends", "Large copies, town only, no faces or camera details. View only unless you allow "
                                        "downloads. Kids can't share here.",
                    _FRIENDS, replace(_FRIENDS, download=True), (None, 1, 7, 30, 90), False, False, True),
    OTHERS: Circle(OTHERS, "Others", "A link: view only, smaller copies, no location, no comments. It expires. "
                                     "Kids can't share here.",
                   _OTHERS, replace(_OTHERS, expiry_days=30), (1, 7, 30), True, False, True),
}

OVERRIDABLE = {f.name for f in fields(Policy)} - {"circle"}


def looser(field: str, value, limit) -> bool:
    """Is [value] looser (shows more, lasts longer) than [limit] for this field?"""
    if field in ("max_px", "expiry_days"):           # None = no limit at all
        return limit is not None and (value is None or value > limit)
    if field == "gps":
        return GPS_LEVELS.index(value) > GPS_LEVELS.index(limit)
    if field in ("pin", "view_limit"):               # a PIN or a view limit only ever makes a share stricter
        return False
    return bool(value) and not bool(limit)            # camera, people, date, download, comments


def stricter_or_equal(a: Policy, b: Policy) -> bool:
    """True when [a] shows nothing [b] wouldn't (each field as strict or stricter)."""
    return not any(looser(f, getattr(a, f), getattr(b, f)) for f in OVERRIDABLE)


def _check_type(field: str, value) -> None:
    if field in ("camera", "people", "date", "download", "comments", "pin"):
        if not isinstance(value, bool):
            raise PolicyError(f"{field}: true or false")
    elif field == "gps":
        if value not in GPS_LEVELS:
            raise PolicyError("gps: exact, city or none")
    elif field == "max_px":
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or not 320 <= value <= 10_000):
            raise PolicyError("max_px: 320 to 10000 pixels")
    elif field == "expiry_days":
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or value < 1):
            raise PolicyError("expiry_days: a number of days")
    elif field == "view_limit":
        if value is not None and (isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 1000):
            raise PolicyError("view_limit: 1 to 1000")


def resolve(circle: str, overrides: Optional[dict] = None, kid: bool = False) -> Policy:
    """The policy of one share: its circle's defaults, with the share's own choices (only stricter ones)."""
    c = CIRCLES.get(circle)
    if c is None:
        raise PolicyError("No such circle")
    if kid and not c.kids_can_share:
        raise PolicyError(ASK_A_PARENT, kid=True)
    overrides = dict(overrides or {})
    unknown = set(overrides) - OVERRIDABLE
    if unknown:
        raise PolicyError(f"Unknown setting: {', '.join(sorted(unknown))}")
    for f, v in overrides.items():
        _check_type(f, v)
        if f in ("pin", "view_limit") and v and not c.extras:
            raise PolicyError(f"{c.label}: no PIN or view limit here")
        if f == "expiry_days" and v != c.default.expiry_days and v not in c.expiry_choices:
            choices = ", ".join("never" if d is None else f"{d} day" + ("s" if d > 1 else "") for d in c.expiry_choices)
            raise PolicyError(f"{c.label}: the link can last {choices}" if choices else f"{c.label}: never expires")
        if looser(f, v, getattr(c.loosest, f)):
            raise PolicyError(f"{c.label}: {f} can't be looser than the circle allows")
    return replace(c.default, **overrides)


def describe() -> list[dict]:
    """The circles for the app's "Who can see this?" sheet (the server's own words and limits)."""
    return [{"name": c.name, "label": c.label, "summary": c.summary, "by_link": c.by_link,
             "kids_can_share": c.kids_can_share, "extras": c.extras,
             "expiry_choices": list(c.expiry_choices), "default": c.default.as_dict()} for c in CIRCLES.values()]


# ---------- applying a policy to a photo ----------

class CleanError(ValueError):
    """Not a picture this server can read (or too big to try)."""


_EXIF_IFD, _GPS_IFD = 0x8769, 0x8825
_DATE_TAGS = (36867, 36868, 36880, 36881)          # DateTimeOriginal, DateTimeDigitized, their time zones
_CAMERA_TAGS = (271, 272, 305)                     # Make, Model, Software
_CAMERA_EXIF_TAGS = (42035, 42036, 33434, 33437, 34855, 37386)   # lens make/model, exposure, f-number, ISO, focal length


def clean_image(data: bytes, policy: Policy) -> tuple[bytes, int, int]:
    """A new JPEG made from the pixels only, sized and tagged as [policy] allows: returns (jpeg, width, height).

    Every byte of the original's metadata is dropped (EXIF, GPS, XMP, IPTC, maker notes, thumbnails, ICC,
    comments): the copy is re-encoded from decoded pixels into a fresh image, and only the tags the policy
    keeps (date, camera, exact GPS) are written back, one by one. Faces and people's names live in Immich's
    database and in XMP, never copied here. The orientation is applied to the pixels first."""
    from PIL import Image, ImageCms, ImageOps
    try:
        src = Image.open(io.BytesIO(data))
        w, h = src.size
        if w * h > MAX_PIXELS:
            raise CleanError("picture too large")
        if policy.max_px and src.format == "JPEG":
            src.draft("RGB", (policy.max_px, policy.max_px))     # decode at about the size needed (weak servers)
        exif = src.getexif()
        keep = Image.Exif()
        if policy.date:
            for t in _DATE_TAGS:
                if t in exif.get_ifd(_EXIF_IFD):
                    keep.get_ifd(_EXIF_IFD)[t] = exif.get_ifd(_EXIF_IFD)[t]
            if 306 in exif:
                keep[306] = exif[306]
        if policy.camera:
            for t in _CAMERA_TAGS:
                if t in exif:
                    keep[t] = exif[t]
            for t in _CAMERA_EXIF_TAGS:
                if t in exif.get_ifd(_EXIF_IFD):
                    keep.get_ifd(_EXIF_IFD)[t] = exif.get_ifd(_EXIF_IFD)[t]
        if policy.gps == "exact" and exif.get_ifd(_GPS_IFD):
            keep.get_ifd(_GPS_IFD).update(exif.get_ifd(_GPS_IFD))
        icc = src.info.get("icc_profile")
        im = ImageOps.exif_transpose(src)
        if im.mode in ("RGBA", "LA", "PA") or (im.mode == "P" and "transparency" in im.info):
            rgba = im.convert("RGBA")
            im = Image.new("RGB", rgba.size, (255, 255, 255))
            im.paste(rgba, mask=rgba.getchannel("A"))
        else:
            im = im.convert("RGB")
        if icc:                                        # wide-colour photos: to plain sRGB, so no profile is needed
            try:
                im = ImageCms.profileToProfile(im, ImageCms.ImageCmsProfile(io.BytesIO(icc)),
                                               ImageCms.createProfile("sRGB"), outputMode="RGB")
            except Exception:
                pass
        if policy.max_px:
            im.thumbnail((policy.max_px, policy.max_px), Image.Resampling.LANCZOS)
        fresh = Image.frombytes("RGB", im.size, im.tobytes())     # pixels only: no info, no profile, nothing else
    except CleanError:
        raise
    except Exception as e:                             # not an image Pillow can read (HEIC without a plugin, broken)
        raise CleanError(f"can't read this picture ({type(e).__name__})")
    out = io.BytesIO()
    extra = {"exif": keep.tobytes()} if len(keep) or keep.get_ifd(_EXIF_IFD) or keep.get_ifd(_GPS_IFD) else {}
    fresh.save(out, "JPEG", quality=85, optimize=True, progressive=True, **extra)
    return out.getvalue(), fresh.width, fresh.height
