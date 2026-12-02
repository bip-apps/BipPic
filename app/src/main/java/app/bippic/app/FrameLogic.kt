package app.bippic.app

import app.bippic.immich.HomePin
import java.net.URI
import java.net.URLDecoder

/**
 * "Grandparents mode": the photo frame's rules, as pure functions (no Android), unit-tested. The server decides
 * WHAT a frame may show (frames.py: only what the family TV may show); these decide the order it plays in, when
 * it sleeps, which photos it keeps for offline, and the words the family member sees on their phone.
 */
object FrameLogic {
    /** One photo of the frame's feed. [memory]: an older photo mixed in ("On this day" or from the years before). */
    data class Photo(val id: String, val taken: Long, val city: String?, val memory: Boolean, val loved: Boolean = false)

    // ---------------- night hours (set from a phone, never on the frame) ----------------

    /** [minute] of the day (0..1439) inside [start, end): may span midnight (22:00-07:00). Null or equal: never. */
    fun isNight(minute: Int, start: Int?, end: Int?): Boolean {
        if (start == null || end == null || start == end) return false
        val m = Math.floorMod(minute, 1440)
        return if (start < end) m in start until end else m >= start || m < end
    }

    /** Minutes until the night ends (the frame wakes then), or 0 when it's not night. */
    fun minutesToMorning(minute: Int, start: Int?, end: Int?): Int =
        if (!isNight(minute, start, end)) 0 else Math.floorMod(end!! - Math.floorMod(minute, 1440), 1440)

    fun hhmm(minute: Int): String = "%02d:%02d".format(Math.floorMod(minute, 1440) / 60, Math.floorMod(minute, 1440) % 60)

    fun nightLabel(start: Int?, end: Int?): String =
        if (start == null || end == null || start == end) "No night hours: always on" else "Sleeps ${hhmm(start)} – ${hhmm(end)}"

    // ---------------- the order it plays in ----------------

    /**
     * Newest photos first, with a memory mixed in after every [every] new ones; once the new ones run out, the
     * remaining memories. Each photo once (the first time it appears wins).
     */
    fun order(recent: List<Photo>, memories: List<Photo>, every: Int = 3): List<Photo> {
        val seen = HashSet<String>()
        val out = ArrayList<Photo>(recent.size + memories.size)
        fun add(p: Photo) { if (seen.add(p.id)) out += p }
        val mem = memories.iterator()
        recent.forEachIndexed { i, p ->
            add(p)
            if ((i + 1) % every.coerceAtLeast(1) == 0 && mem.hasNext()) add(mem.next())
        }
        mem.forEachRemaining { add(it) }
        return out
    }

    /** Offline: only photos kept on the device can be shown; the order stays the same. Nothing kept: nothing. */
    fun playable(order: List<Photo>, kept: Set<String>, online: Boolean): List<Photo> =
        if (online) order else order.filter { it.id in kept }

    /** The photos to keep on the device for offline (the first [n] it will play), and the ones it can forget. */
    fun keep(order: List<Photo>, n: Int): Set<String> = order.take(n.coerceAtLeast(0)).map { it.id }.toSet()

    /** The caption under a photo: the town and the date ("Lyon · 14 July 2026"), or just the date. */
    fun caption(city: String?, date: String): String =
        listOfNotNull(city?.trim()?.takeIf { it.isNotEmpty() && it != "null" }, date.takeIf { it.isNotBlank() }).joinToString(" · ")

    // ---------------- the frame's QR code: bippic://frame?s=<https server>&c=<code>[&fp=<sha256>] ----------------

    data class Link(val base: String, val code: String, val fingerprint: String?) {
        val host: String get() = HomePin.hostOf(base) ?: ""
    }

    private val CODE = Regex("^[A-Z0-9]{6,20}$")

    /** The frame's QR code -> [Link], or null (not https, bad code, a fingerprint that is there but wrong). */
    fun parseLink(text: String?): Link? {
        val raw = text?.trim().orEmpty()
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("bippic", true) || !uri.host.equals("frame", true)) return null
        val params = (uri.rawQuery ?: "").split('&').mapNotNull { part ->
            val k = part.substringBefore('=', "")
            if (k.isEmpty()) null else k to runCatching { URLDecoder.decode(part.substringAfter('='), "UTF-8") }.getOrNull()
        }.toMap()
        val s = params["s"]?.trim()?.trimEnd('/') ?: return null
        if (!s.startsWith("https://", ignoreCase = true)) return null
        val server = runCatching { URI(s) }.getOrNull() ?: return null
        if (server.host.isNullOrEmpty() || !server.rawPath.isNullOrEmpty()) return null
        val code = params["c"]?.trim()?.uppercase()?.takeIf { CODE.matches(it) } ?: return null
        val fp = params["fp"]?.let { HomePin.normalize(it) ?: return null }
        return Link("https://${server.rawAuthority}", code, fp)
    }

    // ---------------- the family member's words ----------------

    /** "Family photos", "Family photos and Summer", "Summer and Paris", ... */
    fun shows(family: Boolean, albums: List<String>): String {
        val parts = (if (family) listOf("Family photos") else emptyList()) + albums
        return when (parts.size) {
            0 -> "Nothing yet"
            1 -> parts[0]
            else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        }
    }

    /** "Not linked yet", "On now", "Seen 2 h ago". [lastSeen] and [now] in seconds. */
    fun seen(linked: Boolean, lastSeen: Long?, now: Long): String = when {
        !linked -> "Not linked yet"
        lastSeen == null -> "Linked, not seen yet"
        now - lastSeen < 20 * 60 -> "On now"
        else -> "Seen " + CircleWords.ago(lastSeen, now)
    }

    /** The Family tab's quiet line: "Grandma's TV loved 2 of your photos". */
    fun heartsLine(frames: List<String>, count: Int): String? {
        if (count <= 0 || frames.isEmpty()) return null
        val who = frames.distinct().let { if (it.size == 1) it[0] else if (it.size == 2) "${it[0]} and ${it[1]}" else "${it[0]} and others" }
        return "$who loved " + if (count == 1) "1 of your photos" else "$count of your photos"
    }
}
