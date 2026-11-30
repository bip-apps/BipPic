package app.bippic.library

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.bippic.immich.Immich
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant

/** One item of the merged timeline: on the phone, on the server, or both. */
data class Item(
    val key: String,
    val assetId: String?,          // on the server
    val localUri: String?,         // on this phone
    val taken: Long,
    val isVideo: Boolean,
    val durationMs: Long,
    val favourite: Boolean,
    val city: String?,
    val offlinePath: String?,      // kept ready by Smart download
    val ratio: Float = 1f,         // width / height, for the golden mosaic and justified layouts
) {
    enum class Where { PHONE_ONLY, SERVER_ONLY, BOTH }
    val where: Where get() = when {
        assetId != null && localUri != null -> Where.BOTH
        assetId != null -> Where.SERVER_ONLY
        else -> Where.PHONE_ONLY
    }
}

object Library {

    /** Re-reads this phone's photos and videos (fast: MediaStore only, no file reading). */
    fun scanPhone(context: Context) {
        val out = mutableListOf<LibraryDb.Local>()
        val cols = buildList {
            add(MediaStore.MediaColumns._ID); add(MediaStore.MediaColumns.DISPLAY_NAME); add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_TAKEN); add(MediaStore.MediaColumns.DATE_ADDED); add(MediaStore.MediaColumns.DATE_MODIFIED)
            add(MediaStore.MediaColumns.SIZE); add(MediaStore.MediaColumns.DURATION)
            add(MediaStore.MediaColumns.WIDTH); add(MediaStore.MediaColumns.HEIGHT); add(MediaStore.MediaColumns.ORIENTATION)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.MediaColumns.IS_FAVORITE)   // index 11
            // The gallery folder, so backup can take only the folders the person chose (read by name below).
            add(MediaStore.MediaColumns.BUCKET_ID); add(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaStore.MediaColumns.RELATIVE_PATH)
        }.toTypedArray()
        for ((collection, video) in listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to false,
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL) to true,
        )) {
            runCatching {
                context.contentResolver.query(collection, cols, null, null, null)?.use { c ->
                    val bucketId = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
                    val bucketName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                    val relPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                    while (c.moveToNext()) {
                        val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                        val taken = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                        // A photo taken sideways is stored landscape with an orientation of 90/270.
                        val turned = c.getInt(10) % 180 != 0
                        val w = c.getInt(8); val h = c.getInt(9)
                        out += LibraryDb.Local(uri.toString(), c.getString(1) ?: "item",
                            c.getString(2) ?: if (video) "video/mp4" else "image/jpeg", taken, c.getLong(5) * 1000,
                            c.getLong(6), if (video) c.getLong(7) else 0L, Build.VERSION.SDK_INT >= 30 && c.getInt(11) == 1,
                            if (turned) h else w, if (turned) w else h,
                            if (c.isNull(bucketId)) null else c.getLong(bucketId).toString(), c.getString(bucketName), c.getString(relPath))
                    }
                }
            }
        }
        LibraryDb.get(context).replaceLocal(out)
    }

    /** This phone's gallery folders with their counts, freshly scanned (for choosing what to back up). */
    fun folders(context: Context): List<app.bippic.backup.BackupRules.Folder> {
        scanPhone(context)
        return LibraryDb.get(context).folders()
    }

    /** Items of this phone not backed up yet that [rules] let backup send (chosen folders, videos, start date). */
    fun waiting(context: Context, rules: app.bippic.backup.BackupRules.Rules): List<LibraryDb.Local> =
        LibraryDb.get(context).notBackedUp().filter {
            app.bippic.backup.BackupRules.eligible(rules, it.folderId, it.folderName, it.relPath,
                it.mime.startsWith("video/"), it.taken)
        }

    /** Brings the server timeline up to date: only months whose count changed are fetched again. */
    fun syncServer(context: Context) {
        val immich = Immich.get(context)
        val db = LibraryDb.get(context)
        val buckets = org.json.JSONArray(immich.get("/api/timeline/buckets?visibility=timeline"))
        val known = db.bucketCounts()
        val seen = HashSet<String>()
        for (i in 0 until buckets.length()) {
            val b = buckets.getJSONObject(i)
            val key = b.getString("timeBucket")
            val count = b.getInt("count")
            seen += key
            if (known[key] == count) continue
            val o = JSONObject(immich.get("/api/timeline/bucket?visibility=timeline&timeBucket=${Uri.encode(key)}"))
            val ids = o.getJSONArray("id")
            val items = (0 until ids.length()).map { k ->
                LibraryDb.Remote(
                    id = ids.getString(k),
                    taken = parseTime(o.getJSONArray("fileCreatedAt").getString(k)),
                    isVideo = !o.getJSONArray("isImage").getBoolean(k),
                    durationMs = o.getJSONArray("duration").optLong(k, 0L),
                    favourite = o.getJSONArray("isFavorite").getBoolean(k),
                    ratio = o.getJSONArray("ratio").optDouble(k, 1.0).toFloat(),
                    city = o.optJSONArray("city")?.optString(k)?.takeIf { it.isNotBlank() && it != "null" },
                    country = o.optJSONArray("country")?.optString(k)?.takeIf { it.isNotBlank() && it != "null" },
                )
            }
            db.replaceBucket(key, items, count)
        }
        db.dropBucketsNotIn(seen)
        db.setKv("server_synced_at", System.currentTimeMillis().toString())
    }

    /** The merged timeline, newest first. */
    fun timeline(context: Context, filter: Filter = Filter.ALL): List<Item> {
        val db = LibraryDb.get(context)
        val links = db.links()
        val byAsset = links.entries.associate { (uri, id) -> id to uri }
        val offline = db.offline()
        val remote = db.remote()
        val items = ArrayList<Item>(remote.size + 500)
        remote.forEach { r ->
            items += Item("r:${r.id}", r.id, byAsset[r.id], r.taken, r.isVideo, r.durationMs, r.favourite, r.city, offline[r.id],
                r.ratio.takeIf { it > 0f } ?: 1f)
        }
        db.local().forEach { l ->
            if (links[l.uri] == null) items += Item("l:${l.uri}", null, l.uri, l.taken, l.mime.startsWith("video/"),
                l.durationMs, l.favourite, null, null, l.ratio.takeIf { it > 0f } ?: 1f)
        }
        items.sortByDescending { it.taken }
        return apply(items, filter)
    }

    /** Keeps what [filter] asks for (no database read: the Photos chips switch instantly). */
    fun apply(items: List<Item>, filter: Filter): List<Item> = when (filter) {
        Filter.ALL -> items
        Filter.FAVOURITES -> items.filter { it.favourite }
        Filter.VIDEOS -> items.filter { it.isVideo }
        Filter.ON_PHONE -> items.filter { it.localUri != null || it.offlinePath != null }
    }

    fun parseTime(s: String): Long = runCatching { Instant.parse(s).toEpochMilli() }
        .recoverCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        .recoverCatching { java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        .getOrDefault(0L)

    enum class Filter(val label: String) { ALL("All"), FAVOURITES("Favourites"), VIDEOS("Videos"), ON_PHONE("On this phone") }

    /** SHA-1 of the original, as Immich computes it (hex). Cached until the file changes. */
    fun sha1(context: Context, local: LibraryDb.Local, fresh: Boolean = false): String? {
        val db = LibraryDb.get(context)
        if (!fresh) db.sha1(local.uri)?.let { return it }
        val md = MessageDigest.getInstance("SHA-1")
        val ok = runCatching {
            context.contentResolver.openInputStream(Uri.parse(local.uri))?.use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                true
            } ?: false
        }.getOrDefault(false)
        if (!ok) return null
        val hex = md.digest().joinToString("") { "%02x".format(it) }
        db.setSha1(local.uri, hex)
        return hex
    }
}
