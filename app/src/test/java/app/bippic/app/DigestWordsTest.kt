package app.bippic.app

import app.bippic.app.DigestWords.Digest
import app.bippic.app.DigestWords.Hearts
import app.bippic.app.DigestWords.Page
import app.bippic.app.DigestWords.Person
import app.bippic.app.DigestWords.Photo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The words of the weekly family digest: the headline, the numbers, kids' version, the Sunday note. */
class DigestWordsTest {
    private fun photo(id: String, years: Int = 0, why: List<String> = emptyList()) = Photo(id, 1_800_000_000_000, "Lyon", 1.5f, "Bo", why, years)

    private val week = Digest("week", kid = false, from = 0, to = 7 * 86_400_000L, empty = false, cover = "a",
        highlights = listOf(photo("a"), photo("b")), memories = listOf(photo("m", years = 2)), photos = 43, videos = 0, people = 4,
        by = listOf(Person("Bo", 20), Person("Di", 12), Person("Ana", 10), Person("Cy", 1)),
        hearts = Hearts(2, 1, listOf("Grandma's TV")), joinedMembers = emptyList(), joinedFrames = emptyList(), message = null)
    private val kid = week.copy(kid = true, photos = null, videos = null, people = null, by = null, hearts = null)
    private val quiet = week.copy(empty = true, highlights = emptyList(), photos = 0, people = 0, by = emptyList(),
        hearts = Hearts(0, 0, emptyList()), message = null)

    @Test fun headlineSaysHowManyAndFromHowManyOfYou() {
        assertEquals("43 new photos from 4 of you", DigestWords.headline(week))
        assertEquals("1 new photo from Bo", DigestWords.headline(week.copy(photos = 1, people = 1, by = listOf(Person("Bo", 1)))))
        assertEquals("43 new photos and 2 videos from 4 of you", DigestWords.headline(week.copy(videos = 2)))
        assertEquals("3 new videos from 4 of you", DigestWords.headline(week.copy(photos = 0, videos = 3)))
    }

    @Test fun kidsGetNoNumbers() {
        val h = DigestWords.headline(kid)
        assertEquals("The best family photos of the week", h)
        assertFalse(h.any { it.isDigit() })
        assertEquals(emptyList<String>(), DigestWords.whoLines(kid))
        assertNull(DigestWords.heartsLine(kid.hearts))
        assertEquals(listOf(Page.HIGHLIGHTS, Page.MEMORIES), DigestWords.pages(kid))
        val (_, text) = DigestWords.notification(kid)!!
        assertFalse(text.any { it.isDigit() })
        // A frame added this week is for adults only; a new member is said to kids too.
        val joined = kid.copy(joinedMembers = listOf("Lina"), joinedFrames = listOf("Grandma's TV"))
        assertEquals(listOf("Lina joined the family. Welcome!"), DigestWords.joinedLines(joined))
        assertEquals(listOf(Page.HIGHLIGHTS, Page.NUMBERS, Page.MEMORIES), DigestWords.pages(joined))
    }

    @Test fun anEmptyWeekIsFriendly() {
        assertEquals(DigestWords.QUIET_WITH_MEMORIES, DigestWords.headline(quiet))
        assertEquals(DigestWords.QUIET, DigestWords.headline(quiet.copy(memories = emptyList())))
        assertEquals("From the server", DigestWords.headline(quiet.copy(message = "From the server")))
        assertNull(DigestWords.notification(quiet))                  // nothing new: no note
        assertEquals(listOf(Page.HIGHLIGHTS, Page.MEMORIES), DigestWords.pages(quiet))
    }

    @Test fun whoAddedHeartsAndJoined() {
        assertEquals("Bo added 20 photos and videos", DigestWords.whoLines(week)[0])
        assertEquals("Cy added 1 photo or video", DigestWords.whoLines(week)[3])
        assertEquals("Grandma's TV loved 2 photos this week, 1 of them yours.", DigestWords.heartsLine(week.hearts))
        assertEquals("Your photo frames loved 1 photo this week, and it's yours.", DigestWords.heartsLine(Hearts(1, 1, listOf("A", "B"))))
        assertEquals("Grandma's TV loved 3 photos this week.", DigestWords.heartsLine(Hearts(3, 0, listOf("Grandma's TV"))))
        assertNull(DigestWords.heartsLine(Hearts(0, 0, emptyList())))
        val joined = week.copy(joinedMembers = listOf("Lina", "Sam", "Noa"), joinedFrames = listOf("Grandma's TV"))
        assertEquals(listOf("Lina, Sam and Noa joined the family. Welcome!", "Grandma's TV now shows the family's photos."),
            DigestWords.joinedLines(joined))
        assertEquals(listOf(Page.HIGHLIGHTS, Page.NUMBERS, Page.MEMORIES), DigestWords.pages(week))
    }

    @Test fun memoriesAndWhy() {
        assertEquals("2 years ago · Lyon", DigestWords.memoryLabel(photo("m", years = 2)))
        assertEquals("A year ago", DigestWords.memoryLabel(photo("m", years = 1).copy(city = null)))
        assertEquals("A favourite · Loved on a photo frame", DigestWords.whyLine(listOf("favorite", "loved")))
        assertEquals("Family faces", DigestWords.whyLine(listOf("people")))
        assertNull(DigestWords.whyLine(emptyList()))
    }

    @Test fun theSundayNote() {
        val (title, text) = DigestWords.notification(week)!!
        assertEquals("This week in our family", title)
        assertEquals("43 new photos from 4 of you, and memories from past years.", text)
        assertEquals("43 new photos from 4 of you.", DigestWords.notification(week.copy(memories = emptyList()))!!.second)
        val now = 1_800_000_000_000L
        val day = 86_400_000L
        assertTrue(DigestWords.timeToAsk(true, 7, 18, now, 0))
        assertTrue(DigestWords.timeToAsk(true, 7, 22, now, now - 7 * day))
        assertFalse(DigestWords.timeToAsk(true, 7, 17, now, 0))         // not before Sunday evening
        assertFalse(DigestWords.timeToAsk(true, 7, 23, now, 0))         // not late at night
        assertFalse(DigestWords.timeToAsk(true, 1, 19, now, 0))         // not on Monday
        assertFalse(DigestWords.timeToAsk(false, 7, 19, now, 0))        // turned off in Settings
        assertFalse(DigestWords.timeToAsk(true, 7, 19, now, now - 2 * 3_600_000))   // this week's already noted
        assertTrue(DigestWords.defaultOn(kid = false))
        assertFalse(DigestWords.defaultOn(kid = true))
    }

    @Test fun privacyCheckMentionsTheDigest() {
        assertEquals("Your weekly digest is made on your own server.", PrivacyWords.digestLine.text)
        assertEquals(PrivacyWords.Tone.GOOD, PrivacyWords.digestLine.tone)
    }
}
