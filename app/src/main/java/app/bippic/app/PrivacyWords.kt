package app.bippic.app

/**
 * The plain words of the Privacy check ("where do I stand?"). Pure functions (no Android), unit-tested.
 * Each line says one thing in one sentence, with a tone (all good, worth knowing, something to do) and
 * maybe an action. Facts come from the family server (GET /family/privacy) and from this phone.
 */
object PrivacyWords {
    enum class Tone { GOOD, NOTE, ACT }

    /** [action]: the button's word; [key] tells the screen what that button does. */
    data class Line(val key: String, val tone: Tone, val text: String, val action: String? = null)

    data class Summary(val tone: Tone, val title: String, val text: String)

    // ---------- what the server says (GET /family/privacy) ----------

    data class Outside(val familyWide: Boolean, val links: Int, val linksSoonestEnd: Long?, val linksLastOpened: Long?,
                       val friendShares: Int, val friendsEveryone: Boolean, val friendsTo: List<String>,
                       val friendsSoonestEnd: Long?, val friendsLastSeen: Long?) {
        val total: Int get() = links + friendShares
    }

    /** [friends], [pending], [kidPhones]: null when this person isn't told (circles off, not the admin). */
    data class People(val members: Int, val admins: List<String>, val adults: Int, val kids: Int,
                      val friends: Int?, val pending: Int?, val kidPhones: Int?, val frames: List<String>? = null)

    /** How the family server is reached, as the server sees itself: home_wifi | tailscale | home_network | domain. */
    data class Server(val access: String, val outsideLinks: Boolean, val pinned: Boolean)

    /** [web]: browsers this person signed in to the web viewer (null: an older server that doesn't say). */
    data class Report(val role: String, val circles: Boolean, val people: People, val server: Server, val outside: Outside?,
                      val web: Int? = null)

    // ---------- the badge at the top ----------

    /** [outside]: null when there are no circles (the family build, or a server with circles off). */
    fun summary(outside: Outside?, kid: Boolean): Summary = when {
        kid -> Summary(Tone.GOOD, "All private", "Only your family can see your photos.")
        outside == null -> Summary(Tone.GOOD, "All private", "BipPic shares your photos only inside your family.")
        outside.total == 0 -> Summary(Tone.GOOD, "All private",
            if (outside.familyWide) "Nothing of the family's is shared outside the family."
            else "Nothing of yours is shared outside the family.")
        else -> Summary(Tone.NOTE, things(outside.total) + " shared outside the family",
            "You can see each one and stop it at any time.")
    }

    private fun things(n: Int) = if (n == 1) "1 thing" else "$n things"

    // ---------- 1. outside the family (circles) ----------

    fun outsideLines(o: Outside, now: Long): List<Line> {
        if (o.total == 0) return listOf(Line("outside", Tone.GOOD,
            if (o.familyWide) "Nothing of the family's is shared outside the family."
            else "Nothing of yours is shared outside the family."))
        val out = mutableListOf<Line>()
        if (o.links > 0) {
            val head = (if (o.links == 1) "1 link for Others" else "${o.links} links for Others") +
                (if (o.familyWide) " in the family" else "")
            val parts = listOfNotNull(head,
                o.linksSoonestEnd?.let { (if (o.links == 1) "" else "the first ") + CircleWords.ends(it, now).replaceFirstChar { c -> c.lowercaseChar() } },
                o.linksLastOpened?.let { "last opened ${CircleWords.ago(it, now)}" } ?: "not opened yet")
            out += Line("links", Tone.NOTE, parts.joinToString(" · "), "See all")
        }
        if (o.friendShares > 0) {
            val head = (if (o.friendShares == 1) "1 share with Friends" else "${o.friendShares} shares with Friends") +
                (if (o.familyWide) " in the family" else "")
            val who = if (o.friendsEveryone) "all friends" else CircleWords.audience(false, o.friendsTo).takeIf { o.friendsTo.isNotEmpty() }
            val parts = listOfNotNull(head, who?.let { "for $it" },
                o.friendsLastSeen?.let { "last seen ${CircleWords.ago(it, now)}" } ?: "not seen yet")
            out += Line("friends", Tone.NOTE, parts.joinToString(" · "), "See all")
        }
        out += Line("stop_all", Tone.ACT, if (o.familyWide) "Stop everything shared outside the family, for everyone, at once."
            else "Stop everything you share outside the family, at once.", "Stop all")
        return out
    }

