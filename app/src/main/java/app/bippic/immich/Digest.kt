package app.bippic.immich

import android.content.Context
import app.bippic.app.DigestWords
import app.bippic.library.Item
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * The weekly family digest ("This week in our family"), made by the family server from the family TV set only
 * (server: digest.py). This asks for it, keeps the last answer in memory, and fetches its pictures through the
 * server (the photos of other members aren't reachable with this phone's own key; the server checks each one
 * was in this person's digest). Nothing goes anywhere but the family server.
 */
object Digest {
    // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
    private val client = HomePin.secure(OkHttpClient.Builder()).connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    @Volatile var last: DigestWords.Digest? = null
        private set

    /** Minutes east of UTC, so the server's week ends on Sunday 18:00 here. */
    private fun tz(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000

    private fun call(context: Context, method: String, path: String): Response {
        val b = Request.Builder().url(Family.get(context).serverUrl + path).header("x-api-key", Immich.get(context).authHeader().second)
        if (method == "POST") b.post(ByteArray(0).toRequestBody()) else b.get()
        return client.newCall(b.build()).execute().use { Response(it.code, it.body.string()) }
    }

    private class Response(val code: Int, val text: String)

    private fun read(r: Response): DigestWords.Digest? {
        if (r.code == 404) return null                     // an older family server: no digest yet
        if (r.code !in 200..299) throw ImmichException(r.code,
            runCatching { JSONObject(r.text).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${r.code}")
        return parse(JSONObject(r.text)).also { last = it }
    }

    /** This week's digest (Sunday 18:00 to Sunday 18:00, local time). Null: the server has none. */
    fun week(context: Context): DigestWords.Digest? = read(call(context, "GET", "/family/digest?tz=${tz()}"))

    /** On demand: the 7 days up to now. */
    fun upToNow(context: Context): DigestWords.Digest? = read(call(context, "POST", "/family/digest/now?tz=${tz()}"))

    private fun text(s: String?) = s?.takeIf { it.isNotBlank() && it != "null" }

    fun parse(o: JSONObject): DigestWords.Digest {
        fun photos(k: String) = (o.optJSONArray(k) ?: JSONArray()).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { p ->
                val why = p.optJSONArray("why") ?: JSONArray()
                DigestWords.Photo(p.getString("id"), p.optLong("taken"), text(p.optString("city")), p.optDouble("ratio", 1.0).toFloat(),
                    text(p.optString("by")), (0 until why.length()).map { why.optString(it) }, p.optInt("years_ago"))
            }
        }
        fun intOrNull(k: String): Int? = if (o.isNull(k) || !o.has(k)) null else o.optInt(k)
        fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
        val by = o.optJSONArray("by")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }
            .map { DigestWords.Person(it.optString("name"), it.optInt("count")) } }
        val hearts = o.optJSONObject("hearts")?.let { DigestWords.Hearts(it.optInt("total"), it.optInt("mine"), strings(it.optJSONArray("frames"))) }
        val joined = o.optJSONObject("joined") ?: JSONObject()
        return DigestWords.Digest(o.optString("kind", "week"), o.optString("audience") == "kid", o.optLong("from"), o.optLong("to"),
            o.optBoolean("empty"), text(o.optString("cover")), photos("highlights"), photos("memories"), intOrNull("photos"),
            intOrNull("videos"), intOrNull("people"), by, hearts, strings(joined.optJSONArray("members")),
            strings(joined.optJSONArray("frames")), text(o.optString("message")))
    }

    /** A digest picture, kept in the app's private cache. [size]: thumbnail | preview. */
    fun picture(context: Context, id: String, size: String = "thumbnail"): File? {
        val out = File(File(context.cacheDir, "digest-$size").apply { mkdirs() }, "$id.img")
        if (out.length() > 0) return out
        return runCatching {
            val b = Request.Builder().url(Family.get(context).serverUrl + "/family/digest/photo/$id?size=$size")
                .header("x-api-key", Immich.get(context).authHeader().second).build()
            client.newCall(b).execute().use { r ->
                if (!r.isSuccessful) return null
                val tmp = File(out.path + ".part")
                tmp.outputStream().use { r.body.byteStream().copyTo(it) }
                tmp.renameTo(out); out
            }
        }.getOrNull()
    }

    /** Ready for the slideshow: each photo's preview fetched first (the slideshow reads [Item.offlinePath]). */
    fun items(context: Context, photos: List<DigestWords.Photo>): List<Item> = photos.mapNotNull { p ->
        val f = picture(context, p.id, "preview") ?: picture(context, p.id) ?: return@mapNotNull null
        Item("digest:${p.id}", p.id, null, p.taken, false, 0, false, p.city, f.path, p.ratio)
    }

    // ---- the Sunday evening note (Settings > Weekly family digest) ----

    private fun prefs(context: Context) = context.getSharedPreferences("digest", Context.MODE_PRIVATE)

    fun noteOn(context: Context): Boolean =
        prefs(context).getBoolean("notify", DigestWords.defaultOn(runCatching { Family.get(context).isKid }.getOrDefault(false)))

    fun setNoteOn(context: Context, on: Boolean) { prefs(context).edit().putBoolean("notify", on).apply() }

    fun lastNoted(context: Context): Long = prefs(context).getLong("last_to", 0)
    fun setLastNoted(context: Context, to: Long) { prefs(context).edit().putLong("last_to", to).apply() }
}
