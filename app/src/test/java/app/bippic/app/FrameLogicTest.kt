package app.bippic.app

import app.bippic.app.FrameLogic.Photo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The photo frame's rules: night hours, the order it plays in, offline, its QR code and the family's words. */
class FrameLogicTest {
    private fun p(id: String, memory: Boolean = false) = Photo(id, 0, null, memory)

    @Test fun nightAcrossMidnight() {
        val (from, to) = 22 * 60 to 7 * 60
        assertTrue(FrameLogic.isNight(22 * 60, from, to))
        assertTrue(FrameLogic.isNight(23 * 60 + 59, from, to))
        assertTrue(FrameLogic.isNight(0, from, to))
        assertTrue(FrameLogic.isNight(6 * 60 + 59, from, to))
        assertFalse(FrameLogic.isNight(7 * 60, from, to))
        assertFalse(FrameLogic.isNight(12 * 60, from, to))
        assertFalse(FrameLogic.isNight(21 * 60 + 59, from, to))
    }

    @Test fun nightWithinOneDayAndNoNight() {
        assertTrue(FrameLogic.isNight(13 * 60, 12 * 60, 14 * 60))
        assertFalse(FrameLogic.isNight(14 * 60, 12 * 60, 14 * 60))
        assertFalse(FrameLogic.isNight(3 * 60, null, null))
        assertFalse(FrameLogic.isNight(3 * 60, 60, 60))
        assertEquals("No night hours: always on", FrameLogic.nightLabel(null, null))
        assertEquals("Sleeps 22:00 – 07:00", FrameLogic.nightLabel(1320, 420))
    }

    @Test fun wakesUpInTheMorning() {
        assertEquals(9 * 60, FrameLogic.minutesToMorning(22 * 60, 22 * 60, 7 * 60))
        assertEquals(60, FrameLogic.minutesToMorning(6 * 60, 22 * 60, 7 * 60))
        assertEquals(0, FrameLogic.minutesToMorning(12 * 60, 22 * 60, 7 * 60))
    }

    @Test fun newestFirstThenMemoriesMixedIn() {
        val recent = (1..7).map { p("r$it") }
        val memories = (1..4).map { p("m$it", memory = true) }
        assertEquals(listOf("r1", "r2", "r3", "m1", "r4", "r5", "r6", "m2", "r7", "m3", "m4"),
            FrameLogic.order(recent, memories).map { it.id })
    }

    @Test fun orderWithOnlyOneKindAndNoRepeats() {
        assertEquals(listOf("m1", "m2"), FrameLogic.order(emptyList(), listOf(p("m1", true), p("m2", true))).map { it.id })
        assertEquals(listOf("r1", "r2"), FrameLogic.order(listOf(p("r1"), p("r2")), emptyList()).map { it.id })
        // A photo both new and a memory plays once.
        assertEquals(listOf("a", "b", "c", "d"),
            FrameLogic.order(listOf(p("a"), p("b"), p("c")), listOf(p("a", true), p("d", true))).map { it.id })
        assertEquals(emptyList<Photo>(), FrameLogic.order(emptyList(), emptyList()))
    }

    @Test fun offlineShowsOnlyWhatIsKept() {
        val order = listOf(p("a"), p("b"), p("c"))
        assertEquals(listOf("a", "c"), FrameLogic.playable(order, setOf("a", "c"), online = false).map { it.id })
        assertEquals(order, FrameLogic.playable(order, emptySet(), online = true))
        assertEquals(setOf("a", "b"), FrameLogic.keep(order, 2))
        assertEquals(emptySet<String>(), FrameLogic.keep(order, 0))
    }

    @Test fun caption() {
        assertEquals("Lyon · 14 July 2026", FrameLogic.caption("Lyon", "14 July 2026"))
        assertEquals("14 July 2026", FrameLogic.caption(null, "14 July 2026"))
        assertEquals("14 July 2026", FrameLogic.caption("null", "14 July 2026"))
    }

    @Test fun theFramesQrCode() {
        val l = FrameLogic.parseLink("bippic://frame?s=https%3A%2F%2Fphotos.example.org&c=ABCDE23456")!!
        assertEquals("https://photos.example.org", l.base)
        assertEquals("ABCDE23456", l.code)
        assertNull(l.fingerprint)
        val fp = "ab".repeat(32)
        assertEquals(fp, FrameLogic.parseLink("bippic://frame?s=https%3A%2F%2F192.168.1.20%3A8443&c=ABCDE23456&fp=$fp")!!.fingerprint)
        assertNull(FrameLogic.parseLink("bippic://frame?s=http%3A%2F%2Fphotos.example.org&c=ABCDE23456"))   // never http
        assertNull(FrameLogic.parseLink("bippic://frame?s=https%3A%2F%2Fphotos.example.org&c=no"))
        assertNull(FrameLogic.parseLink("bippic://frame?s=https%3A%2F%2Fphotos.example.org&c=ABCDE23456&fp=zz"))   // a wrong pin
        assertNull(FrameLogic.parseLink("bippic://join?s=https%3A%2F%2Fphotos.example.org&c=ABCDE23456"))
        assertNull(FrameLogic.parseLink("https://photos.example.org/join/abc"))
    }

    @Test fun familyMembersWords() {
        assertEquals("Family photos", FrameLogic.shows(true, emptyList()))
        assertEquals("Family photos and Summer", FrameLogic.shows(true, listOf("Summer")))
        assertEquals("Summer, Paris and Noël", FrameLogic.shows(false, listOf("Summer", "Paris", "Noël")))
        assertEquals("Not linked yet", FrameLogic.seen(false, null, 1000))
        assertEquals("On now", FrameLogic.seen(true, 1000, 1300))
        assertEquals("Seen 2 hours ago", FrameLogic.seen(true, 1000, 1000 + 7200))
        assertEquals("Grandma's TV loved 1 of your photos", FrameLogic.heartsLine(listOf("Grandma's TV"), 1))
        assertEquals("Grandma's TV and Papi's tablet loved 3 of your photos",
            FrameLogic.heartsLine(listOf("Grandma's TV", "Papi's tablet", "Grandma's TV"), 3))
        assertNull(FrameLogic.heartsLine(listOf("Grandma's TV"), 0))
    }
}
