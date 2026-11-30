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
        if (Immich.get(this).signedIn) {
            LibraryBackupWorker.schedule(this)
            SmartDownloadWorker.schedule(this)
            app.bippic.notify.Notify.schedule(this)
        }
        // The Private vault backs up separately, once it is set up.
        if (Account.get(this).state() == Account.State.READY) BackupWorker.schedule(this)
    }
}
