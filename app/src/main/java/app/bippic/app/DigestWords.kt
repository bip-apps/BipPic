package app.bippic.app

/**
 * The words of the weekly family digest ("This week in our family"). Pure functions (no Android), unit-tested.
 * The facts come from the family server (GET /family/digest, made there from the family TV set only); this only
 * says them, warmly and plainly. Kids get just the highlights: no numbers, no counts per person.
 */
object DigestWords {
    const val TITLE = "This week in our family"

    data class Photo(val id: String, val taken: Long, val city: String?, val ratio: Float, val by: String?,
                     val why: List<String> = emptyList(), val yearsAgo: Int = 0)
    data class Person(val name: String, val count: Int)
    data class Hearts(val total: Int, val mine: Int, val frames: List<String>)

    /** [photos], [videos], [people], [by], [hearts]: null for kids (the server leaves them out). */
    data class Digest(val kind: String, val kid: Boolean, val from: Long, val to: Long, val empty: Boolean, val cover: String?,
                      val highlights: List<Photo>, val memories: List<Photo>, val photos: Int?, val videos: Int?,
                      val people: Int?, val by: List<Person>?, val hearts: Hearts?, val joinedMembers: List<String>,
                      val joinedFrames: List<String>, val message: String?)

    enum class Page { HIGHLIGHTS, NUMBERS, MEMORIES }

    fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

    /** "Amina", "Amina and Yanis", "Amina, Yanis and Lina". */
    fun names(list: List<String>): String = when (list.size) {
        0 -> ""
        1 -> list[0]
        else -> list.dropLast(1).joinToString(", ") + " and " + list.last()
    }

    /** The one line under the title: "43 new photos from 4 of you". */
    fun headline(d: Digest): String {
        if (d.empty) return d.message ?: if (d.memories.isNotEmpty()) QUIET_WITH_MEMORIES else QUIET
        if (d.kid) return if (d.highlights.size == 1) "The best family photo of the week" else "The best family photos of the week"
        val photos = d.photos ?: 0
        val videos = d.videos ?: 0
        val what = when {
            photos > 0 && videos > 0 -> count(photos, "new photo", "new photos") + " and " + count(videos, "video", "videos")
            videos > 0 -> count(videos, "new video", "new videos")
            else -> count(photos, "new photo", "new photos")
        }
        val who = d.by.orEmpty()
        return when {
            who.size == 1 -> "$what from ${who[0].name}"
            (d.people ?: 0) > 1 -> "$what from ${d.people} of you"
            else -> what
        }
    }

    const val QUIET = "A quiet week: no new photos yet. New ones will show up here."
    const val QUIET_WITH_MEMORIES = "A quiet week: no new photos. Here are some memories from past years instead."

    /** "Bo added 12 photos" for each person, the most first (adults only). */
    fun whoLines(d: Digest): List<String> =
        d.by.orEmpty().map { "${it.name} added ${count(it.count, "photo or video", "photos and videos")}" }

    /** "Grandma's TV loved 2 photos this week, 1 of them yours." or null. */
    fun heartsLine(h: Hearts?): String? {
        if (h == null || h.total == 0) return null
        val from = if (h.frames.size == 1) h.frames[0] else "Your photo frames"
        val mine = when {
            h.mine == 0 -> ""
            h.mine == h.total && h.total == 1 -> ", and it's yours"
            h.mine == h.total -> ", all of them yours"
            else -> ", ${h.mine} of them yours"
        }
        return "$from loved ${count(h.total, "photo", "photos")} this week$mine."
    }

    /** Who joined, and (adults) photo frames added. */
    fun joinedLines(d: Digest): List<String> = listOfNotNull(
        d.joinedMembers.takeIf { it.isNotEmpty() }?.let { "${names(it)} joined the family. Welcome!" },
        d.joinedFrames.takeIf { it.isNotEmpty() && !d.kid }?.let {
            if (it.size == 1) "${it[0]} now shows the family's photos." else "${names(it)} now show the family's photos."
        },
    )

    /** "2 years ago", with the town when known. */
    fun memoryLabel(p: Photo): String =
        (if (p.yearsAgo <= 1) "A year ago" else "${p.yearsAgo} years ago") + (p.city?.let { " · $it" } ?: "")

    /** Why a photo is among the best, in a few words ("A favourite · Loved on a photo frame"), or null. */
    fun whyLine(why: List<String>): String? = why.mapNotNull {
        when (it) {
            "favorite" -> "A favourite"
            "loved" -> "Loved on a photo frame"
            "people" -> "Family faces"
            else -> null
        }
    }.joinToString(" · ").ifEmpty { null }

    /** The swipe pages: highlights first; the numbers (adults, when there is something to say); memories. */
    fun pages(d: Digest): List<Page> = buildList {
        add(Page.HIGHLIGHTS)
        if (!d.kid && (!d.empty || joinedLines(d).isNotEmpty() || heartsLine(d.hearts) != null)) add(Page.NUMBERS)
        else if (d.kid && joinedLines(d).isNotEmpty()) add(Page.NUMBERS)
        if (d.memories.isNotEmpty()) add(Page.MEMORIES)
    }

    /** The gentle Sunday note: (title, text), or null for a quiet week (nothing to tell, so no note). */
    fun notification(d: Digest): Pair<String, String>? {
        if (d.empty) return null
        if (d.kid) return TITLE to "Come and see the best family photos of the week."
        val more = if (d.memories.isNotEmpty()) ", and memories from past years" else ""
        return TITLE to headline(d) + more + "."
    }

    /**
     * Time to ask the server for this week's digest? Only on Sunday evening (18:00 to 22:59, the phone's own time),
     * when the note is on, and not if this week's was already looked at. [isoDay]: 1 = Monday … 7 = Sunday.
     */
    fun timeToAsk(enabled: Boolean, isoDay: Int, hour: Int, now: Long, lastTo: Long): Boolean =
        enabled && isoDay == 7 && hour in 18..22 && now - lastTo > 6 * 24 * 3_600_000L

    /** Default for the "Weekly family digest" note: on for adults, off for kids (they can turn it on). */
    fun defaultOn(kid: Boolean) = !kid
}
