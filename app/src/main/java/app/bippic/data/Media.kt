package app.bippic.data

import android.content.Context
import app.bippic.crypto.Crypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Thumbnails and full photos/videos: downloaded encrypted, decrypted into the app's private
 * cache (Android may clear it; they are fetched again when needed).
 */
object Media {
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun dir(context: Context, kind: String) = File(context.cacheDir, kind).apply { mkdirs() }

    suspend fun thumbnail(context: Context, p: LocalDb.Photo): File = fetch(context, p, thumb = true)

    suspend fun original(context: Context, p: LocalDb.Photo): File = fetch(context, p, thumb = false)

    private suspend fun fetch(context: Context, p: LocalDb.Photo, thumb: Boolean): File = withContext(Dispatchers.IO) {
        val kind = if (thumb) "thumbs" else "full"
        val out = File(dir(context, kind), "${p.id}" + if (thumb) ".jpg" else extension(p.mime))
        if (out.exists() && out.length() > 0) return@withContext out
        locks.getOrPut("$kind/${p.id}") { Mutex() }.withLock {
            if (out.exists() && out.length() > 0) return@withLock out
            val account = Account.get(context)
            val enc = File(dir(context, "enc"), "${p.id}.$kind")
            try {
                account.api().download(p.id, thumb, enc)
                val tmp = File(out.path + ".part")
                Crypto.decryptToFile(enc, tmp, account.fileKey(p))
                tmp.renameTo(out)
            } finally {
                enc.delete()
            }
            out
        }
    }

    fun forget(context: Context, fileId: Long) {
        listOf("thumbs", "full").forEach { kind ->
            dir(context, kind).listFiles { f -> f.name.startsWith("$fileId.") }?.forEach { it.delete() }
        }
    }

    fun clearCache(context: Context) {
        listOf("thumbs", "full", "enc", "upload").forEach { File(context.cacheDir, it).deleteRecursively() }
    }

    private fun extension(mime: String) = when (mime) {
        "image/png" -> ".png"
        "image/heic", "image/heif" -> ".heic"
        "image/webp" -> ".webp"
        "image/gif" -> ".gif"
        "video/mp4" -> ".mp4"
        "video/3gpp" -> ".3gp"
        "video/webm" -> ".webm"
        else -> if (mime.startsWith("video/")) ".mp4" else ".jpg"
    }
}
