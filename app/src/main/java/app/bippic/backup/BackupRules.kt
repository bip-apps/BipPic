package app.bippic.backup

/**
 * Which photos and videos of this phone backup may send, in plain rules (no Android here, so
 * they are tested on the computer). Nothing in these rules ever deletes anything: they only
 * decide what is sent next.
 */
object BackupRules {

    /** Stands for "any camera folder" in the chosen set: what a new person starts with. */
    const val CAMERA = "camera"

    /** One folder of the phone's gallery (an Android "bucket"), with what is already safe. */
    data class Folder(val id: String, val name: String, val relPath: String?, val count: Int, val backedUp: Int) {
        val isCamera: Boolean get() = isCamera(name, relPath)
    }

    /**
     * The person's backup choices.
     * [folders] null means "every folder" (how BipPic worked before folders could be chosen).
     * [since] 0 means "older photos too"; otherwise only items taken at or after it are sent.
     */
    data class Rules(
        val auto: Boolean = true,
        val folders: Set<String>? = setOf(CAMERA),
        val videos: Boolean = true,
        val since: Long = 0L,
        val wifiOnly: Boolean = true,
        val mobilePhotos: Boolean = false,
    )

    /** The phone's own camera folder: DCIM/Camera, or a folder simply called "Camera". */
    fun isCamera(name: String?, relPath: String?): Boolean {
        val path = relPath?.trim()?.trim('/')
        return path.equals("DCIM/Camera", ignoreCase = true) || name?.trim().equals("Camera", ignoreCase = true)
    }

    /** Is this folder chosen? An item whose folder is unknown is only sent when every folder is chosen. */
    fun includes(folders: Set<String>?, id: String?, name: String?, relPath: String?): Boolean = when {
        folders == null -> true
        id == null -> false
        id in folders -> true
        else -> CAMERA in folders && isCamera(name, relPath)
    }

    /** May this item be backed up under [rules] (folder, videos, start date)? */
    fun eligible(rules: Rules, folderId: String?, folderName: String?, relPath: String?, isVideo: Boolean, taken: Long): Boolean =
        includes(rules.folders, folderId, folderName, relPath) &&
            (rules.videos || !isVideo) &&
            (rules.since <= 0L || taken >= rules.since)

    /**
     * On a network that counts data (mobile data): with "Only on Wi-Fi" and "Use mobile data for
     * photos" on, photos go now and videos wait for Wi-Fi. Without "Only on Wi-Fi", everything goes.
     */
    fun sendOnMetered(rules: Rules, isVideo: Boolean): Boolean = !rules.wifiOnly || (rules.mobilePhotos && !isVideo)

    /** The folders ticked for someone who never chose: new people get the camera only. */
    fun defaultFolders(existingUser: Boolean): Set<String>? = if (existingUser) null else setOf(CAMERA)

    /** Someone who used backup before this version: anything already backed up, or saved backup settings. */
    fun isExistingUser(hadBackupSettings: Boolean, backedUpCount: Int): Boolean = hadBackupSettings || backedUpCount > 0

    /**
     * Ask "Back up this phone?" after this sign-in? Only the very first one on this phone (owner,
     * 2026-11-30: the person chooses): never asked before, and no backup settings or backup run yet.
     * Someone already using BipPic (an update, or signing in again) keeps what they have.
     */
    fun askFirstChoice(alreadyDecided: Boolean, hadBackupSettings: Boolean): Boolean = !alreadyDecided && !hadBackupSettings

    /** Automatic backup waits while that first question is unanswered, so nothing goes before the person chose. */
    fun autoNow(auto: Boolean, firstChoicePending: Boolean): Boolean = auto && !firstChoicePending

    /**
     * What the one-time "What should BipPic back up?" question shows ticked: exactly what happens
     * today, so saving without changes changes nothing. With every folder (the old behaviour),
     * that is all of them.
     */
    fun preselect(folders: List<Folder>, current: Set<String>?): Set<String> =
        folders.filter { includes(current, it.id, it.name, it.relPath) }.map { it.id }.toSet()

    /** A short name for the choice, e.g. "Camera", "Camera and 2 more", "All folders". */
    fun summary(folders: List<Folder>, chosen: Set<String>?): String {
        if (chosen == null) return "All folders"
        val names = folders.filter { includes(chosen, it.id, it.name, it.relPath) }.map { it.name }
        return when (names.size) {
            0 -> if (CAMERA in chosen) "Camera" else "No folder"
            1 -> names[0]
            else -> "${names[0]} and ${names.size - 1} more"
        }
    }

    /** Midnight at the start of the day of [now], in the phone's time zone: "from today on". */
    fun startOfDay(now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Long =
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
}
