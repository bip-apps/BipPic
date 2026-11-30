package app.bippic.immich

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Updates from the family's own server (not Google Play): the server keeps the newest signed
 * BipPic; a newer one is downloaded with this phone's key and handed to Android's installer.
 * Same signing key every time, so Android accepts it as an update.
 *
 * Owner, 2026-11-25: "I clicked update, nothing happened". The 110 MB download showed nothing, a
 * second tap started a second download into the same file, and Android silently blocks the
 * installer when BipPic is no longer on screen. Now: one download at a time with its progress,
 * a finished download is kept (no second download), and when BipPic is in the background at the
 * end, a notification opens the installer instead.
 */
object Updater {
    data class Available(val versionCode: Long, val versionName: String)

    /** What the Update button shows. */
    sealed interface Status {
        data class Downloading(val percent: Int?) : Status
        data class Failed(val message: String) : Status
    }

    /** null: idle. Observed by the Update button. */
    val status = mutableStateOf<Status?>(null)

    /** BipPic is on screen (set by MainActivity): Android only lets an app on screen open the installer. */
    @Volatile var onScreen = false

    private val busy = AtomicBoolean(false)
    // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
    private val client = HomePin.secure(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(5, TimeUnit.MINUTES).build()

    fun installedCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    /** A newer version on the server, or null. */
    fun check(context: Context): Available? {
        val family = Family.get(context)
        val key = Immich.get(context).authHeader().second
        val text = client.newCall(Request.Builder().url("${family.serverUrl}/family/app").header("x-api-key", key).build())
            .execute().use { if (it.isSuccessful) it.body.string() else return null }
        val o = JSONObject(text)
        val a = Available(o.getLong("versionCode"), o.optString("versionName"))
        return a.takeIf { it.versionCode > installedCode(context) }
    }

    private fun apkFile(context: Context) = File(File(context.cacheDir, "update").apply { mkdirs() }, "BipPic.apk")

    /** The downloaded file, if it is a complete BipPic newer than this one. */
    private fun ready(context: Context): File? {
        val apk = apkFile(context)
        if (!apk.exists()) return null
        val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
        return apk.takeIf { info?.packageName == context.packageName && info.longVersionCode > installedCode(context) }
    }

    /** Downloads the new version (once) and opens Android's installer. Safe to call again while it runs. */
    fun downloadAndInstall(context: Context) {
        if (!busy.compareAndSet(false, true)) return
        try {
            val apk = ready(context) ?: download(context)
            status.value = null
            install(context, apk)
        } catch (e: Exception) {
            status.value = Status.Failed(e.message ?: "Couldn't download the update")
        } finally {
            busy.set(false)
        }
    }

    private fun download(context: Context): File {
        val family = Family.get(context)
        val key = Immich.get(context).authHeader().second
        val apk = apkFile(context)
        val tmp = File(apk.path + ".part")
        status.value = Status.Downloading(0)
        client.newCall(Request.Builder().url("${family.serverUrl}/family/app/BipPic.apk").header("x-api-key", key).build())
            .execute().use { resp ->
                if (!resp.isSuccessful) throw ImmichException(resp.code, "Couldn't download the update (HTTP ${resp.code})")
                val total = resp.body.contentLength()
                var got = 0L
                var shown = -1
                tmp.outputStream().use { out ->
                    val input = resp.body.byteStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        got += n
                        val pct = if (total > 0) (got * 100 / total).toInt() else null
                        if (pct != shown) { shown = pct ?: -1; status.value = Status.Downloading(pct) }
                    }
                }
                if (total > 0 && got != total) throw ImmichException(0, "The download stopped early. Try again.")
            }
        apk.delete()
        if (!tmp.renameTo(apk)) throw ImmichException(0, "Couldn't save the update")
        return ready(context) ?: run { apk.delete(); throw ImmichException(0, "The downloaded update isn't valid") }
    }

    private fun installIntent(context: Context, apk: File) = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(FileProvider.getUriForFile(context, "${context.packageName}.files", apk), "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun install(context: Context, apk: File) {
        if (onScreen) {
            context.startActivity(installIntent(context, apk))
        } else {
            // In the background Android would drop the installer silently: tapping this opens it.
            app.bippic.notify.Notify.show(context, app.bippic.notify.Notify.UPDATES, 4243,
                "BipPic update downloaded", "Tap to install it.", open = "update")
        }
    }
}
