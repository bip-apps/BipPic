package app.bippic.backup

/**
 * Presentation only: these inputs are the worker and the local queue, not a fresh proof that
 * every eligible asset is on the server. A zero queue is deliberately not called "all safe".
 */
internal data class BackupDisplay(val kind: Kind, val label: String) {
    enum class Kind { WORKING, ACTION, ATTENTION, NEUTRAL }

    companion object {
        fun describe(running: Boolean, pending: Int, error: String?, auto: Boolean,
                     choicePending: Boolean, connected: Boolean, waiting: Int?,
                     wifiWait: Boolean = false, chargingWait: Boolean = false): BackupDisplay = when {
            running -> BackupDisplay(Kind.WORKING, if (pending > 0) "Backing up · $pending left" else "Backing up…")
            choicePending -> BackupDisplay(Kind.ACTION, "Choose backup settings")
            !auto -> BackupDisplay(Kind.NEUTRAL, "Automatic backup off")
            error != null -> BackupDisplay(Kind.ATTENTION, "Backup needs attention")
            !connected -> BackupDisplay(Kind.ATTENTION, "Server unavailable")
            waiting == null -> BackupDisplay(Kind.NEUTRAL, "Queue not checked")
            waiting > 0 && wifiWait -> BackupDisplay(Kind.ATTENTION, "Waiting for Wi-Fi")
            waiting > 0 && chargingWait -> BackupDisplay(Kind.ATTENTION, "Waiting for charging")
            waiting > 0 -> BackupDisplay(Kind.ACTION, "$waiting to back up")
            else -> BackupDisplay(Kind.NEUTRAL, "No items queued")
        }
    }
}
