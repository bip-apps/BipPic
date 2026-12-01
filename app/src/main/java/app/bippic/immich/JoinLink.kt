package app.bippic.immich

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * "Join a circle": the invite a family admin shows (QR code) or sends (link). Two forms:
 *
 *  - the app link, opens BipPic directly (family or public build):
 *    `bippic://join?s=<url-encoded https server>&c=<invite code>[&fp=<sha256 of the server certificate>]`
 *    `fp` only for a "Home Wi-Fi only" server (own self-signed certificate, see [HomePin]);
 *  - the invite page, the one QR code for everyone (a phone camera opens the download page, which also
 *    has "Already have BipPic? Open it"): `https://photos.example.org/join/<code>[#fp=<sha256>]`.
 *    The fingerprint is in the fragment, which browsers never send to the server.
 *
 * Pure functions (no Android classes), unit-tested.
 */
object JoinLink {
    /** Where to join and with which one-time code; [fingerprint] only for a pinned home server. */
    data class Join(val base: String, val code: String, val fingerprint: String? = null) {
        val host: String get() = HomePin.hostOf(base) ?: ""
    }

    // Invite codes are URL-safe random text (server: secrets.token_urlsafe).
    private val CODE = Regex("^[A-Za-z0-9_-]{8,64}$")

    /** Either form -> [Join], or null when it isn't a valid invite (no https, bad code, bad fingerprint). */
    fun parse(text: String?): Join? {
        val raw = text?.trim().orEmpty()
        return if (raw.startsWith("bippic://", ignoreCase = true)) parseApp(raw) else parsePage(raw)
    }

    private fun parseApp(raw: String): Join? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("bippic", true) || !uri.host.equals("join", true)) return null
        val params = (uri.rawQuery ?: "").split('&').mapNotNull { part ->
            val k = part.substringBefore('=', "")
            if (k.isEmpty()) null else k to runCatching { URLDecoder.decode(part.substringAfter('='), "UTF-8") }.getOrNull()
        }.toMap()
        val base = server(params["s"]) ?: return null
        val code = params["c"]?.trim()?.takeIf { CODE.matches(it) } ?: return null
        // A fingerprint that is there but wrong: refuse the whole link (never connect without its pin).
        val fp = params["fp"]?.let { HomePin.normalize(it) ?: return null }
        return Join(base, code, fp)
    }

    private fun parsePage(raw: String): Join? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrEmpty()) return null
        val segs = (uri.path ?: "").trim('/').split('/')
        if (segs.size != 2 || segs[0] != "join" || !CODE.matches(segs[1])) return null
        // "#fp=<sha256>": a "Home Wi-Fi only" server. There but wrong: refuse the link.
        val frag = uri.rawFragment
        val fp = if (frag.isNullOrEmpty()) null else {
            if (!frag.startsWith("fp=")) return null
            HomePin.normalize(frag.removePrefix("fp=")) ?: return null
        }
        return Join("https://${uri.rawAuthority}", segs[1], fp)
    }

    /** "https://host[:port]" without a path or a trailing slash, or null (http and others refused). */
    private fun server(s: String?): String? {
        val u = s?.trim()?.trimEnd('/') ?: return null
        if (!u.startsWith("https://", ignoreCase = true)) return null
        val uri = runCatching { URI(u) }.getOrNull() ?: return null
        if (uri.host.isNullOrEmpty() || !uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        return "https://${uri.rawAuthority}"
    }

    /** A server's plain address (not an invite): where to sign in, and its pin for a "Home Wi-Fi only" one. */
    data class Address(val url: String, val fingerprint: String? = null)

    /**
     * Scanned with "Join with an invite" but it's the server's own address (the admin page's "or scan
     * this code"): `https://host[:port][/][#fp=<sha256>]` -> [Address], so BipPic can offer to sign in
     * there. Null for an invite, http, any path, or a fingerprint that is there but wrong (never used
     * without its pin, same rule as the invite).
     */
    fun serverAddress(text: String?): Address? {
        val raw = text?.trim().orEmpty()
        if (parse(raw) != null) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrEmpty() || uri.rawQuery != null) return null
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        val frag = uri.rawFragment
        val fp = if (frag.isNullOrEmpty()) null else {
            if (!frag.startsWith("fp=")) return null
            HomePin.normalize(frag.removePrefix("fp=")) ?: return null
        }
        return Address("https://${uri.rawAuthority}", fp)
    }

    /** Typed by hand ("Type a code"): the server address (https:// optional) and the code, or a pasted link. */
    fun fromTyped(address: String, code: String): Join? {
        parse(code)?.let { return it }
        val a = address.trim().trimEnd('/')
        if (a.isEmpty() || a.startsWith("http://", ignoreCase = true)) return null
        val base = server(if (a.startsWith("https://", ignoreCase = true)) a else "https://$a") ?: return null
        val c = code.trim().takeIf { CODE.matches(it) } ?: return null
        return Join(base, c)
    }

    /** The invite page link for [join], with `#fp=` when pinned (same text as the server's `qr_link`). */
    fun qrLink(join: Join): String = "${join.base}/join/${join.code}" + (join.fingerprint?.let { "#fp=$it" } ?: "")

    /** The app link for [join] (same text as the server's `app_link`). */
    fun appLink(join: Join): String =
        "bippic://join?s=${enc(join.base)}&c=${enc(join.code)}" + (join.fingerprint?.let { "&fp=$it" } ?: "")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
