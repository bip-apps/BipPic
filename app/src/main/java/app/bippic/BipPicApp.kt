package app.bippic

import android.app.Application
import app.bippic.backup.BackupWorker
import app.bippic.backup.LibraryBackupWorker
import app.bippic.data.Account
import app.bippic.immich.Immich
import app.bippic.storage.SmartDownloadWorker

class BipPicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The pinned certificate of a "Home Wi-Fi only" server, before any server call.
        app.bippic.immich.HomePin.init(this)
        // Settle which folders backup takes before any backup run: someone who backed up before keeps
        // every folder (and is asked once); a new person starts with the camera only.
        app.bippic.backup.Status.folders(this)
        if (Immich.get(this).signedIn) {
            LibraryBackupWorker.schedule(this)
            SmartDownloadWorker.schedule(this)
            app.bippic.notify.Notify.schedule(this)
        }
        // The Private vault backs up separately, once it is set up.
        if (Account.get(this).state() == Account.State.READY) BackupWorker.schedule(this)
    }
}
