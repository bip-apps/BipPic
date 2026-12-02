package app.bippic.app

import app.bippic.app.PrivacyWords.Outside
import app.bippic.app.PrivacyWords.People
import app.bippic.app.PrivacyWords.Tone
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The plain words of the Privacy check: the summary badge and each line. */
class PrivacyWordsTest {
    private val now = 1_800_000_000L
    private val nothing = Outside(false, 0, null, null, 0, false, emptyList(), null, null)

    @Test fun nothingSharedIsAllPrivate() {
        val s = PrivacyWords.summary(nothing, kid = false)
        assertEquals(Tone.GOOD, s.tone)
        assertEquals("All private", s.title)
        assertEquals("Nothing of yours is shared outside the family.", s.text)
        assertEquals("Nothing of the family's is shared outside the family.",
            PrivacyWords.summary(nothing.copy(familyWide = true), kid = false).text)
        assertEquals(listOf("outside"), PrivacyWords.outsideLines(nothing, now).map { it.key })
    }

    @Test fun withoutCirclesItNeverClaimsMore() {
        val s = PrivacyWords.summary(null, kid = false)
        assertEquals(Tone.GOOD, s.tone)
        assertEquals("BipPic shares your photos only inside your family.", s.text)
    }

    @Test fun sharedThingsTurnTheBadgeAmber() {
        val o = nothing.copy(links = 2, friendShares = 1)
        val s = PrivacyWords.summary(o, kid = false)
        assertEquals(Tone.NOTE, s.tone)
        assertEquals("3 things shared outside the family", s.title)
        assertEquals("1 thing shared outside the family", PrivacyWords.summary(nothing.copy(links = 1), false).title)
    }

    @Test fun kidsSeeTheSimpleAnswer() {
        val s = PrivacyWords.summary(nothing.copy(links = 4), kid = true)
        assertEquals(Tone.GOOD, s.tone)
        assertEquals("Only your family can see your photos.", s.text)
    }

    @Test fun outsideLinesSayHowManyWhenAndWho() {
        val o = nothing.copy(links = 2, linksSoonestEnd = now + 6 * 86400 + 5, linksLastOpened = now - 30 * 3600,
            friendShares = 1, friendsTo = listOf("Al", "Bea"))
        val lines = PrivacyWords.outsideLines(o, now)
        assertEquals(listOf("links", "friends", "stop_all"), lines.map { it.key })
        assertEquals("2 links for Others · the first ends in 6 days · last opened yesterday", lines[0].text)
        assertEquals("See all", lines[0].action)
        assertEquals("1 share with Friends · for Al and Bea · not seen yet", lines[1].text)
        assertEquals("Stop all", lines[2].action)
        val one = PrivacyWords.outsideLines(nothing.copy(links = 1, linksSoonestEnd = now + 30 * 3600), now)[0]
        assertEquals("1 link for Others · ends tomorrow · not opened yet", one.text)
        val all = PrivacyWords.outsideLines(nothing.copy(friendShares = 2, friendsEveryone = true, friendsLastSeen = now - 120,
            familyWide = true), now)
        assertEquals("2 shares with Friends in the family · for all friends · last seen 2 min ago", all[0].text)
        assertTrue(all.last().text.contains("for everyone"))
    }

    @Test fun peopleLines() {
        val p = People(5, listOf("Ana"), 3, 1, 2, 1, 2)
        val admin = PrivacyWords.peopleLines(p, isAdmin = true, circles = true)
        assertEquals(listOf("family", "friends_count", "pending", "kid_phones"), admin.map { it.key })
        assertEquals("5 people in your family: Ana is the admin, 3 adults, 1 kid.", admin[0].text)
        assertEquals("Review", admin[2].action)
        assertEquals("1 person is waiting for your OK to join.", admin[2].text)
        assertEquals(Tone.ACT, admin[2].tone)
        // An adult isn't told about requests or kids' phones; no circles: no friends line.
        assertEquals(listOf("family"), PrivacyWords.peopleLines(p.copy(friends = null, pending = null, kidPhones = null),
            isAdmin = false, circles = false).map { it.key })
        assertFalse(PrivacyWords.peopleLines(p.copy(pending = 0), true, true).any { it.key == "pending" })
    }

