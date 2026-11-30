package app.bippic.immich

import android.content.Context
import android.net.Uri
import app.bippic.library.Item
import app.bippic.library.Library
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * What the family added lately to the shared albums: "Samira added 12 photos to Thanksgiving".
 *
 * Read straight from Immich (v3.4 API, checked against its OpenAPI spec), nothing new on the server:
 *  - GET /api/albums?isShared=true: the shared albums, with when they last changed and who is in them
 *    (albumUsers: the first one is the album's owner);
 *  - GET /api/timeline/buckets?albumId=… and /api/timeline/bucket?albumId=…&timeBucket=…: the album's
 *    photos, with for each one its owner (ownerId) and when it was uploaded (createdAt).
 * Photos from one person in one album, uploaded close together, make one line of the feed.
 * Note: Immich doesn't say when a photo was *added to the album*, only when it was uploaded, so an
 * old photo added to an album today is dated by its upload.
 *
 * Kept 10 minutes in memory and on this phone (cache folder), so the strip and the feed open at once.
 */
object FamilyActivity {
    data class Event(val who: String, val whoId: String, val albumId: String, val albumName: String,
                     val at: Long, val items: List<Item>)

    private const val DAY = 24L * 3600 * 1000
    private const val WINDOW = 30 * DAY             // how far back the feed looks
    private const val BATCH_GAP = 2L * 3600 * 1000  // uploads further apart than this are separate lines
    private const val FRESH = 10L * 60 * 1000       // cache life
    private const val MAX_ALBUMS = 15
    private const val MAX_MONTHS = 8                 // months read per album, newest first

    @Volatile private var memory: Pair<Long, List<Event>>? = null

    /** Newest first. Uses the cache unless [force] or it is older than 10 minutes. Call off the main thread. */
    fun recent(context: Context, force: Boolean = false): List<Event> {
        val now = System.currentTimeMillis()
        memory?.let { (at, list) -> if (!force && now - at < FRESH) return list }
        val file = File(context.cacheDir, "family_activity.json")
        if (!force && file.exists() && now - file.lastModified() < FRESH) {
            runCatching { fromJson(file.readText()) }.getOrNull()?.let { memory = now to it; return it }
        }
        val list = fetch(context, now)
        memory = now to list
        runCatching { file.writeText(toJson(list)) }
        return list
    }

    /** The last result without any network call (empty if none yet). */
    fun cached(context: Context): List<Event> = memory?.second
        ?: runCatching { fromJson(File(context.cacheDir, "family_activity.json").readText()) }.getOrDefault(emptyList())

    private fun fetch(context: Context, now: Long): List<Event> {
        val immich = Immich.get(context)
        val me = immich.userId
        val since = now - WINDOW
        val albums = JSONArray(immich.get("/api/albums?isShared=true")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .map { it to changedAt(it) }
            .filter { (a, changed) -> changed >= since && othersContributed(a, me) }
            .sortedByDescending { it.second }.take(MAX_ALBUMS).map { it.first }

        val events = ArrayList<Event>()
        for (album in albums) {
            val albumId = album.getString("id")
            val albumName = album.optString("albumName").ifBlank { "an album" }
            val names = HashMap<String, String>()
            album.optJSONArray("albumUsers")?.let { u ->
                for (i in 0 until u.length()) u.getJSONObject(i).optJSONObject("user")?.let {
                    names[it.optString("id")] = it.optString("name").substringBefore(' ').ifBlank { "Someone" }
                }
            }
            // (owner, uploaded at, item) for the recent photos of other people.
            val found = ArrayList<Triple<String, Long, Item>>()
            runCatching {
                val buckets = JSONArray(immich.get("/api/timeline/buckets?albumId=$albumId"))
                val keys = (0 until buckets.length()).map { buckets.getJSONObject(it).getString("timeBucket") }
                    .sortedDescending().take(MAX_MONTHS)
                for (key in keys) {
                    val o = JSONObject(immich.get("/api/timeline/bucket?albumId=$albumId&timeBucket=${Uri.encode(key)}"))
                    val ids = o.getJSONArray("id")
                    for (k in 0 until ids.length()) {
                        val owner = o.getJSONArray("ownerId").optString(k)
                        if (owner == me || o.optJSONArray("isTrashed")?.optBoolean(k) == true) continue
                        val uploaded = Library.parseTime(o.getJSONArray("createdAt").optString(k))
                        if (uploaded < since) continue
                        found += Triple(owner, uploaded, itemAt(o, k))
                    }
                }
            }
            // One line per person and upload session.
            found.groupBy { it.first }.forEach { (owner, mine) ->
                var batch = ArrayList<Triple<String, Long, Item>>()
                fun flush() {
                    if (batch.isEmpty()) return
                    events += Event(names[owner] ?: "Someone", owner, albumId, albumName, batch.maxOf { it.second },
                        batch.map { it.third }.sortedByDescending { it.taken })
                    batch = ArrayList()
                }
                mine.sortedByDescending { it.second }.forEach { t ->
                    if (batch.isNotEmpty() && batch.last().second - t.second > BATCH_GAP) flush()
                    batch += t
                }
                flush()
            }
        }
        return events.sortedByDescending { it.at }.take(40)
    }

    /** Every photo of one album, everyone's, newest first (the album's own timeline in Immich). */
    fun albumItems(context: Context, albumId: String): List<Item> {
        val immich = Immich.get(context)
        val buckets = JSONArray(immich.get("/api/timeline/buckets?albumId=$albumId"))
        val out = ArrayList<Item>()
        for (b in 0 until buckets.length()) {
            val key = buckets.getJSONObject(b).getString("timeBucket")
            val o = JSONObject(immich.get("/api/timeline/bucket?albumId=$albumId&timeBucket=${Uri.encode(key)}"))
            val ids = o.getJSONArray("id")
            for (k in 0 until ids.length()) {
                if (o.optJSONArray("isTrashed")?.optBoolean(k) == true) continue
                out += itemAt(o, k)
            }
        }
        return out.sortedByDescending { it.taken }
    }

    /** Photo number [k] of a timeline bucket (Immich sends each field as one array). */
    private fun itemAt(o: JSONObject, k: Int): Item {
        val id = o.getJSONArray("id").getString(k)
        return Item(
            key = "r:$id", assetId = id, localUri = null,
            taken = Library.parseTime(o.getJSONArray("fileCreatedAt").optString(k)),
            isVideo = !o.getJSONArray("isImage").optBoolean(k, true),
            durationMs = o.optJSONArray("duration")?.optLong(k, 0L) ?: 0L,
            favourite = o.optJSONArray("isFavorite")?.optBoolean(k) ?: false,
            city = o.optJSONArray("city")?.optString(k)?.takeIf { it.isNotBlank() && it != "null" },
            offlinePath = null,
            ratio = o.optJSONArray("ratio")?.optDouble(k, 1.0)?.toFloat()?.takeIf { it > 0f } ?: 1f,
        )
    }

    private fun changedAt(a: JSONObject): Long = maxOf(
        Library.parseTime(a.optString("updatedAt")),
        Library.parseTime(a.optString("lastModifiedAssetTimestamp")),
    )

    /** False only when Immich says nobody but me added anything (contributorCounts). */
    private fun othersContributed(a: JSONObject, me: String): Boolean {
        val counts = a.optJSONArray("contributorCounts") ?: return true
        return (0 until counts.length()).map { counts.getJSONObject(it) }
            .any { it.optString("userId") != me && it.optInt("assetCount") > 0 }
    }

    // ---------- cache file ----------

    private fun toJson(list: List<Event>): String = JSONArray().apply {
        list.forEach { e ->
            put(JSONObject().put("who", e.who).put("whoId", e.whoId).put("albumId", e.albumId).put("album", e.albumName)
                .put("at", e.at).put("items", JSONArray().apply {
                    e.items.forEach { i ->
                        put(JSONObject().put("id", i.assetId).put("taken", i.taken).put("video", i.isVideo)
                            .put("ms", i.durationMs).put("fav", i.favourite).put("city", i.city ?: "").put("ratio", i.ratio.toDouble()))
                    }
                }))
        }
    }.toString()

    private fun fromJson(text: String): List<Event> {
        val a = JSONArray(text)
        return (0 until a.length()).map { a.getJSONObject(it) }.map { e ->
            val its = e.getJSONArray("items")
            Event(e.getString("who"), e.getString("whoId"), e.getString("albumId"), e.getString("album"), e.getLong("at"),
                (0 until its.length()).map { its.getJSONObject(it) }.map { i ->
                    val id = i.getString("id")
                    Item("r:$id", id, null, i.getLong("taken"), i.getBoolean("video"), i.getLong("ms"), i.getBoolean("fav"),
                        i.getString("city").ifBlank { null }, null, i.getDouble("ratio").toFloat())
                })
        }
    }
}
