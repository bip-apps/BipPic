package app.bippic.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackupDisplayTest {
    private fun status(running: Boolean = false, pending: Int = 0, error: String? = null,
                       auto: Boolean = true, choice: Boolean = false, connected: Boolean = true,
                       waiting: Int? = 0, wifi: Boolean = false, charging: Boolean = false) =
        BackupDisplay.describe(running, pending, error, auto, choice, connected, waiting, wifi, charging)

    @Test fun `zero or unknown queue does not claim a verified backup`() {
        assertEquals("Queue not checked", status(waiting = null).label)
        assertEquals(BackupDisplay.Kind.NEUTRAL, status().kind)
        assertEquals("No items queued", status().label)
    }

    @Test fun `off and first choice are explicit`() {
        assertEquals("Automatic backup off", status(auto = false, connected = false).label)
        assertEquals("Choose backup settings", status(choice = true).label)
    }

    @Test fun `manual work and errors precede queue labels`() {
        assertEquals("Backing up · 3 left", status(running = true, auto = false, pending = 3).label)
        assertEquals("Backup needs attention", status(error = "failed", waiting = 3).label)
        assertEquals("Server unavailable", status(connected = false).label)
    }

    @Test fun `network charging and pending states are separate`() {
        assertEquals("Waiting for Wi-Fi", status(waiting = 4, wifi = true).label)
        assertEquals("Waiting for charging", status(waiting = 4, charging = true).label)
        assertEquals("4 to back up", status(waiting = 4).label)
    }
}