    @Test fun backupLines() {
        val on = PrivacyWords.backupLines(auto = true, firstQuestion = false, folders = "Camera", waiting = 0, wifiOnly = true, mobilePhotos = false)
        assertEquals("Backup is on: new photos from Camera go only to your family server.", on[0].text)
        assertEquals("Everything chosen is on your family server.", on[1].text)
        assertEquals("Backup uses Wi-Fi only.", on[2].text)
        assertEquals("Nothing is ever deleted from this phone without your OK.", on[3].text)
        val off = PrivacyWords.backupLines(false, false, "All folders", 12, false, false)
        assertEquals(Tone.NOTE, off[0].tone)
        assertEquals("12 photos and videos are waiting to be backed up.", off[1].text)
        assertEquals("Backup also uses mobile data.", off[2].text)
        assertEquals("Backup is on: new photos from all folders go only to your family server.",
            PrivacyWords.backupLines(true, false, "All folders", 0, true, false)[0].text)
        assertEquals("Choose", PrivacyWords.backupLines(true, true, "Camera", 0, true, false)[0].action)
        assertEquals(Tone.NOTE, PrivacyWords.backupLines(true, false, "No folder", 0, true, false)[0].tone)
    }

    @Test fun howTheServerIsReached() {
        assertEquals("home_wifi", PrivacyWords.accessOf("https://192.168.1.20:8443", null))
        assertEquals("tailscale", PrivacyWords.accessOf("https://box.tail1234.ts.net:8448", null))
        assertEquals("tailscale", PrivacyWords.accessOf("https://100.101.102.103", null))
        assertEquals("home_network", PrivacyWords.accessOf("https://nas.local", null))
        assertEquals("domain", PrivacyWords.accessOf("https://photos.example.org", null))
        assertEquals("home_wifi", PrivacyWords.accessOf("https://photos.example.org", "photos.example.org"))
        assertNull(PrivacyWords.accessOf("", null))
        assertEquals(listOf("tailscale", "domain"),
            PrivacyWords.accessKinds(listOf("https://a.example.org", "https://b.example.org", "https://box.x.ts.net", ""), null))
        assertTrue(PrivacyWords.accessLine("home_wifi", pinned = true).text.startsWith("Home Wi-Fi only: only devices on your home Wi-Fi"))
        assertTrue(PrivacyWords.accessLine("home_wifi", pinned = true).text.contains("own certificate"))
        assertFalse(PrivacyWords.accessLine("home_wifi", pinned = false).text.contains("certificate"))
        assertEquals(Tone.GOOD, PrivacyWords.outsideLinksLine(false).tone)
        assertEquals(Tone.NOTE, PrivacyWords.outsideLinksLine(true).tone)
    }

    @Test fun signIn() {
        assertTrue(PrivacyWords.signInLine("passkey", "Bo").text.contains("passkey"))
        assertEquals(Tone.NOTE, PrivacyWords.signInLine("password", "Bo").tone)
        assertTrue(PrivacyWords.signInLine("qr", "Sam").text.contains("QR code"))
        assertEquals("This phone is signed in as Bo.", PrivacyWords.signInLine("", "Bo").text)
    }

    @Test fun noJargon() {
        val words = listOf("API", "token", "TLS", "SHA", "fingerprint", "HTTP", "endpoint", "Immich")
        val all = PrivacyWords.outsideLines(nothing.copy(links = 1, friendShares = 1), now) +
            PrivacyWords.peopleLines(People(2, listOf("Ana"), 1, 0, 0, 0, 0), true, true) +
            PrivacyWords.backupLines(true, false, "Camera", 1, true, true) +
            listOf("home_wifi", "tailscale", "home_network", "domain").map { PrivacyWords.accessLine(it, true) } +
            listOf(PrivacyWords.outsideLinksLine(true), PrivacyWords.outsideLinksLine(false), PrivacyWords.keyLine, PrivacyWords.askAParent) +
            listOf("passkey", "password", "qr", "").map { PrivacyWords.signInLine(it, "Bo") }
        all.forEach { l -> words.forEach { w -> assertFalse(l.text.contains(w), "\"$w\" in: ${l.text}") } }
    }
}
