package app.bippic.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * This phone's view of the library:
 * - remote: the Immich timeline (refreshed month by month when counts change)
 * - local: photos/videos on this phone (MediaStore), with their folder and their SHA-1 once computed
 * - link: which local item is safely on the server (verified by Immich's checksum)
 * - offline: server items kept ready on this phone by Smart download
 * - views: what this person opens, to predict what they will want next
 */
class LibraryDb private constructor(context: Context) : SQLiteOpenHelper(context, "library.db", null, 3) {

    data class Remote(val id: String, val taken: Long, val isVideo: Boolean, val durationMs: Long, val favourite: Boolean,
                      val ratio: Float, val city: String?, val country: String?)

    data class Local(val uri: String, val name: String, val mime: String, val taken: Long, val modified: Long,
                     val size: Long, val durationMs: Long, val favourite: Boolean, val width: Int = 0, val height: Int = 0,
                     val folderId: String? = null, val folderName: String? = null, val relPath: String? = null) {
        /** Width / height as shown (0 when unknown). */
        val ratio: Float get() = if (width > 0 && height > 0) width.toFloat() / height else 0f
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE remote (id TEXT PRIMARY KEY, bucket TEXT NOT NULL, taken INTEGER NOT NULL,
            video INTEGER NOT NULL, duration INTEGER NOT NULL, favourite INTEGER NOT NULL, ratio REAL NOT NULL,
            city TEXT, country TEXT)""")
        db.execSQL("CREATE INDEX remote_taken ON remote(taken DESC)")
        db.execSQL("CREATE TABLE buckets (bucket TEXT PRIMARY KEY, count INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE local (uri TEXT PRIMARY KEY, name TEXT NOT NULL, mime TEXT NOT NULL, taken INTEGER NOT NULL,
            modified INTEGER NOT NULL, size INTEGER NOT NULL, duration INTEGER NOT NULL, favourite INTEGER NOT NULL,
            sha1 TEXT, seen INTEGER NOT NULL DEFAULT 0, w INTEGER NOT NULL DEFAULT 0, h INTEGER NOT NULL DEFAULT 0,
            bucket_id TEXT, bucket_name TEXT, rel_path TEXT)""")
        db.execSQL("CREATE TABLE link (uri TEXT PRIMARY KEY, asset_id TEXT NOT NULL, verified_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX link_asset ON link(asset_id)")
        db.execSQL("CREATE TABLE offline (asset_id TEXT PRIMARY KEY, path TEXT NOT NULL, bytes INTEGER NOT NULL, reason TEXT NOT NULL, at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE views (asset_id TEXT NOT NULL, at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // Photo shapes for the golden mosaic and justified layouts.
            db.execSQL("ALTER TABLE local ADD COLUMN w INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE local ADD COLUMN h INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            // Gallery folder of each item, so backup can take only the folders the person chose.
            // Filled by the next phone scan (backup always scans first).
            db.execSQL("ALTER TABLE local ADD COLUMN bucket_id TEXT")
            db.execSQL("ALTER TABLE local ADD COLUMN bucket_name TEXT")
            db.execSQL("ALTER TABLE local ADD COLUMN rel_path TEXT")
        }
    }

    // ----- kv -----
    fun getKv(k: String): String? = readableDatabase.rawQuery("SELECT v FROM kv WHERE k = ?", arrayOf(k))
        .use { if (it.moveToFirst()) it.getString(0) else null }
    fun setKv(k: String, v: String) {
        writableDatabase.insertWithOnConflict("kv", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ----- remote -----
    fun bucketCounts(): Map<String, Int> = readableDatabase.rawQuery("SELECT bucket, count FROM buckets", null)
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) } }

    fun replaceBucket(bucket: String, items: List<Remote>, count: Int) = tx {
        delete("remote", "bucket = ?", arrayOf(bucket))
        items.forEach { r ->
            insert("remote", null, ContentValues().apply {
                put("id", r.id); put("bucket", bucket); put("taken", r.taken); put("video", if (r.isVideo) 1 else 0)
                put("duration", r.durationMs); put("favourite", if (r.favourite) 1 else 0); put("ratio", r.ratio)
                put("city", r.city); put("country", r.country)
            })
        }
        insertWithOnConflict("buckets", null, ContentValues().apply { put("bucket", bucket); put("count", count) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun dropBucketsNotIn(keep: Set<String>) = tx {
        bucketCounts().keys.filter { it !in keep }.forEach {
            delete("remote", "bucket = ?", arrayOf(it)); delete("buckets", "bucket = ?", arrayOf(it))
        }
    }

    fun setRemoteFavourite(id: String, on: Boolean) {
        writableDatabase.update("remote", ContentValues().apply { put("favourite", if (on) 1 else 0) }, "id = ?", arrayOf(id))
    }

    fun removeRemote(ids: Collection<String>) = tx { ids.forEach { delete("remote", "id = ?", arrayOf(it)) } }

    fun remote(where: String? = null, args: Array<String>? = null): List<Remote> =
        readableDatabase.query("remote", arrayOf("id", "taken", "video", "duration", "favourite", "ratio", "city", "country"),
            where, args, null, null, "taken DESC").use { c ->
            buildList {
                while (c.moveToNext()) add(Remote(c.getString(0), c.getLong(1), c.getInt(2) == 1, c.getLong(3), c.getInt(4) == 1,
                    c.getFloat(5), c.getString(6), c.getString(7)))
            }
        }

    // ----- local -----
    fun replaceLocal(items: List<Local>) = tx {
        val keep = items.map { it.uri }.toHashSet()
        rawQuery("SELECT uri FROM local", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            .filter { it !in keep }.forEach { delete("local", "uri = ?", arrayOf(it)); delete("link", "uri = ?", arrayOf(it)) }
        items.forEach { l ->
            val changed = rawQuery("SELECT modified, size FROM local WHERE uri = ?", arrayOf(l.uri)).use {
                !it.moveToFirst() || it.getLong(0) != l.modified || it.getLong(1) != l.size
            }
            val v = ContentValues().apply {
                put("uri", l.uri); put("name", l.name); put("mime", l.mime); put("taken", l.taken); put("modified", l.modified)
                put("size", l.size); put("duration", l.durationMs); put("favourite", if (l.favourite) 1 else 0)
                put("w", l.width); put("h", l.height)
                put("bucket_id", l.folderId); put("bucket_name", l.folderName); put("rel_path", l.relPath)
            }
            if (changed) { v.putNull("sha1"); delete("link", "uri = ?", arrayOf(l.uri)) }
            if (insertWithOnConflict("local", null, v, SQLiteDatabase.CONFLICT_IGNORE) == -1L) update("local", v, "uri = ?", arrayOf(l.uri))
        }
    }

    fun local(where: String? = null, args: Array<String>? = null, order: String = "taken DESC"): List<Local> =
        readableDatabase.query("local", arrayOf("uri", "name", "mime", "taken", "modified", "size", "duration", "favourite", "w", "h",
            "bucket_id", "bucket_name", "rel_path"),
            where, args, null, null, order).use { c ->
            buildList {
                while (c.moveToNext()) add(Local(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getLong(4),
                    c.getLong(5), c.getLong(6), c.getInt(7) == 1, c.getInt(8), c.getInt(9), c.getString(10), c.getString(11), c.getString(12)))
            }
        }

    fun notBackedUp(): List<Local> = local("uri NOT IN (SELECT uri FROM link)", null)

    /** How many items of this phone are safely on the server. */
    fun linkCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM link", null).use { it.moveToFirst(); it.getInt(0) }

    /** The phone's gallery folders, with how many items each holds and how many are already backed up; biggest first. */
    fun folders(): List<app.bippic.backup.BackupRules.Folder> = readableDatabase.rawQuery(
        """SELECT bucket_id, MAX(bucket_name), MAX(rel_path), COUNT(*), SUM(CASE WHEN uri IN (SELECT uri FROM link) THEN 1 ELSE 0 END)
           FROM local WHERE bucket_id IS NOT NULL GROUP BY bucket_id ORDER BY COUNT(*) DESC""", null).use { c ->
        buildList {
            while (c.moveToNext()) add(app.bippic.backup.BackupRules.Folder(c.getString(0),
                c.getString(1)?.takeIf { it.isNotBlank() } ?: "Unnamed folder", c.getString(2), c.getInt(3), c.getInt(4)))
        }
    }

    fun sha1(uri: String): String? = readableDatabase.rawQuery("SELECT sha1 FROM local WHERE uri = ?", arrayOf(uri))
        .use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }
    fun setSha1(uri: String, sha1: String) {
        writableDatabase.update("local", ContentValues().apply { put("sha1", sha1) }, "uri = ?", arrayOf(uri))
    }

    fun link(uri: String, assetId: String) {
        writableDatabase.insertWithOnConflict("link", null, ContentValues().apply {
            put("uri", uri); put("asset_id", assetId); put("verified_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** uri -> assetId for everything on this phone that is safely on the server. */
    fun links(): Map<String, String> = readableDatabase.rawQuery("SELECT uri, asset_id FROM link", null)
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }

    fun forgetLocal(uris: Collection<String>) = tx {
        uris.forEach { delete("local", "uri = ?", arrayOf(it)); delete("link", "uri = ?", arrayOf(it)) }
    }

    // ----- offline (Smart download) -----
    fun offline(): Map<String, String> = readableDatabase.rawQuery("SELECT asset_id, path FROM offline", null)
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
    fun offlineBytes(): Long = readableDatabase.rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM offline", null)
        .use { it.moveToFirst(); it.getLong(0) }
    fun offlineReasons(): List<Pair<String, Int>> = readableDatabase.rawQuery(
        "SELECT reason, COUNT(*) FROM offline GROUP BY reason ORDER BY COUNT(*) DESC", null)
        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getInt(1)) } }
    fun addOffline(assetId: String, path: String, bytes: Long, reason: String) {
        writableDatabase.insertWithOnConflict("offline", null, ContentValues().apply {
            put("asset_id", assetId); put("path", path); put("bytes", bytes); put("reason", reason); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun removeOffline(assetId: String) { writableDatabase.delete("offline", "asset_id = ?", arrayOf(assetId)) }

    // ----- views (for predictions) -----
    fun viewed(assetId: String) {
        writableDatabase.insert("views", null, ContentValues().apply { put("asset_id", assetId); put("at", System.currentTimeMillis()) })
    }
    fun recentlyViewed(sinceMs: Long): List<String> = readableDatabase.rawQuery(
        "SELECT asset_id FROM views WHERE at > ? GROUP BY asset_id ORDER BY MAX(at) DESC LIMIT 200", arrayOf(sinceMs.toString()))
        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    private inline fun tx(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try { db.block(); db.setTransactionSuccessful() } finally { db.endTransaction() }
    }

    companion object {
        @Volatile private var instance: LibraryDb? = null
        fun get(context: Context): LibraryDb =
            instance ?: synchronized(this) { instance ?: LibraryDb(context.applicationContext).also { instance = it } }
    }
}