    // ---------- 2. who's in your circles ----------

    fun peopleLines(p: People, isAdmin: Boolean, circles: Boolean): List<Line> {
        val out = mutableListOf<Line>()
        val parts = listOfNotNull(
            when (p.admins.size) { 0 -> null; 1 -> "${p.admins[0]} is the admin"; else -> "admins: ${p.admins.joinToString(", ")}" },
            p.adults.takeIf { it > 0 }?.let { if (it == 1) "1 adult" else "$it adults" },
            p.kids.takeIf { it > 0 }?.let { if (it == 1) "1 kid" else "$it kids" })
        out += Line("family", Tone.GOOD, (if (p.members == 1) "1 person in your family" else "${p.members} people in your family") +
            (if (parts.isEmpty()) "" else ": " + parts.joinToString(", ")) + ".", "See")
        if (circles && p.friends != null) out += Line("friends_count", Tone.GOOD, when (p.friends) {
            0 -> "No friends yet."
            1 -> "1 friend. Friends see only what you share with them, never your library."
            else -> "${p.friends} friends. Friends see only what you share with them, never your library."
        })
        // Photo frames (both builds): TVs or tablets that show the family's photos, by name.
        p.frames?.takeIf { it.isNotEmpty() }?.let { out += framesLine(it) }
        if (isAdmin && (p.pending ?: 0) > 0) out += Line("pending", Tone.ACT,
            if (p.pending == 1) "1 person is waiting for your OK to join." else "${p.pending} people are waiting for your OK to join.", "Review")
        if (isAdmin && (p.kidPhones ?: 0) > 0) out += Line("kid_phones", Tone.GOOD,
            if (p.kidPhones == 1) "1 kid's phone is signed in with a QR code. You can sign it out at any time."
            else "${p.kidPhones} kids' phones are signed in with a QR code. You can sign each one out at any time.", "Manage")
        return out
    }

    /** "2 photo frames: Grandma's TV, Papi's tablet. They show only what the family TV may show." */
    fun framesLine(names: List<String>): Line {
        val shown = if (names.size <= 3) names.joinToString(", ") else names.take(3).joinToString(", ") + " and ${names.size - 3} more"
        return Line("frames", Tone.GOOD, (if (names.size == 1) "1 photo frame" else "${names.size} photo frames") + ": $shown. " +
            "They show only what the family TV may show, and can't open anything else.", "See")
    }

    // ---------- 3. this phone ----------

    /** [firstQuestion]: "Back up this phone?" not answered yet (nothing is sent until then). */
    fun backupLines(auto: Boolean, firstQuestion: Boolean, folders: String, waiting: Int, wifiOnly: Boolean, mobilePhotos: Boolean): List<Line> {
        val out = mutableListOf<Line>()
        out += when {
            firstQuestion -> Line("backup", Tone.NOTE, "Backup waits for your answer: nothing leaves this phone until you choose.", "Choose")
            auto && folders == "No folder" -> Line("backup", Tone.NOTE, "Backup is on, but no folder is chosen: nothing is sent.", "Change")
            auto -> Line("backup", Tone.GOOD, "Backup is on: new photos from " +
                (if (folders == "All folders") "all folders" else folders) + " go only to your family server.", "Change")
            else -> Line("backup", Tone.NOTE, "Backup is off: nothing leaves this phone until you tap Back up now.", "Change")
        }
        out += if (waiting > 0) Line("waiting", Tone.NOTE,
            if (waiting == 1) "1 photo or video is waiting to be backed up." else "$waiting photos and videos are waiting to be backed up.")
        else Line("waiting", Tone.GOOD, "Everything chosen is on your family server.")
        out += Line("network", Tone.GOOD, when {
            !wifiOnly -> "Backup also uses mobile data."
            mobilePhotos -> "Videos wait for Wi-Fi; photos may use mobile data."
            else -> "Backup uses Wi-Fi only."
        })
        out += Line("delete", Tone.GOOD, "Nothing is ever deleted from this phone without your OK.")
        return out
    }

