package app.bippic.app

/**
 * The plain words of circles (who can see what) and of links shared outside the family. Pure functions
 * (no Android), so they are unit-tested. What a circle allows is decided by the server; these only say it.
 */
object CircleWords {
    /** Shown when the server didn't send its own summary (it always does; this is only a fallback). */
    val fallbackSummary = mapOf(
        "family" to "Everyone in your family: full quality, exact places, comments. Never expires.",
        "friends" to "Large copies, town only, no faces or camera details.",
        "others" to "A link: view only, smaller copies, no location, no comments. It expires.",
    )

    fun days(d: Int): String = if (d == 1) "1 day" else "$d days"

    /** A PIN is optional: empty, or 4 to 8 digits (the server checks the same). */
    fun pinOk(pin: String): Boolean = pin.isEmpty() || (pin.length in 4..8 && pin.all { it in '0'..'9' })

    /** "just now", "5 min ago", "3 hours ago", "yesterday", "4 days ago". Times in seconds. */
    fun ago(at: Long, now: Long): String {
        val s = (now - at).coerceAtLeast(0)
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60} min ago"
            s < 86400 -> (s / 3600).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
            s < 2 * 86400 -> "yesterday"
            else -> "${s / 86400} days ago"
        }
    }

    /** "Not opened yet" · "Opened once, 2 hours ago" · "Opened 3 times, last yesterday". */
    fun opened(views: Int, lastAt: Long?, now: Long): String = when {
        views <= 0 || lastAt == null -> "Not opened yet"
        views == 1 -> "Opened once, ${ago(lastAt, now)}"
        else -> "Opened $views times, last ${ago(lastAt, now)}"
    }

    /** "Ends in 6 days" · "Ends tomorrow" · "Ends in 3 hours" · "Ends in a few minutes". */
    fun ends(expiresAt: Long, now: Long): String {
        val s = expiresAt - now
        return when {
            s <= 0 -> "Ending now"
            s < 3600 -> "Ends in a few minutes"
            s < 86400 -> (s / 3600).let { if (it == 1L) "Ends in 1 hour" else "Ends in $it hours" }
            s < 2 * 86400 -> "Ends tomorrow"
            else -> "Ends in ${s / 86400} days"
        }
    }

    /** One line for a link in "Shared outside the family". */
    fun status(state: String, views: Int, viewLimit: Int?, lastAt: Long?, expiresAt: Long, now: Long): String = when (state) {
        "preparing" -> "Getting the photos ready…"
        "active" -> opened(views, lastAt, now) + " · " + ends(expiresAt, now) +
            (viewLimit?.let { " · ${(it - views).coerceAtLeast(0)} of $it views left" } ?: "")
        "last_view" -> opened(views, lastAt, now) + " · last view, ends soon"
        "expired" -> "Expired · " + opened(views, lastAt, now)
        "used_up" -> "All views used · " + opened(views, lastAt, now)
        "stopped" -> "Stopped · " + opened(views, lastAt, now)
        "locked" -> "Stopped: too many wrong PINs"
        "failed" -> "Couldn't prepare the photos. Try again."
        else -> state
    }

    // ---------- Friends ----------

    /** An expiry choice for Friends: null = until you stop it. */
    fun expiry(d: Int?): String = if (d == null) "Never" else days(d)

    /** Who a Friends share is for: "All friends", "Al", "Al and Bea", "Al, Bea and 2 more". */
    fun audience(everyone: Boolean, names: List<String>): String = if (everyone) "All friends" else names(names, "No one")

    /** "Not seen yet" · "Seen by Al" · "Seen by Al and Bea" · "Seen by Al, Bea and 2 more". */
    fun seenBy(names: List<String>): String = if (names.isEmpty()) "Not seen yet" else "Seen by " + names(names, "")

    private fun names(n: List<String>, none: String): String = when (n.size) {
        0 -> none
        1 -> n[0]
        2 -> "${n[0]} and ${n[1]}"
        3 -> "${n[0]}, ${n[1]} and ${n[2]}"
        else -> "${n[0]}, ${n[1]} and ${n.size - 2} more"
    }

    /** Under a photo shared with a friend: "6 May 2024 · Lyon, France" (the date as the server sends it, YYYY-MM-DD). */
    fun caption(date: String?, place: String?): String {
        val d = date?.let { s ->
            val m = Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(s) ?: return@let s
            val (y, mo, day) = m.destructured
            val month = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
                .getOrNull(mo.toInt() - 1) ?: return@let s
            "${day.toInt()} $month $y"
        }
        return listOfNotNull(d, place?.takeIf { it.isNotBlank() }).joinToString(" · ")
    }

    /** One line for a Friends share in "Shared outside the family". */
    fun friendsStatus(state: String, seen: List<String>, likes: Int, comments: Int, expiresAt: Long?, now: Long): String = when (state) {
        "preparing" -> "Getting the photos ready…"
        "active" -> listOfNotNull(seenBy(seen),
            likes.takeIf { it > 0 }?.let { if (it == 1) "1 like" else "$it likes" },
            comments.takeIf { it > 0 }?.let { if (it == 1) "1 comment" else "$it comments" },
            expiresAt?.let { ends(it, now) }).joinToString(" · ")
        "expired" -> "Expired · " + seenBy(seen)
        "stopped" -> "Stopped · " + seenBy(seen)
        "failed" -> "Couldn't prepare the photos. Try again."
        else -> state
    }

    /** A line of a link's log. */
    fun event(kind: String): String = when (kind) {
        "ready" -> "Link ready"
        "opened" -> "Opened"
        "wrong_pin" -> "Wrong PIN"
        "paused" -> "Paused 15 minutes after 5 wrong PINs"
        "locked" -> "Stopped after too many wrong PINs"
        "used_up" -> "All views used"
        "expired" -> "Expired"
        "stopped" -> "Stopped"
        "failed" -> "Couldn't prepare the photos"
        else -> kind
    }
}
