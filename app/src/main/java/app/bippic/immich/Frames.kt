package app.bippic.immich

import android.content.Context
import app.bippic.app.FrameLogic
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Photo frames ("Grandparents mode"), both sides:
 *  - a family member's phone: add a frame, choose what it shows and its night hours, link it, change or remove it,
 *    and see the hearts it sent (server: /family/frames…);
 *  - the frame itself (a tablet in "Photo frame" mode): its frame-only key, kept with the Keystore ([crypto.Vault]),
 *    the feed, the photos, and the big heart (server: /family/frameapp/…).
 * The server decides what a frame may show (only what the family TV may show); this only asks and keeps.
 */
object Frames {
    data class Album(val id: String, val name: String)
    data class Frame(val id: Long, val name: String, val place: String, val family: Boolean, val albums: List<Album>,
                     val nightFrom: Int?, val nightTo: Int?, val linked: Boolean, val device: String?, val lastSeen: Long?,
                     val addedBy: String, val mine: Boolean)
    /** How the server is reached: [remote] true when a frame at another house can reach it; else [note] says why not. */
    data class Reach(val access: String, val remote: Boolean, val note: String?)
    data class Added(val id: Long, val name: String, val code: String, val link: String, val expiresAt: Long, val reach: Reach)
    data class Heart(val assetId: String, val frame: String, val at: Long, val taken: Long, val city: String?)

    private val JSON = "application/json".toMediaType()
    // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
    private val client = HomePin.secure(OkHttpClient.Builder()).connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private fun text(s: String?) = s?.takeIf { it.isNotBlank() && it != "null" }

