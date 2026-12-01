package app.bippic.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** Pure checks of what backup may send: folders, defaults, videos, start date, mobile data. */
class BackupRulesTest {
    private val camera = BackupRules.Folder("1", "Camera", "DCIM/Camera/", 100, 90)
    private val shots = BackupRules.Folder("2", "Screenshots", "Pictures/Screenshots/", 50, 50)
    private val whatsapp = BackupRules.Folder("3", "WhatsApp Images", "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/", 400, 0)

    @Test fun cameraIsFoundByPathOrName() {
        assertTrue(BackupRules.isCamera("Appareil photo", "DCIM/Camera/"))
        assertTrue(BackupRules.isCamera("Camera", null))
        assertTrue(BackupRules.isCamera(null, "/dcim/camera"))
        assertFalse(BackupRules.isCamera("Screenshots", "DCIM/Screenshots/"))
        assertFalse(BackupRules.isCamera(null, null))
    }

    @Test fun newPeopleGetTheCameraOnly() {
        val rules = BackupRules.Rules(folders = BackupRules.defaultFolders(existingUser = false))
        assertTrue(BackupRules.eligible(rules, camera.id, camera.name, camera.relPath, false, 1))
        assertFalse(BackupRules.eligible(rules, shots.id, shots.name, shots.relPath, false, 1))
        assertFalse(BackupRules.eligible(rules, whatsapp.id, whatsapp.name, whatsapp.relPath, false, 1))
    }

    @Test fun earlierUsersKeepEveryFolder() {
        assertTrue(BackupRules.isExistingUser(hadBackupSettings = false, backedUpCount = 3))
        assertTrue(BackupRules.isExistingUser(hadBackupSettings = true, backedUpCount = 0))
        assertFalse(BackupRules.isExistingUser(hadBackupSettings = false, backedUpCount = 0))
        assertNull(BackupRules.defaultFolders(existingUser = true))
        val rules = BackupRules.Rules(folders = null)
        assertTrue(BackupRules.eligible(rules, whatsapp.id, whatsapp.name, whatsapp.relPath, false, 1))
        assertTrue(BackupRules.eligible(rules, null, null, null, false, 1))   // folder unknown: today's behaviour
    }

    @Test fun preselectShowsTodaysBehaviour() {
        val all = listOf(camera, shots, whatsapp)
        assertEquals(setOf("1", "2", "3"), BackupRules.preselect(all, null))
        assertEquals(setOf("1"), BackupRules.preselect(all, setOf(BackupRules.CAMERA)))
        assertEquals(setOf("2"), BackupRules.preselect(all, setOf("2")))
    }

    @Test fun onlyChosenFolders() {
        val rules = BackupRules.Rules(folders = setOf("3"))
        assertTrue(BackupRules.eligible(rules, "3", whatsapp.name, whatsapp.relPath, false, 1))
        assertFalse(BackupRules.eligible(rules, "1", camera.name, camera.relPath, false, 1))
        assertFalse(BackupRules.eligible(rules, null, null, null, false, 1))   // folder unknown: not sent
    }

    @Test fun videosCanBeLeftOut() {
        val rules = BackupRules.Rules(folders = null, videos = false)
        assertFalse(BackupRules.eligible(rules, "1", "Camera", null, true, 1))
        assertTrue(BackupRules.eligible(rules, "1", "Camera", null, false, 1))
    }

    @Test fun startDateSkipsOlderItems() {
        val rules = BackupRules.Rules(folders = null, since = 1_000)
        assertFalse(BackupRules.eligible(rules, "1", "Camera", null, false, 999))
        assertTrue(BackupRules.eligible(rules, "1", "Camera", null, false, 1_000))
        assertTrue(BackupRules.eligible(rules.copy(since = 0), "1", "Camera", null, false, 1))
    }

    @Test fun startOfDayIsLocalMidnight() {
        val zone = ZoneId.of("Europe/Paris")
        val noon = java.time.ZonedDateTime.of(2026, 11, 30, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val midnight = java.time.ZonedDateTime.of(2026, 11, 30, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals(midnight, BackupRules.startOfDay(noon, zone))
    }

    @Test fun mobileDataPhotosOnly() {
        val wifiOnly = BackupRules.Rules(wifiOnly = true, mobilePhotos = false)
        assertFalse(BackupRules.sendOnMetered(wifiOnly, isVideo = false))
        val photosOnMobile = wifiOnly.copy(mobilePhotos = true)
        assertTrue(BackupRules.sendOnMetered(photosOnMobile, isVideo = false))
        assertFalse(BackupRules.sendOnMetered(photosOnMobile, isVideo = true))
        assertTrue(BackupRules.sendOnMetered(BackupRules.Rules(wifiOnly = false), isVideo = true))
    }

    @Test fun summary() {
        val all = listOf(camera, shots, whatsapp)
        assertEquals("All folders", BackupRules.summary(all, null))
        assertEquals("Camera", BackupRules.summary(all, setOf(BackupRules.CAMERA)))
        assertEquals("Camera", BackupRules.summary(emptyList(), setOf(BackupRules.CAMERA)))
        assertEquals("Camera and 1 more", BackupRules.summary(all, setOf(BackupRules.CAMERA, "3")))
        assertEquals("No folder", BackupRules.summary(all, emptySet()))
    }

    @Test fun firstBackupQuestionOnlyOnTheFirstSignIn() {
        assertTrue(BackupRules.askFirstChoice(alreadyDecided = false, hadBackupSettings = false))   // brand-new phone
        assertFalse(BackupRules.askFirstChoice(alreadyDecided = false, hadBackupSettings = true))   // update / signed in before
        assertFalse(BackupRules.askFirstChoice(alreadyDecided = true, hadBackupSettings = false))   // signing in again later
        // Nothing goes by itself until it is answered; then the person's own choice.
        assertFalse(BackupRules.autoNow(auto = true, firstChoicePending = true))
        assertTrue(BackupRules.autoNow(auto = true, firstChoicePending = false))
        assertFalse(BackupRules.autoNow(auto = false, firstChoicePending = false))
    }
}
