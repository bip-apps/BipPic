package app.bippic.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The plain words of "Who can see this?" and of "Shared outside the family". */
class CircleWordsTest {
    private val now = 1_800_000_000L

    @Test fun pinIsOptionalOrFourToEightDigits() {
        assertTrue(CircleWords.pinOk(""))
        assertTrue(CircleWords.pinOk("1234"))
        assertTrue(CircleWords.pinOk("12345678"))
        assertFalse(CircleWords.pinOk("123"))
        assertFalse(CircleWords.pinOk("123456789"))
        assertFalse(CircleWords.pinOk("12a4"))
    }

    @Test fun expiryChoices() {
        assertEquals("1 day", CircleWords.days(1))
        assertEquals("30 days", CircleWords.days(30))
    }

    @Test fun howOftenItWasOpened() {
        assertEquals("Not opened yet", CircleWords.opened(0, null, now))
        assertEquals("Opened once, 2 hours ago", CircleWords.opened(1, now - 2 * 3600, now))
        assertEquals("Opened 3 times, last 5 min ago", CircleWords.opened(3, now - 300, now))
        assertEquals("Opened 2 times, last yesterday", CircleWords.opened(2, now - 30 * 3600, now))
    }

    @Test fun whenItEnds() {
        assertEquals("Ends in 6 days", CircleWords.ends(now + 6 * 86400 + 10, now))
        assertEquals("Ends tomorrow", CircleWords.ends(now + 30 * 3600, now))
        assertEquals("Ends in 3 hours", CircleWords.ends(now + 3 * 3600 + 5, now))
        assertEquals("Ends in a few minutes", CircleWords.ends(now + 120, now))
    }

    @Test fun statusLines() {
        assertEquals("Not opened yet · Ends in 7 days · 3 of 3 views left",
            CircleWords.status("active", 0, 3, null, now + 7 * 86400, now))
        assertEquals("Stopped: too many wrong PINs", CircleWords.status("locked", 0, null, null, now, now))
        assertTrue(CircleWords.status("expired", 4, null, now - 60, now, now).startsWith("Expired · Opened 4 times"))
    }

    @Test fun everyCircleHasWords() {
        listOf("family", "friends", "others").forEach { assertTrue(CircleWords.fallbackSummary[it].orEmpty().isNotBlank()) }
    }

    @Test fun friendsWords() {
        assertEquals("Never", CircleWords.expiry(null))
        assertEquals("7 days", CircleWords.expiry(7))
        assertEquals("All friends", CircleWords.audience(true, listOf("Al")))
        assertEquals("Al and Bea", CircleWords.audience(false, listOf("Al", "Bea")))
        assertEquals("Al, Bea and 2 more", CircleWords.audience(false, listOf("Al", "Bea", "Cy", "Di")))
        assertEquals("Not seen yet", CircleWords.seenBy(emptyList()))
        assertEquals("Seen by Al, Bea and Cy", CircleWords.seenBy(listOf("Al", "Bea", "Cy")))
    }

    @Test fun friendsCaptionIsDateAndTownOnly() {
        assertEquals("6 May 2024 · Lyon, France", CircleWords.caption("2024-05-06", "Lyon, France"))
        assertEquals("6 May 2024", CircleWords.caption("2024-05-06", null))
        assertEquals("Lyon, France", CircleWords.caption(null, "Lyon, France"))
        assertEquals("", CircleWords.caption(null, " "))
    }

    @Test fun friendsStatusLine() {
        assertEquals("Seen by Al · 2 likes · 1 comment · Ends in 6 days",
            CircleWords.friendsStatus("active", listOf("Al"), 2, 1, now + 6 * 86400 + 5, now))
        assertEquals("Not seen yet", CircleWords.friendsStatus("active", emptyList(), 0, 0, null, now))
        assertEquals("Stopped · Seen by Al", CircleWords.friendsStatus("stopped", listOf("Al"), 0, 0, null, now))
    }
}
