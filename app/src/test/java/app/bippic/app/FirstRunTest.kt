package app.bippic.app

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The first-use tour shows once, on a fresh start only. */
class FirstRunTest {
    @Test fun freshStartShowsTheTour() {
        assertTrue(FirstRun.shouldShow(seen = false, alreadySetUp = false, openedByLink = false))
    }

    @Test fun neverAgainOnceSeen() {
        assertFalse(FirstRun.shouldShow(seen = true, alreadySetUp = false, openedByLink = false))
    }

    @Test fun notForSomeoneAlreadyUsingBipPic() {
        assertFalse(FirstRun.shouldShow(seen = false, alreadySetUp = true, openedByLink = false))
    }

    @Test fun anInviteLinkGoesFirst() {
        assertFalse(FirstRun.shouldShow(seen = false, alreadySetUp = false, openedByLink = true))
    }
}
