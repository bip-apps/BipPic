package app.bippic.backup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Backup progress shown in the app, and the person's backup choices. */
object Status {
    data class Progress(val pending: Int = 0, val running: Boolean = false, val lastRun: Long = 0, val error: String? = null)
    data class Settings(val wifiOnly: Boolean, val chargingOnly: Boolean)

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress

    fun set(context: Context, pending: Int? = null, running: Boolean? = null, lastRun: Long? = null, error: String? = null) {
        val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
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
        val p = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
        return Settings(p.getBoolean("wifi_only", true), p.getBoolean("charging_only", false))
    }

    fun saveSettings(context: Context, s: Settings) {
        context.getSharedPreferences("backup", Context.MODE_PRIVATE).edit()
            .putBoolean("wifi_only", s.wifiOnly).putBoolean("charging_only", s.chargingOnly).apply()
        BackupWorker.schedule(context)
    }
}
