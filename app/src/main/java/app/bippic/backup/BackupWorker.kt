package app.bippic.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.exifinterface.media.ExifInterface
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
import app.bippic.crypto.Crypto
import app.bippic.data.Account
import app.bippic.data.Api
import app.bippic.data.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Backs up new photos and videos: hash (keyed) -> skip if already there -> encrypt content and
 * thumbnail on the phone -> upload in parts (resumes after a cut) -> register the file.
 * Nothing readable leaves the phone.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private data class Item(val uri: Uri, val name: String, val mime: String, val taken: Long, val size: Long,
                            val width: Int, val height: Int, val durationMs: Long, val isVideo: Boolean)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { work() }

    private suspend fun work(): Result {
        val account = Account.get(applicationContext)
        if (account.state() != Account.State.READY) return Result.success()
        return try {
            runCatching { account.sync() }
            val items = findNew(account)
            Status.set(applicationContext, pending = items.size, running = true)
            if (items.isNotEmpty()) runCatching { setForeground(foregroundInfo(0, items.size)) }
            val album = account.cameraAlbum()
            items.forEachIndexed { i, item ->
                if (isStopped) return Result.retry()
                runCatching { setForeground(foregroundInfo(i, items.size)) }
                backUp(account, album, item)
                Status.set(applicationContext, pending = items.size - i - 1, running = true)
            }
            runCatching { account.sync() }
            Status.set(applicationContext, pending = 0, running = false, lastRun = System.currentTimeMillis())
            Result.success()
        } catch (e: Exception) {
            Status.set(applicationContext, running = false, error = e.message ?: e.javaClass.simpleName)
            if (e is ApiException && e.code in listOf(401, 403)) Result.failure() else Result.retry()
        }
    }

    private fun findNew(account: Account): List<Item> {
        val out = mutableListOf<Item>()
        val cols = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DURATION,
        )
        for ((collection, isVideo) in listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to false,
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to true,
        )) {
            applicationContext.contentResolver.query(collection, cols, null, null,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                    if (account.db.isUploaded(uri.toString())) continue
                    val taken = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                    out += Item(uri, c.getString(1) ?: "photo", c.getString(2) ?: if (isVideo) "video/mp4" else "image/jpeg",
                        taken, c.getLong(5), c.getInt(6), c.getInt(7), if (isVideo) c.getLong(8) else 0L, isVideo)
                }
            }
        }
        return out.sortedByDescending { it.taken }   // newest first: what people miss most
    }

    private fun backUp(account: Account, album: app.bippic.data.LocalDb.Album, item: Item) {
        val resolver = applicationContext.contentResolver
        val api = account.api()
        val dedup = resolver.openInputStream(item.uri)?.use { Crypto.keyedHash(it.buffered(), account.dedupKey()) }
            ?.joinToString("") { "%02x".format(it) } ?: return     // deleted meanwhile
        api.existing(dedup)?.let { account.db.markUploaded(item.uri.toString(), dedup, it); return }

        val fk = Crypto.newKey()
        val work = File(applicationContext.cacheDir, "upload").apply { mkdirs() }
        val enc = File(work, "content.enc")
        try {
            resolver.openInputStream(item.uri)?.use { input ->
                enc.outputStream().buffered().use { out -> Crypto.encryptStream(input.buffered(), out, fk) }
            } ?: return
            val contentId = upload(api, enc)
            val thumbId = upload(api, Crypto.encryptBytes(thumbnailJpeg(item), fk))
            val meta = JSONObject()
                .put("name", item.name).put("mime", item.mime).put("taken", item.taken).put("size", item.size)
                .put("w", item.width).put("h", item.height).put("duration_ms", item.durationMs)
                .put("device", account.deviceName)
            location(item)?.let { (lat, lon) -> meta.put("lat", lat).put("lon", lon) }
            val ck = account.albumKey(album)
            val fileId = try {
                api.createFile(album.id, contentId, thumbId, Crypto.seal(fk, ck),
                    Crypto.seal(meta.toString().toByteArray(), fk), dedup)
            } catch (e: ApiException) {
                if (e.code == 409 && e.body?.has("file_id") == true) e.body.getLong("file_id") else throw e
            }
            account.db.markUploaded(item.uri.toString(), dedup, fileId)
        } finally {
            enc.delete()
            fk.fill(0)
        }
    }

    /** Uploads an encrypted file in 8 MiB parts; after a cut, only the missing parts are sent. */
    private fun upload(api: Api, file: File): String {
        val id = api.startUpload()
        val parts = ((file.length() + PART - 1) / PART).toInt().coerceAtLeast(1)
        val buf = ByteArray(PART)
        for (attempt in 1..5) {
            val have = if (attempt == 1) emptySet() else runCatching { api.uploadedParts(id) }.getOrDefault(emptySet())
            try {
                file.inputStream().use { input ->
                    for (n in 0 until parts) {
                        var len = 0
                        while (len < PART) { val r = input.read(buf, len, PART - len); if (r < 0) break; len += r }
                        if (n !in have) api.putPart(id, n, buf, len)
                    }
                }
                api.completeUpload(id, parts)
                return id
            } catch (e: java.io.IOException) {
                if (attempt == 5) throw e
                Thread.sleep(2_000L * attempt)
            }
        }
        error("unreachable")
    }

    private fun upload(api: Api, bytes: ByteArray): String {
        val f = File(applicationContext.cacheDir, "upload/thumb.enc")
        f.writeBytes(bytes)
        return try { upload(api, f) } finally { f.delete() }
    }

    private fun thumbnailJpeg(item: Item): ByteArray {
        val bmp: Bitmap = applicationContext.contentResolver.loadThumbnail(item.uri, Size(512, 512), null)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
    }

    /** GPS from the photo (needs ACCESS_MEDIA_LOCATION; otherwise Android hides it). */
    private fun location(item: Item): Pair<Double, Double>? {
        if (item.isVideo) return null
        return runCatching {
            val uri = MediaStore.setRequireOriginal(item.uri)
            applicationContext.contentResolver.openInputStream(uri)?.use { s ->
                ExifInterface(s).latLong?.let { it[0] to it[1] }
            }
        }.getOrNull()
    }

    private fun foregroundInfo(done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Backup", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Backing up photos")
            .setContentText("${done + 1} of $total, encrypted on this phone")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_ID, n)
    }

    companion object {
        private const val PART = 8 * 1024 * 1024
        private const val CHANNEL = "backup"
        private const val NOTIFICATION_ID = 7
        private const val PERIODIC = "backup-periodic"
        private const val NOW = "backup-now"

        private fun constraints(context: Context): Constraints {
            val s = Status.settings(context)
            return Constraints.Builder()
                .setRequiredNetworkType(if (s.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(s.chargingOnly)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        /** Every hour (when the conditions are met), and when settings change. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<BackupWorker>(1, TimeUnit.HOURS)
                .setConstraints(constraints(context)).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("manual" to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
        }
    }
}
