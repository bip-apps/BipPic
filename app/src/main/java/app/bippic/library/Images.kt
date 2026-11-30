package app.bippic.library

import android.content.Context
import app.bippic.immich.Immich
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/** Server images, cached in the app's private cache (thumbnails) or kept files (Smart download). */
object Images {
    private val gate = Semaphore(6)     // a few downloads at a time, so scrolling stays smooth

    private fun dir(context: Context, name: String) = File(context.cacheDir, name).apply { mkdirs() }

    /** Small square-ish thumbnail for the grid. */
    suspend fun thumbnail(context: Context, assetId: String): File? = fetch(context, assetId, "thumbnail", "thumb")

    /** Large preview for the viewer (fast; the original is only downloaded on request). */
    suspend fun preview(context: Context, item: Item): File? {
        item.offlinePath?.let { File(it).takeIf(File::exists)?.let { f -> return f } }
        return item.assetId?.let { fetch(context, it, "preview", "preview") }
    }

    private suspend fun fetch(context: Context, assetId: String, size: String, folder: String): File? = withContext(Dispatchers.IO) {
        val out = File(dir(context, folder), "$assetId.img")
        if (out.exists() && out.length() > 0) return@withContext out
        gate.withPermit {
            runCatching { Immich.get(context).download("/api/assets/$assetId/thumbnail?size=$size", out); out }.getOrNull()
        }
    }

    /** A person's face picture (People row). */
    suspend fun face(context: Context, personId: String): File? = withContext(Dispatchers.IO) {
        val out = File(dir(context, "faces"), "$personId.img")
        if (out.exists() && out.length() > 0) return@withContext out
        gate.withPermit { runCatching { Immich.get(context).download("/api/people/$personId/thumbnail", out); out }.getOrNull() }
    }

    /** Downloads a preview into kept storage for offline viewing. Returns its size in bytes. */
    fun keepOffline(context: Context, assetId: String): Pair<File, Long>? {
        val out = File(File(context.filesDir, "offline").apply { mkdirs() }, "$assetId.img")
        if (!out.exists()) runCatching { Immich.get(context).download("/api/assets/$assetId/thumbnail?size=preview", out) }
        return if (out.exists()) out to out.length() else null
    }
}