    // ---------- 4. how your server is reached ----------

    /**
     * How THIS phone reaches the server, one line per way it knows: from its addresses ([urls]) and the host
     * whose certificate it pins ("Home Wi-Fi only"). Kinds: home_wifi, tailscale, home_network, domain.
     */
    fun accessOf(url: String, pinnedHost: String?): String? {
        val host = runCatching { java.net.URI(url.trim()).host?.lowercase() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val ip = Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(host)
        return when {
            host.endsWith(".ts.net") -> "tailscale"
            ip && host.split('.').let { it[0].toInt() == 100 && it[1].toInt() in 64..127 } -> "tailscale"
            ip -> "home_wifi"
            host == pinnedHost -> "home_wifi"
            host == "localhost" || '.' !in host || LOCAL.any { host.endsWith(it) } -> "home_network"
            else -> "domain"
        }
    }

    private val LOCAL = listOf(".local", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".localdomain")

    fun accessKinds(urls: List<String>, pinnedHost: String?): List<String> =
        urls.filter { it.isNotBlank() }.mapNotNull { accessOf(it, pinnedHost) }.distinct()
            .sortedBy { listOf("home_wifi", "home_network", "tailscale", "domain").indexOf(it) }

    fun accessLine(kind: String, pinned: Boolean): Line = when (kind) {
        "home_wifi" -> Line("access", Tone.GOOD, "Home Wi-Fi only: only devices on your home Wi-Fi can reach your server." +
            if (pinned) " This phone trusts only your server's own certificate." else "")
        "home_network" -> Line("access", Tone.GOOD, "Home network: only devices at home can reach your server.")
        "tailscale" -> Line("access", Tone.GOOD, "Tailscale: only your own devices, signed in to your private network, can reach your server.")
        else -> Line("access", Tone.GOOD, "Your own internet address: reachable from anywhere, always encrypted, " +
            "and only people signed in to your family server see your library.")
    }

    /** Circles only: can links for people outside the family be made at all? */
    fun outsideLinksLine(possible: Boolean): Line =
        if (possible) Line("outside_links", Tone.NOTE, "Links for people outside the family are possible, because your server has its own internet address.")
        else Line("outside_links", Tone.GOOD, "Links for people outside the family can't be made: your server isn't on the internet.")

    // ---------- 5. sign-in ----------

    /** [method]: passkey | password | qr | "" (signed in before BipPic noted how). */
    fun signInLine(method: String, name: String): Line = when (method) {
        "passkey" -> Line("sign_in", Tone.GOOD, "You signed in with a passkey: no password to guess or steal.")
        "password" -> Line("sign_in", Tone.NOTE, "You signed in with a password. A passkey is safer, if your family server offers one.")
        "qr" -> Line("sign_in", Tone.GOOD, "This phone was signed in with a QR code from a parent. No password at all.")
        else -> Line("sign_in", Tone.GOOD, if (name.isBlank()) "This phone is signed in." else "This phone is signed in as $name.")
    }

    val keyLine = Line("key", Tone.GOOD, "This phone has its own key, kept locked by Android. Signing out removes it from the phone.")

    /** The weekly family digest is made where the photos are, and goes nowhere else. */
    val digestLine = Line("digest", Tone.GOOD, "Your weekly digest is made on your own server.")

    /** The web viewer (/web on the family server): browsers signed in as this person, with "Sign out all". */
    fun webLine(browsers: Int): Line = when {
        browsers <= 0 -> Line("web", Tone.GOOD, "Web viewer: no browser is signed in as you.")
        browsers == 1 -> Line("web", Tone.NOTE, "Web viewer: 1 browser signed in", "See it")
        else -> Line("web", Tone.NOTE, "Web viewer: $browsers browsers signed in", "See them")
    }

    val askAParent =Line("ask_parent", Tone.GOOD, "Want to share with someone outside the family? Ask a parent.")
}
