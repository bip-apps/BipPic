package app.bippic.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * This phone's copy of the library, decrypted (it is the person's own phone), plus what the
 * backup already sent. Keys stay wrapped as the server sent them; they are opened in memory.
 */
class LocalDb(context: Context) : SQLiteOpenHelper(context, "bippic.db", null, 1) {

    data class Album(val id: Long, val name: String, val kind: String, val keyEnc: ByteArray, val keyNonce: ByteArray)

    data class Photo(
        val id: Long, val albumId: Long, val keyEnc: ByteArray, val keyNonce: ByteArray,
        val name: String, val mime: String, val taken: Long, val size: Long,
        val width: Int, val height: Int, val durationMs: Long, val lat: Double?, val lon: Double?,
        val favourite: Boolean, val trashedAt: Long?,
    ) {
        val isVideo get() = mime.startsWith("video/")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE albums (id INTEGER PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL,
            key_enc BLOB NOT NULL, key_nonce BLOB NOT NULL)""")
        db.execSQL("""CREATE TABLE files (id INTEGER PRIMARY KEY, album_id INTEGER NOT NULL,
            key_enc BLOB NOT NULL, key_nonce BLOB NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL,
            taken INTEGER NOT NULL, size INTEGER NOT NULL, w INTEGER NOT NULL, h INTEGER NOT NULL,
            duration INTEGER NOT NULL, lat REAL, lon REAL, favourite INTEGER NOT NULL, trashed_at INTEGER)""")
        db.execSQL("CREATE INDEX files_taken ON files(taken DESC)")
        // MediaStore items already backed up (content uri -> server file id).
        db.execSQL("CREATE TABLE uploaded (uri TEXT PRIMARY KEY, dedup TEXT NOT NULL, file_id INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    // ----- key/value -----

    fun getKv(k: String): String? =
        readableDatabase.rawQuery("SELECT v FROM kv WHERE k = ?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun setKv(k: String, v: String) {
        writableDatabase.insertWithOnConflict("kv", null, ContentValues().apply { put("k", k); put("v", v) },
            SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ----- albums -----

    fun upsertAlbum(a: Album) {
        writableDatabase.insertWithOnConflict("albums", null, ContentValues().apply {
            put("id", a.id); put("name", a.name); put("kind", a.kind); put("key_enc", a.keyEnc); put("key_nonce", a.keyNonce)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteAlbum(id: Long) { writableDatabase.delete("albums", "id = ?", arrayOf(id.toString())) }

    fun album(id: Long): Album? = albums("id = ?", arrayOf(id.toString())).firstOrNull()

    fun albums(where: String? = null, args: Array<String>? = null): List<Album> =
        readableDatabase.query("albums", null, where, args, null, null, "name").use { c ->
            buildList {
                while (c.moveToNext()) add(Album(c.getLong(0), c.getString(1), c.getString(2), c.getBlob(3), c.getBlob(4)))
            }
        }

    // ----- files -----

    fun upsertFile(p: Photo) {
        writableDatabase.insertWithOnConflict("files", null, ContentValues().apply {
            put("id", p.id); put("album_id", p.albumId); put("key_enc", p.keyEnc); put("key_nonce", p.keyNonce)
            put("name", p.name); put("mime", p.mime); put("taken", p.taken); put("size", p.size)
            put("w", p.width); put("h", p.height); put("duration", p.durationMs)
            if (p.lat != null) put("lat", p.lat) else putNull("lat")
            if (p.lon != null) put("lon", p.lon) else putNull("lon")
            put("favourite", if (p.favourite) 1 else 0)
            if (p.trashedAt != null) put("trashed_at", p.trashedAt) else putNull("trashed_at")
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteFile(id: Long) { writableDatabase.delete("files", "id = ?", arrayOf(id.toString())) }

    fun file(id: Long): Photo? = files("id = ?", arrayOf(id.toString())).firstOrNull()

    fun timeline(): List<Photo> = files("trashed_at IS NULL", null)
    fun favourites(): List<Photo> = files("trashed_at IS NULL AND favourite = 1", null)
    fun trash(): List<Photo> = files("trashed_at IS NOT NULL", null)
    fun inAlbum(albumId: Long): List<Photo> = files("trashed_at IS NULL AND album_id = ?", arrayOf(albumId.toString()))
    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM files WHERE trashed_at IS NULL", null)
        .use { it.moveToFirst(); it.getInt(0) }

    private fun files(where: String?, args: Array<String>?): List<Photo> =
        readableDatabase.query("files", null, where, args, null, null, "taken DESC").use { c ->
            buildList {
                while (c.moveToNext()) add(Photo(
                    id = c.getLong(0), albumId = c.getLong(1), keyEnc = c.getBlob(2), keyNonce = c.getBlob(3),
                    name = c.getString(4), mime = c.getString(5), taken = c.getLong(6), size = c.getLong(7),
                    width = c.getInt(8), height = c.getInt(9), durationMs = c.getLong(10),
                    lat = if (c.isNull(11)) null else c.getDouble(11), lon = if (c.isNull(12)) null else c.getDouble(12),
                    favourite = c.getInt(13) == 1, trashedAt = if (c.isNull(14)) null else c.getLong(14),
                ))
            }
        }

    // ----- backup bookkeeping -----

    fun isUploaded(uri: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM uploaded WHERE uri = ?", arrayOf(uri)).use { it.moveToFirst() }

    fun markUploaded(uri: String, dedup: String, fileId: Long) {
        writableDatabase.insertWithOnConflict("uploaded", null, ContentValues().apply {
            put("uri", uri); put("dedup", dedup); put("file_id", fileId)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun uploadedCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM uploaded", null)
        .use { it.moveToFirst(); it.getInt(0) }

    /** Local items whose server copy still exists (safe to remove from the phone). */
    fun uploadedUris(): List<String> = readableDatabase.rawQuery(
        "SELECT u.uri FROM uploaded u JOIN files f ON f.id = u.file_id WHERE f.trashed_at IS NULL", null
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun forgetUploaded(uris: Collection<String>) {
        writableDatabase.beginTransaction()
        try {
            uris.forEach { writableDatabase.delete("uploaded", "uri = ?", arrayOf(it)) }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }
}
