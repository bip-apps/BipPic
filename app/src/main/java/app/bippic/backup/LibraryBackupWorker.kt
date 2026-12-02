package app.bippic.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.bippic.immich.Immich
import app.bippic.immich.ImmichException
import app.bippic.library.Library
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Backs up this phone's new photos and videos to the family's Immich, by itself, whenever the
 * server is reachable. Immich's own duplicate check (SHA-1) means nothing is sent twice, and a
 * photo already on the server (from another phone, or earlier) is just linked.
 *
 * Only what the person chose is sent: the chosen folders, videos or not, and (if set) only items
 * taken from a start date on ([BackupRules]). With automatic backup off, only "Back up now" sends.
 * Nothing here ever deletes anything, on the server or on the phone.
 */
class LibraryBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { work() }

    private suspend fun work(): Result {
        val ctx = applicationContext
        val immich = Immich.get(ctx)
        if (!immich.signedIn) return Result.success()
        val route = immich.route(force = true) ?: run {
            Status.set(ctx, running = false, error = "Waiting for the server (no Tailscale or internet)")
            return Result.retry()
        }
        val db = LibraryDb.get(ctx)
        val rules = Status.rules(ctx)
        val manual = inputData.getBoolean(MANUAL, false)
        if (!rules.auto && !manual) {
            // Automatic backup is off: only count what is waiting, send nothing.
            runCatching { Library.scanPhone(ctx); Status.set(ctx, pending = Library.waiting(ctx, rules).size, running = false) }
            return Result.success()
        }
        return try {
            Library.scanPhone(ctx)
            // On mobile data with "Only on Wi-Fi" + "Use mobile data for photos": photos now, videos wait for Wi-Fi.
            // "Back up now" (manual) sends everything chosen, on any network, as before.
            val metered = !manual && metered()
            val todo = Library.waiting(ctx, rules).filter { !metered || BackupRules.sendOnMetered(rules, it.mime.startsWith("video/")) }
            Status.set(ctx, pending = todo.size, running = true)
            var done = 0
            var uploaded = 0
            for (chunk in todo.chunked(50)) {
                if (isStopped) return Result.retry()
                // 1. checksums, 2. ask Immich which ones it already has
                val withSha = chunk.mapNotNull { l -> Library.sha1(ctx, l)?.let { l to it } }
                val check = JSONArray()
                withSha.forEachIndexed { i, (_, sha) -> check.put(JSONObject().put("id", i.toString()).put("checksum", sha)) }
                val results = JSONObject(immich.post("/api/assets/bulk-upload-check", JSONObject().put("assets", check)))
                    .getJSONArray("results")
                for (r in 0 until results.length()) {
                    val res = results.getJSONObject(r)
                    val (local, sha) = withSha[res.getString("id").toInt()]
                    if (res.getString("action") == "reject") {
                        // Already on the server (duplicate): link it, nothing to send.
                        res.optString("assetId").takeIf { it.isNotBlank() && it != "null" }?.let { db.link(local.uri, it) }
                    } else {
                        if (route.path == Immich.Path.INTERNET && local.size > Immich.INTERNET_UPLOAD_LIMIT) continue  // waits for Tailscale
                        setForeground(info(done + 1, todo.size))
                        val (id, _) = immich.upload(streamOf(local), local.name, sha, iso(local.taken),
                            iso(local.modified.takeIf { it > 0 } ?: local.taken),
                            local.durationMs.takeIf { it > 0 }, local.favourite)
                        db.link(local.uri, id)
                        uploaded++
                    }
                    done++
                    Status.set(ctx, pending = todo.size - done, running = true)
                }
            }
            runCatching { Library.syncServer(ctx) }
            runCatching { app.bippic.immich.FamilyTv.refreshRules(ctx) }
            // Photo frames showing one of my albums: its new photos too.
            runCatching { app.bippic.immich.Frames.refresh(ctx) }
            Status.set(ctx, pending = Library.waiting(ctx, rules).size, running = false, lastRun = System.currentTimeMillis())
            if (uploaded > 0) app.bippic.notify.Notify.show(ctx, app.bippic.notify.Notify.BACKUP, 9001,
                "${app.bippic.notify.Notify.plural(uploaded)} backed up", "Safe on your family server.")
            Result.success()
        } catch (e: Exception) {
            Status.set(ctx, running = false, error = e.message ?: e.javaClass.simpleName)
            if (e is ImmichException && e.code == 401) {
                app.bippic.notify.Notify.show(ctx, app.bippic.notify.Notify.BACKUP, 9002,
                    "Backup paused", "Sign in to BipPic again to keep your photos safe.")
                Result.failure()
            } else Result.retry()
        }
    }

    /** Streams the original straight from the gallery: no copy, no size limit in memory. */
    private fun streamOf(local: LibraryDb.Local): RequestBody = object : RequestBody() {
        override fun contentType() = local.mime.toMediaTypeOrNull()
        override fun contentLength() = local.size
        override fun writeTo(sink: BufferedSink) {
            val input = applicationContext.contentResolver.openInputStream(Uri.parse(local.uri))
                ?: throw java.io.IOException("file gone")
            input.source().use { sink.writeAll(it) }
        }
    }

    /** On a network that counts data (mobile data, a hotspot)? */
    private fun metered(): Boolean = runCatching {
        val cm = applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
    }.getOrDefault(true)

    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()

    private fun info(n: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Backup", NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Backing up to your home server")
            .setContentText("$n of $total")
            .setProgress(total, n, false)
            .setOngoing(true).setSilent(true).build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val CHANNEL = "backup"
        private const val NOTIFICATION_ID = 8
        private const val MANUAL = "manual"
        private const val PERIODIC = "library-backup"

        /** Every hour when the conditions are met; cancelled when automatic backup is off. */
        fun schedule(context: Context) {
            val s = Status.settings(context)
            if (!s.auto) {
                WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
                return
            }
            // "Use mobile data for photos" needs any network; the worker then keeps videos for Wi-Fi.
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (s.wifiOnly && !s.mobilePhotos) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(s.chargingOnly)
                .setRequiresBatteryNotLow(true)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<LibraryBackupWorker>(1, TimeUnit.HOURS).setConstraints(constraints).build())
        }

        /**
         * One run now. [manual]: the person tapped "Back up now" (sends even with automatic backup
         * off). Not manual: the app's own catch-up at start, which does nothing when backup is off.
         */
        fun runNow(context: Context, manual: Boolean) {
            WorkManager.getInstance(context).enqueueUniqueWork(if (manual) "library-backup-now" else "library-backup-catch-up",
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LibraryBackupWorker>()
                    .setInputData(workDataOf(MANUAL to manual))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
    }
}
