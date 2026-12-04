"""Privacy check: "where do I stand?" in one read-only answer (owner, 2026-12-01).

GET /family/privacy gathers what this server knows for the person asking, under the same rules as the
screens it summarises (nothing here can be seen that those routes wouldn't show):

- outside the family (circles only; not for kids): live links for Others and live Friends shares, how many,
  the soonest to end, the last time one was opened or seen, and who Friends shares are for. Each adult sees
  their own; the family admin sees the whole family's (as in "Shared outside the family").
- the family: how many members, the admins by name, adults, kids; photo frames by name (not for kids); friends
  (circles); for the admin only,
  requests waiting for approval and kids' phones signed in by QR code.
- how the server is reached, from BIPPIC_PUBLIC_URL: Home Wi-Fi only (an IP address, with the certificate
  pinned by the phones when the server has a fingerprint), Tailscale, a home-network name, or its own domain;
  and whether outside links are possible.
- the web viewer: how many browsers this person has signed in (web.py).

It changes nothing and calls nothing upstream (no Immich, no Pocket ID): counts and names from this server's
own database. With circles off it still answers, without the outside part.
"""
from __future__ import annotations

import ipaddress
import urllib.parse
from typing import Optional

from fastapi import APIRouter, Depends

from .db import Database, now

HOME_WIFI, TAILSCALE, HOME_NETWORK, DOMAIN = "home_wifi", "tailscale", "home_network", "domain"
_LOCAL_SUFFIXES = (".local", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".localdomain", ".invalid", ".test")


def access_of(public_url: str) -> str:
    """How phones reach this server, from its public address (the same rules as share_gateway.internet_reachable)."""
    host = (urllib.parse.urlsplit(public_url if "://" in public_url else "https://" + public_url).hostname or "").lower()
    try:
        ip = ipaddress.ip_address(host)
        return TAILSCALE if ip in ipaddress.ip_network("100.64.0.0/10") else HOME_WIFI
    except ValueError:
        pass
    if host.endswith(".ts.net"):
        return TAILSCALE
    if not host or "." not in host or host == "localhost" or host.endswith(_LOCAL_SUFFIXES):
        return HOME_NETWORK
    return DOMAIN


def _table(db: Database, name: str) -> bool:
    return db.r.execute("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", (name,)).fetchone() is not None


def outside(db: Database, m: dict) -> dict:
    """Live links (Others) and live Friends shares: the caller's own, or the family's for the admin."""
    family_wide = m["role"] == "admin"
    t = now()
    links = {"live": 0, "soonest_end": None, "last_opened_at": None, "views": 0}
    if _table(db, "shares"):
        where, args = ("", ()) if family_wide else (" AND owner_id = ?", (m["immich_id"],))
        row = db.r.execute(
            "SELECT COUNT(*) AS n, MIN(expires_at) AS soonest, MAX(last_view_at) AS last, COALESCE(SUM(views), 0) AS views "
            "FROM shares WHERE state IN ('preparing', 'active', 'last_view') AND expires_at > ?" + where,
            (t, *args)).fetchone()
        links = {"live": row["n"], "soonest_end": row["soonest"], "last_opened_at": row["last"], "views": row["views"]}
    friends = {"live": 0, "everyone": False, "to": [], "soonest_end": None, "last_seen_at": None}
    if _table(db, "friend_shares"):
        where, args = ("", ()) if family_wide else (" AND s.owner_id = ?", (m["immich_id"],))
        live = ("FROM friend_shares s JOIN members o ON o.immich_id = s.owner_id AND o.status = 'active' "
                "WHERE s.state IN ('preparing', 'active') AND (s.expires_at IS NULL OR s.expires_at > ?)" + where)
        row = db.r.execute("SELECT COUNT(*) AS n, MAX(s.everyone) AS everyone, MIN(s.expires_at) AS soonest " + live,
                           (t, *args)).fetchone()
        to = [x["name"] for x in db.r.execute(
            "SELECT DISTINCT f.name FROM friend_share_to x JOIN friends f ON f.id = x.friend_id AND f.status = 'active' "
            "WHERE x.share_id IN (SELECT s.id " + live + ") ORDER BY f.name LIMIT 20", (t, *args)).fetchall()]
        seen = db.r.execute("SELECT MAX(v.last_at) AS last FROM friend_views v WHERE v.share_id IN (SELECT s.id " + live + ")",
                            (t, *args)).fetchone()
        friends = {"live": row["n"], "everyone": bool(row["everyone"]), "to": to, "soonest_end": row["soonest"],
                   "last_seen_at": seen["last"]}
    return {"scope": "family" if family_wide else "own", "links": links, "friends": friends,
            "total": links["live"] + friends["live"]}


def people(db: Database, m: dict, circles_on: bool) -> dict:
    rows = db.r.execute("SELECT name, role FROM members WHERE status = 'active' ORDER BY created_at").fetchall()
    out = {"members": len(rows), "admins": [x["name"] for x in rows if x["role"] == "admin"],
           "adults": sum(1 for x in rows if x["role"] == "adult"), "kids": sum(1 for x in rows if x["role"] == "kid")}
    if m["role"] == "kid":
        return out
    # Photo frames (TVs or tablets showing the family's photos), by name.
    if _table(db, "frames"):
        from .frames import frame_names
        out["frames"] = frame_names(db)
    if circles_on and _table(db, "friends"):
        out["friends"] = db.r.execute("SELECT COUNT(*) FROM friends WHERE status = 'active'").fetchone()[0]
    if m["role"] == "admin":
        out["pending"] = db.r.execute("SELECT COUNT(*) FROM join_requests WHERE status = 'pending'").fetchone()[0]
        out["kid_phones"] = db.r.execute(
            "SELECT COUNT(*) FROM kid_devices d JOIN members k ON k.immich_id = d.immich_id AND k.status = 'active' "
            "WHERE d.revoked_at IS NULL").fetchone()[0]
    return out


def server(cfg) -> dict:
    access = access_of(cfg.public_url)
    from .family import pin_applies
    return {"access": access, "outside_links": access == DOMAIN,
            # Phones trust exactly this server's own certificate (a "Home Wi-Fi only" server with its fingerprint set).
            "pinned": bool(cfg.tls_fingerprint) and pin_applies(cfg.public_url)}


def privacy_router(db: Database, cfg, member_dep) -> APIRouter:
    r = APIRouter()

    @r.get("/family/privacy")
    def privacy(m: dict = Depends(member_dep)):
        kid = m["role"] == "kid"
        out: dict[str, Optional[object]] = {"role": m["role"], "circles": bool(cfg.circles), "people": people(db, m, cfg.circles),
                                            "server": server(cfg)}
        # Kids share nothing outside the family ("Ask a parent"): their check has no outside part.
        out["outside"] = outside(db, m) if cfg.circles and not kid else None
        # The web viewer (web.py): how many browsers this person has signed in ("Sign out all" in the app).
        from .web import browsers_of
        out["web"] = {"browsers": browsers_of(db, m["immich_id"])}
        return out

    return r