    private fun call(url: String, key: String, method: String, body: JSONObject? = null): String {
        val b = Request.Builder().url(url).header("x-api-key", key)
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "PUT" -> b.put((body ?: JSONObject()).toString().toRequestBody(JSON))
            else -> b.post((body ?: JSONObject()).toString().toRequestBody(JSON))
        }
        return client.newCall(b.build()).execute().use {
            val t = it.body.string()
            if (!it.isSuccessful) throw ImmichException(it.code,
                runCatching { JSONObject(t).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${it.code}")
            t
        }
    }

    // ======================= a family member's phone =======================

    private fun api(context: Context, method: String, path: String, body: JSONObject? = null): String =
        call(Family.get(context).serverUrl + path, Immich.get(context).authHeader().second, method, body)

    private fun reachOf(o: JSONObject?) = Reach(o?.optString("access") ?: "domain", o?.optBoolean("remote") ?: true, text(o?.optString("note")))

    private fun nightOf(o: JSONObject?, k: String): Int? = o?.optJSONObject("night")?.let { if (it.has(k)) it.optInt(k) else null }

    /** The family's frames, and whether a frame at another house can reach the server. Null: the server has no frames yet. */
    fun list(context: Context): Pair<List<Frame>, Reach>? {
        val o = try { JSONObject(api(context, "GET", "/family/frames")) } catch (e: ImmichException) { if (e.code == 404) return null else throw e }
        val a = o.optJSONArray("frames") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { f ->
            val al = f.optJSONArray("albums") ?: JSONArray()
            Frame(f.getLong("id"), f.optString("name"), f.optString("place", "home"), f.optBoolean("family"),
                (0 until al.length()).map { al.getJSONObject(it) }.map { Album(it.optString("id"), it.optString("name")) },
                nightOf(f, "from_min"), nightOf(f, "to_min"), f.optBoolean("linked"), text(f.optString("device")),
                if (f.isNull("last_seen")) null else f.optLong("last_seen"), f.optString("added_by"), f.optBoolean("mine"))
        } to reachOf(o.optJSONObject("reach"))
    }

    fun add(context: Context, name: String, place: String, family: Boolean, albums: List<String>, nightFrom: Int?, nightTo: Int?): Added {
        val body = JSONObject().put("name", name.trim().take(40)).put("place", place).put("family", family)
            .put("albums", JSONArray(albums))
        if (nightFrom != null && nightTo != null) body.put("night_from", nightFrom).put("night_to", nightTo)
        val r = JSONObject(api(context, "POST", "/family/frames", body))
        return Added(r.getLong("id"), r.optString("name"), r.getString("code"), r.getString("link"), r.optLong("expires_at"),
            reachOf(r.optJSONObject("reach")))
    }

    /** Only what is given changes. [nightFrom]/[nightTo] both null with [noNight]: no night hours any more. */
    fun change(context: Context, id: Long, name: String? = null, family: Boolean? = null, albums: List<String>? = null,
               nightFrom: Int? = null, nightTo: Int? = null, noNight: Boolean = false) {
        val body = JSONObject()
        name?.let { body.put("name", it.trim().take(40)) }
        family?.let { body.put("family", it) }
        albums?.let { body.put("albums", JSONArray(it)) }
        if (noNight) body.put("no_night", true) else if (nightFrom != null && nightTo != null) body.put("night_from", nightFrom).put("night_to", nightTo)
        api(context, "PUT", "/family/frames/$id", body)
    }

    /** A new QR code for a tablet (the first one ran out, or a new tablet): (code, link). */
    fun newCode(context: Context, id: Long): Pair<String, String> =
        JSONObject(api(context, "POST", "/family/frames/$id/code", JSONObject())).let { it.getString("code") to it.getString("link") }

    /** Links the TV showing this code (BipPic TV's link screen: bippic-tv://link?…&code=…) as this frame. */
    fun linkTv(context: Context, id: Long, qr: String) {
        val uri = android.net.Uri.parse(qr.trim())
        val code = uri.getQueryParameter("code")
        require(uri.scheme == "bippic-tv" && code != null) { "That's not a BipPic TV code" }
        api(context, "POST", "/family/frames/$id/tv/$code", JSONObject())
    }

    /** Removed: the frame stops at once (its key is deleted on the server). */
    fun remove(context: Context, id: Long) { api(context, "DELETE", "/family/frames/$id") }

    /** The albums of the frames I added follow their new photos (from the backup job). */
    fun refresh(context: Context) { runCatching { api(context, "POST", "/family/frames/refresh", JSONObject()) } }

    /** My albums, to choose what a frame shows. */
    fun myAlbums(context: Context): List<Album> {
        val a = JSONArray(Immich.get(context).get("/api/albums"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Album(it.getString("id"), it.optString("albumName")) }
            .sortedBy { it.name.lowercase() }
    }

    /** Hearts on my photos (60 days), and how many are new since I last looked. */
    fun hearts(context: Context): Pair<List<Heart>, Int> {
        val o = try { JSONObject(api(context, "GET", "/family/frames/hearts")) } catch (e: ImmichException) {
            if (e.code == 404) return emptyList<Heart>() to 0 else throw e
        }
        val a = o.optJSONArray("hearts") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Heart(it.getString("asset_id"), it.optString("frame"), it.optLong("at"), it.optLong("taken"), text(it.optString("city")))
        } to o.optInt("new")
    }

    fun heartsSeen(context: Context) { runCatching { api(context, "POST", "/family/frames/hearts/seen", JSONObject()) } }

    /** "Grandma's TV loved this": the frames that loved one photo, newest first ((frame, at seconds)). */
    fun heartsOn(context: Context, assetId: String): List<Pair<String, Long>> {
        val a = try { JSONArray(api(context, "GET", "/family/frames/hearts/$assetId")) } catch (e: ImmichException) {
            if (e.code == 404) return emptyList() else throw e
        }
        return (0 until a.length()).map { a.getJSONObject(it) }.map { it.optString("frame") to it.optLong("at") }
    }

    // ======================= the frame itself (a tablet in "Photo frame" mode) =======================

    private fun prefs(context: Context) = context.getSharedPreferences("frame", Context.MODE_PRIVATE)
    private fun vault(context: Context) = app.bippic.crypto.Vault(context)
    private fun dir(context: Context) = File(context.filesDir, "frame").apply { mkdirs() }

    /** This device is a photo frame (it has a frame key). */
    fun isFrame(context: Context): Boolean = vault(context).get("frame_key") != null

    fun frameName(context: Context): String = prefs(context).getString("name", "") ?: ""

    /** Scanned the frame's QR code: this device becomes that frame (one use; the server keeps only the key's hash). */
    fun become(context: Context, link: FrameLogic.Link) {
        if (link.fingerprint != null) HomePin.set(link.host, link.fingerprint)
        val body = JSONObject().put("code", link.code).put("device", (android.os.Build.MODEL ?: "tablet").take(50))
        val r = client.newCall(Request.Builder().url("${link.base}/family/frameapp/link").post(body.toString().toRequestBody(JSON)).build())
            .execute().use {
                val t = it.body.string()
                if (!it.isSuccessful) throw ImmichException(it.code,
                    runCatching { JSONObject(t).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${it.code}")
                JSONObject(t)
            }
        vault(context).put("frame_key", r.getString("frame_key").toByteArray())
        prefs(context).edit().putString("server", link.base).putString("name", r.optString("name")).apply()
    }

    /** Leaves frame mode: the key and every kept photo are forgotten on this device. */
    fun leave(context: Context) {
        vault(context).remove("frame_key")
        prefs(context).edit().clear().apply()
        dir(context).deleteRecursively()
    }

    class Removed : Exception("This frame was removed by the family")

    data class Feed(val name: String, val nightFrom: Int?, val nightTo: Int?, val recent: List<FrameLogic.Photo>,
                    val memories: List<FrameLogic.Photo>)

    private fun frameCall(context: Context, method: String, path: String): String {
        val key = vault(context).get("frame_key")?.toString(Charsets.UTF_8) ?: throw Removed()
        val server = prefs(context).getString("server", null) ?: throw Removed()
        return try { call(server + path, key, method) } catch (e: ImmichException) { if (e.code == 401) throw Removed() else throw e }
    }

    private fun parseFeed(t: String): Feed {
        val o = JSONObject(t)
        fun photos(k: String) = (o.optJSONArray(k) ?: JSONArray()).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                FrameLogic.Photo(it.getString("id"), it.optLong("taken"), text(it.optString("city")), it.optBoolean("memory"), it.optBoolean("loved"))
            }
        }
        return Feed(o.optString("name"), nightOf(o, "from_min"), nightOf(o, "to_min"), photos("recent"), photos("memories"))
    }

    /** The feed from the server (kept on the device for offline), or the last one kept. [Removed] when unlinked. */
    fun feed(context: Context): Pair<Feed?, Boolean> {
        val file = File(dir(context), "feed.json")
        return try {
            val t = frameCall(context, "GET", "/family/frameapp/feed")
            runCatching { file.writeText(t) }
            parseFeed(t).also { prefs(context).edit().putString("name", it.name).apply() } to true
        } catch (e: Removed) { throw e } catch (e: Exception) {
            runCatching { parseFeed(file.readText()) }.getOrNull() to false
        }
    }

    /** The photo kept on this device (app-private storage, like the TV's and friends' copies), fetched if needed. */
    fun photo(context: Context, id: String): File? {
        val f = File(dir(context), "$id.jpg")
        if (f.length() > 0) return f
        val key = vault(context).get("frame_key")?.toString(Charsets.UTF_8) ?: return null
        val server = prefs(context).getString("server", null) ?: return null
        return runCatching {
            client.newCall(Request.Builder().url("$server/family/frameapp/photo/$id").header("x-api-key", key).build()).execute().use { r ->
                if (r.code == 401) throw Removed()
                if (!r.isSuccessful) return null
                val tmp = File(f.path + ".part")
                tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
                tmp.renameTo(f); f
            }
        }.getOrElse { if (it is Removed) throw it else null }
    }

    /** Ids of the photos kept on this device. */
    fun kept(context: Context): Set<String> =
        dir(context).listFiles()?.filter { it.name.endsWith(".jpg") && it.length() > 0 }?.map { it.name.removeSuffix(".jpg") }?.toSet().orEmpty()

    /** Keeps only [keep] (the next photos it will play): the rest is deleted from the device. */
    fun forgetExcept(context: Context, keep: Set<String>) {
        dir(context).listFiles()?.filter { it.name.endsWith(".jpg") && it.name.removeSuffix(".jpg") !in keep }?.forEach { it.delete() }
    }

    /** The big heart. Offline: kept and sent when the server answers again. */
    fun heart(context: Context, id: String) {
        val p = prefs(context)
        p.edit().putStringSet("hearts", (p.getStringSet("hearts", emptySet()).orEmpty() + id)).apply()
        sendHearts(context)
    }

    fun sendHearts(context: Context) {
        val p = prefs(context)
        for (id in p.getStringSet("hearts", emptySet()).orEmpty()) {
            val done = try { frameCall(context, "POST", "/family/frameapp/heart/$id"); true }
                catch (e: Removed) { throw e } catch (e: ImmichException) { e.code == 404 }   // not on this frame any more: drop it
                catch (e: Exception) { false }
            if (done) p.edit().putStringSet("hearts", p.getStringSet("hearts", emptySet()).orEmpty() - id).apply()
        }
    }
}
