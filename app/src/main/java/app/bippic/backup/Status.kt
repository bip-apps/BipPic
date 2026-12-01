package app.bippic.backup

import android.content.Context
import app.bippic.library.LibraryDb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Backup progress shown in the app, and the person's backup choices. */
object Status {
    data class Progress(val pending: Int = 0, val running: Boolean = false, val lastRun: Long = 0, val error: String? = null)

    /**
     * Backup choices. [auto] off: nothing is sent by itself, only "Back up now".
     * [since] 0: older photos too; otherwise only items taken from then on.
     * [mobilePhotos]: with [wifiOnly], photos may use mobile data while videos wait for Wi-Fi.
     */
    data class Settings(val wifiOnly: Boolean, val chargingOnly: Boolean, val auto: Boolean = true,
                        val videos: Boolean = true, val since: Long = 0L, val mobilePhotos: Boolean = false)

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress

    /** Bumped whenever the choices change, so the chip and the sheet read them again. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    private fun prefs(context: Context) = context.getSharedPreferences("backup", Context.MODE_PRIVATE)

    fun set(context: Context, pending: Int? = null, running: Boolean? = null, lastRun: Long? = null, error: String? = null) {
        val prefs = prefs(context)
        if (lastRun != null) prefs.edit().putLong("last_run", lastRun).apply()
        val old = _progress.value
        _progress.value = Progress(
            pending = pending ?: old.pending,
            running = running ?: old.running,
            lastRun = lastRun ?: prefs.getLong("last_run", 0),
            error = error,
        )
    }

    fun settings(context: Context): Settings {
        val p = prefs(context)
        return Settings(p.getBoolean("wifi_only", true), p.getBoolean("charging_only", false),
            p.getBoolean("auto", true), p.getBoolean("videos", true), p.getLong("since", 0L), p.getBoolean("mobile_photos", false))
    }

    fun saveSettings(context: Context, s: Settings) {
        folders(context)   // settle the folder defaults before "wifi_only" makes this look like an earlier user
        prefs(context).edit()
            .putBoolean("wifi_only", s.wifiOnly).putBoolean("charging_only", s.chargingOnly)
            .putBoolean("auto", s.auto).putBoolean("videos", s.videos).putLong("since", s.since)
            .putBoolean("mobile_photos", s.mobilePhotos).apply()
        _changes.value++
        BackupWorker.schedule(context)
    }

    /**
     * The chosen folder ids (and [BackupRules.CAMERA] for "any camera folder"); null = every folder.
     * The first time this is asked: someone who backed up before keeps every folder (and is asked
     * once, see [needsFolderQuestion]); a new person starts with the camera only.
     */
    @Synchronized
    fun folders(context: Context): Set<String>? {
        val p = prefs(context)
        when (p.getString("folders_mode", null)) {
            "all" -> return null
            "chosen" -> return p.getStringSet("folders", emptySet())!!.toSet()
        }
        val hadSettings = p.contains("wifi_only") || p.contains("charging_only") || p.contains("last_run")
        val backedUp = runCatching { LibraryDb.get(context).linkCount() }.getOrDefault(0)
        val existing = BackupRules.isExistingUser(hadSettings, backedUp)
        val chosen = BackupRules.defaultFolders(existing)
        writeFolders(context, chosen, asked = !existing)
        return chosen
    }

    /** Saves the folders the person ticked (null = every folder). Nothing already sent is touched. */
    fun saveFolders(context: Context, chosen: Set<String>?) {
        writeFolders(context, chosen, asked = true)
        _changes.value++
    }

    private fun writeFolders(context: Context, chosen: Set<String>?, asked: Boolean) {
        prefs(context).edit().apply {
            if (chosen == null) putString("folders_mode", "all").remove("folders")
            else putString("folders_mode", "chosen").putStringSet("folders", HashSet(chosen))
            putBoolean("folders_asked", asked)
        }.commit()
    }

    /** True once for someone who used backup before folders could be chosen, until they answer. */
    fun needsFolderQuestion(context: Context): Boolean {
        folders(context)
        return !prefs(context).getBoolean("folders_asked", true)
    }

    /**
     * Called when a sign-in (or an approved join) finishes. On the very first one on this phone, the
     * "Back up this phone?" question is set to show ([firstChoicePending]); anyone with backup settings
     * already (an update, or signing in again) is never asked and keeps what they have.
     */
    fun signedIn(context: Context) {
        val p = prefs(context)
        val hadSettings = p.contains("wifi_only") || p.contains("charging_only") || p.contains("last_run") ||
            p.contains("folders_mode")
        val ask = BackupRules.askFirstChoice(p.contains("first_choice"), hadSettings)
        p.edit().putString("first_choice", if (ask) "pending" else "done").commit()
        if (ask) _changes.value++
    }

    /** True while the first "Back up this phone?" question waits for an answer (automatic backup waits too). */
    fun firstChoicePending(context: Context): Boolean = prefs(context).getString("first_choice", null) == "pending"

    /** The person answered the first question: their choices are saved, automatic backup may start. */
    fun firstChoiceDone(context: Context) {
        prefs(context).edit().putString("first_choice", "done").commit()
        _changes.value++
    }

    /** Everything backup needs to decide what to send. */
    fun rules(context: Context): BackupRules.Rules {
        val s = settings(context)
        return BackupRules.Rules(BackupRules.autoNow(s.auto, firstChoicePending(context)), folders(context), s.videos, s.since,
            s.wifiOnly, s.mobilePhotos)
    }
}
