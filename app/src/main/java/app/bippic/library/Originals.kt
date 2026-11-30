package app.bippic.library

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import app.bippic.immich.Immich
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Full-quality originals. Browsing uses light previews; the original (the exact file that was
 * uploaded, byte for byte) is fetched only when wanted: zooming in, sharing, saving to the phone.
 * Every original is checked against Immich's SHA-1 of the uploaded file.
 */
object Originals {
    private const val CACHE_LIMIT = 600L * 1024 * 1024     // originals kept for re-viewing, oldest dropped first

    data class Meta(val name: String, val mime: String, val sha1Base64: String, val taken: Long)

    fun meta(context: Context, assetId: String): Meta {
        val a = JSONObject(Immich.get(context).get("/api/assets/$assetId"))
        return Meta(a.optString("originalFileName", "$assetId.jpg"), a.optString("originalMimeType", "image/jpeg"),
            a.getString("checksum"), Library.parseTime(a.optString("fileCreatedAt")))
    }

    /** The original in the app's cache (downloaded once, verified). Null if it can't be fetched. */
    suspend fun cached(context: Context, item: Item): File? = withContext(Dispatchers.IO) {
        val id = item.assetId ?: return@withContext null
        val dir = File(context.cacheDir, "originals").apply { mkdirs() }
        val out = File(dir, id)
        if (out.exists() && out.length() > 0) { out.setLastModified(System.currentTimeMillis()); return@withContext out }
        runCatching {
            val m = meta(context, id)
            val tmp = File(dir, "$id.part")
            Immich.get(context).download("/api/assets/$id/original", tmp)
            check(matches(tmp, m.sha1Base64)) { "the downloaded file doesn't match the original" }
            tmp.renameTo(out)
            trim(dir)
            out
        }.onFailure { File(dir, "$id.part").delete() }.getOrNull()
    }

    /**
     * Saves the original into the phone's gallery (Pictures/BipPic or Movies/BipPic), byte for byte,
     * after checking its SHA-1, then remembers that this phone has it.
     */
    fun saveToPhone(context: Context, item: Item): Boolean {
        val id = item.assetId ?: return false
        val m = meta(context, id)
        val tmp = File(File(context.cacheDir, "save").apply { mkdirs() }, id)
        try {
            Immich.get(context).download("/api/assets/$id/original", tmp)
            check(matches(tmp, m.sha1Base64)) { "the downloaded file doesn't match the original" }
            val video = m.mime.startsWith("video/")
            val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                             else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, m.name)
                put(MediaStore.MediaColumns.MIME_TYPE, m.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH,
                    (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/BipPic")
                put(MediaStore.MediaColumns.DATE_TAKEN, m.taken)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: return false
            resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            LibraryDb.get(context).link(uri.toString(), id)        // on this phone AND on the server
            return true
        } finally {
            tmp.delete()
        }
    }

    /** Immich reports SHA-1 as base64 (or hex in some places): accept either form, nothing else. */
    fun matches(f: File, expected: String): Boolean {
        val d = sha1(f)
        return expected == Base64.encodeToString(d, Base64.NO_WRAP) || expected.equals(d.joinToString("") { "%02x".format(it) }, true)
    }

    private fun sha1(f: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest()
    }

    fun sha1Base64(f: File): String {
        val md = MessageDigest.getInstance("SHA-1")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
    }

    private fun trim(dir: File) {
        val files = dir.listFiles()?.filter { !it.name.endsWith(".part") }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) { if (total <= CACHE_LIMIT) break; total -= f.length(); f.delete() }
    }
}
