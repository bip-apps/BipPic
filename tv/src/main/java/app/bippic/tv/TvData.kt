package app.bippic.tv

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One photo or video the family TV may show. [memory]: on the screensaver, a photo from this day in
 * a past year ("On this day").
 */
data class Photo(val id: String, val taken: Long, val isVideo: Boolean, val city: String?, val by: String? = null,
                 val country: String? = null, val geo: Boolean = false, val memory: Boolean = false)

private fun cleanText(s: String) = s.takeIf { it.isNotBlank() && it != "null" }

/** A photo as the server sends it (and as this TV keeps it for "Continue"). */
fun photoOf(o: JSONObject) = Photo(o.getString("id"), o.optLong("taken"), o.optBoolean("video"), cleanText(o.optString("city")),
    cleanText(o.optString("by")), cleanText(o.optString("country")), o.optBoolean("geo"), o.optBoolean("memory"))

fun photoJson(p: Photo): JSONObject = JSONObject().put("id", p.id).put("taken", p.taken).put("video", p.isVideo)
    .put("city", p.city ?: "").put("by", p.by ?: "").put("country", p.country ?: "").put("geo", p.geo)

/**
 * A row on the home screen (On this day, Recent, Favorites, a person, a trip, a year, a place).
 * [place]: the town, for its map. [person]: the family member's id, for their face.
 */
data class Section(val title: String, val kind: String, val photos: List<Photo>, val place: String? = null,
                   val person: String? = null)

/**
 * "Continue" (owner, 2026-11-30): the last slideshow or collection watched on this TV, and the photo
 * where it stopped. Kept on this TV only, like its settings.
 */
class TvContinue(context: Context) {
    private val prefs = context.getSharedPreferences("tv_continue", Context.MODE_PRIVATE)

    data class Entry(val title: String, val photos: List<Photo>, val index: Int, val slideshow: Boolean)

    fun get(): Entry? = runCatching {
        val title = prefs.getString("title", null) ?: return null
        val a = JSONArray(prefs.getString("photos", "[]"))
        val photos = (0 until a.length()).map { photoOf(a.getJSONObject(it)) }
        if (photos.isEmpty()) null
        else Entry(title, photos, prefs.getInt("index", 0).coerceIn(0, photos.size - 1), prefs.getBoolean("slideshow", true))
    }.getOrNull()

    /** A new slideshow or collection starts: remember it (the order it plays in, at most 500 photos). */
    fun start(title: String, photos: List<Photo>, index: Int, slideshow: Boolean) {
        val keep = photos.take(500)
        val a = JSONArray().apply { keep.forEach { put(photoJson(it)) } }
        prefs.edit().putString("title", title).putString("photos", a.toString())
            .putInt("index", index.coerceIn(0, (keep.size - 1).coerceAtLeast(0))).putBoolean("slideshow", slideshow).apply()
    }

    /** The photo on screen now. */
    fun at(index: Int) { prefs.edit().putInt("index", index.coerceAtMost(499)).apply() }
}

/**
 * How this TV shows photos (owner, 2026-11-25), for slideshows and the screensaver alike. Kept on the
 * TV only: each TV can have its own (the kitchen faster than the living room).
 */
class TvSettings(context: Context) {
    private val prefs = context.getSharedPreferences("tv_settings", Context.MODE_PRIVATE)

    /** "kenburns" (slow zoom and drift, crossfade), "fade", "slide", "zoom", "random". */
    var transition: String
        get() = prefs.getString("transition", "kenburns")!!.takeIf { it in TRANSITIONS } ?: "kenburns"
        set(v) = prefs.edit().putString("transition", v).apply()
    /** Seconds each photo stays. */
    var seconds: Int
        get() = prefs.getInt("seconds", 8).takeIf { it in SECONDS } ?: 8
        set(v) = prefs.edit().putInt("seconds", v).apply()
    var shuffle: Boolean
        get() = prefs.getBoolean("shuffle", false)
        set(v) = prefs.edit().putBoolean("shuffle", v).apply()
    /** Place, date and whose photo, over the picture. */
    var captions: Boolean
        get() = prefs.getBoolean("captions", true)
        set(v) = prefs.edit().putBoolean("captions", v).apply()
    /** A small map of where the photo was taken. */
    var map: Boolean
        get() = prefs.getBoolean("map", true)
        set(v) = prefs.edit().putBoolean("map", v).apply()
    /** The time, on the screensaver. */
    var clock: Boolean
        get() = prefs.getBoolean("clock", true)
        set(v) = prefs.edit().putBoolean("clock", v).apply()
    /** Videos play inside slideshows (else only photos). */
    var videos: Boolean
        get() = prefs.getBoolean("videos", true)
        set(v) = prefs.edit().putBoolean("videos", v).apply()
    /** Bip, the family's little robot, announces new photos and memories (a few seconds, then leaves). */
    var bip: Boolean
        get() = prefs.getBoolean("bip", true)
        set(v) = prefs.edit().putBoolean("bip", v).apply()
    /** Bip says it out loud (his own voice), or only shows his bubble. */
    var bipTalks: Boolean
        get() = prefs.getBoolean("bip_talks", true)
        set(v) = prefs.edit().putBoolean("bip_talks", v).apply()

    companion object {
        val TRANSITIONS = listOf("kenburns", "fade", "slide", "zoom", "random")
        val SECONDS = listOf(4, 6, 8, 10, 15, 20, 30, 60)
        fun label(t: String) = when (t) {
            "kenburns" -> "Gentle zoom (Ken Burns)"; "fade" -> "Crossfade"; "slide" -> "Slide"; "zoom" -> "Zoom in"
            else -> "Mix of all"
        }
    }
}

/** This TV's link to the family server: a device token, kept encrypted by the TV's Keystore. */
class TvStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("tv", Context.MODE_PRIVATE)

    var server: String
        get() = prefs.getString("server", DEFAULT_SERVER)!!
        set(v) { prefs.edit().putString("server", v.trimEnd('/')).apply() }

    var name: String
        get() = prefs.getString("name", "TV")!!
        set(v) { prefs.edit().putString("name", v).apply() }

    /** Linked as a photo frame (Family > Photo frames on a phone): [token] is then a frame-only key (FrameMode). */
    var frame: Boolean
        get() = prefs.getBoolean("frame", false)
        set(v) { prefs.edit().putBoolean("frame", v).apply() }

    var token: String?
        get() = prefs.getString("token", null)?.let { runCatching { decrypt(it) }.getOrNull() }
        set(v) { prefs.edit().apply { if (v == null) remove("token") else putString("token", encrypt(v)) }.apply() }

    /** "host fingerprint" of a "Home Wi-Fi only" server's pinned certificate (see [HomePin]), encrypted. */
    var pin: String?
        get() = prefs.getString("pin", null)?.let { runCatching { decrypt(it) }.getOrNull() }
        set(v) { prefs.edit().apply { if (v == null) remove("pin") else putString("pin", encrypt(v)) }.apply() }

    private fun aes(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("bippic-tv", null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder("bippic-tv", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    private fun encrypt(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, aes())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val (iv, ct) = s.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, aes(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)))
    }

    companion object {
        // From the build flavor (tv/build.gradle.kts): empty in the "open" build, which asks on first launch.
        val DEFAULT_SERVER: String = app.bippic.tv.BuildConfig.SERVER_URL.trim().trimEnd('/')
    }
}

class NotLinked : Exception("This TV is not linked any more")

/**
 * The family server, for this TV: the feed (only what the family allows on the TV), pictures and
 * videos (proxied and checked by the server), "Show on TV" requests, the screensaver list.
 */
class TvApi(private val context: Context, private val internet: String, private val token: String?) {
    /** Home Wi-Fi first (direct to the server, HTTPS with its real certificate), else the internet address. */
    val server: String get() = base(internet)

    private fun request(path: String) = Request.Builder().url(server + path).apply { token?.let { header("x-tv-token", it) } }

    private fun get(path: String): String = client.newCall(request(path).build()).execute().use {
        if (it.code == 401) throw NotLinked()
        if (!it.isSuccessful) throw java.io.IOException("HTTP ${it.code}")
        it.body.string()
    }

    private fun post(path: String, body: JSONObject): String = client.newCall(request(path)
        .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use {
        if (!it.isSuccessful) throw java.io.IOException("HTTP ${it.code}")
        it.body.string()
    }

    // ---- linking ----
    fun pairStart(tvName: String): JSONObject = JSONObject(post("/family/tv-pair", JSONObject().put("tv_name", tvName)))
    fun pairStatus(code: String, secret: String): JSONObject = JSONObject(get("/family/tv-pair/$code?secret=$secret"))

    // ---- content ----
    private fun clean(s: String) = cleanText(s)
    private fun photos(a: JSONArray) = (0 until a.length()).map { photoOf(a.getJSONObject(it)) }

    private fun parseFeed(text: String): List<Section> {
        val s = JSONObject(text).getJSONArray("sections")
        return (0 until s.length()).map { s.getJSONObject(it) }
            .map { Section(it.getString("title"), it.getString("kind"), photos(it.getJSONArray("items")), clean(it.optString("place")),
                clean(it.optString("person"))) }
            .filter { it.photos.isNotEmpty() }
    }

    private val feedFile get() = File(context.filesDir, "feed.json")

    /** The last feed seen, so the home screen appears at once (then refreshes). */
    fun cachedFeed(): List<Section>? = runCatching { parseFeed(feedFile.readText()) }.getOrNull()

    fun feed(): List<Section> {
        val text = get("/family/tvapp/feed")
        val parsed = parseFeed(text)
        runCatching { feedFile.writeText(text) }
        return parsed
    }

    fun screensaver(): List<Photo> = photos(JSONObject(get("/family/tvapp/screensaver")).getJSONArray("items"))

    /** What a phone sent with "Show on TV". */
    data class Cast(val ids: List<String>, val slideshow: Boolean, val from: String?)

    fun cast(): Cast? {
        val c = JSONObject(get("/family/tvapp/cast")).optJSONObject("cast") ?: return null
        val ids = c.getJSONArray("asset_ids")
        return Cast((0 until ids.length()).map { ids.getString(it) }, c.optString("mode") == "slideshow",
            clean(c.optString("from"))?.substringBefore(' '))
    }

    fun image(id: String, size: String): File? {
        val out = File(File(context.cacheDir, "img").apply { mkdirs() }, "$size-$id")
        if (out.exists() && out.length() > 0) return out
        return runCatching {
            client.newCall(request("/family/tvapp/asset/$id/$size").build()).execute().use {
                if (!it.isSuccessful) return null
                val tmp = File(out.path + ".part")
                tmp.outputStream().use { o -> it.body.byteStream().copyTo(o) }
                tmp.renameTo(out); out
            }
        }.getOrNull()
    }

    /** A map image drawn by the family server (cached here too); null when there is none. */
    private fun mapImage(name: String, path: String): File? {
        val out = File(File(context.cacheDir, "map").apply { mkdirs() }, name)
        if (out.exists() && out.length() > 0) return out
        return runCatching {
            client.newCall(request(path).build()).execute().use {
                if (!it.isSuccessful) return null
                val tmp = File(out.path + ".part")
                tmp.outputStream().use { o -> it.body.byteStream().copyTo(o) }
                tmp.renameTo(out); out
            }
        }.getOrNull()
    }

    /** Where this photo was taken. */
    fun assetMap(id: String, w: Int = 640, h: Int = 360) = mapImage("a-$id-${w}x$h.png", "/family/tvapp/map/asset/$id?w=$w&h=$h")
    /** A town with all its photos. */
    fun placeMap(city: String, w: Int = 640, h: Int = 360) =
        mapImage("p-${city.hashCode()}-${w}x$h.png", "/family/tvapp/map/place?city=${android.net.Uri.encode(city)}&w=$w&h=$h")

    /** A family member's face for the People row (cut by the server from a photo the TV may show). */
    fun face(personId: String): File? {
        val out = File(File(context.cacheDir, "face").apply { mkdirs() }, personId)
        if (out.exists() && out.length() > 0 && System.currentTimeMillis() - out.lastModified() < 86_400_000) return out
        return runCatching {
            client.newCall(request("/family/tvapp/person/$personId/face").build()).execute().use {
                if (!it.isSuccessful) return null
                val tmp = File(out.path + ".part")
                tmp.outputStream().use { o -> it.body.byteStream().copyTo(o) }
                tmp.renameTo(out); out
            }
        }.getOrNull()
    }

    fun thumb(id: String) = image(id, "thumbnail")
    fun preview(id: String) = image(id, "preview")
    fun videoUrl(id: String) = "$server/family/tvapp/video/$id"
    val headers: Map<String, String> get() = token?.let { mapOf("x-tv-token" to it) }.orEmpty()

    companion object {
        /** BipPic's HTTPS gateway on the home network (bippic-lan), reached by the server's real name. */
        // From the build flavor; all empty in the "open" build (then the TV always uses the internet address).
        val LAN_URL: String = app.bippic.tv.BuildConfig.LAN_URL.trim().trimEnd('/')
        private val LAN_HOST: String = runCatching { java.net.URI(LAN_URL).host }.getOrNull().orEmpty()
        private val LAN_ADDRESS: String = app.bippic.tv.BuildConfig.LAN_ADDRESS.trim()

        /** The server's name points to its home address here, so the certificate is still fully checked. */
        private val homeDns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> =
                if (LAN_HOST.isNotEmpty() && LAN_ADDRESS.isNotEmpty() && hostname == LAN_HOST) listOf(java.net.InetAddress.getByName(LAN_ADDRESS)) else okhttp3.Dns.SYSTEM.lookup(hostname)
        }

        // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]); videos use it too.
        val client: OkHttpClient = HomePin.secure(OkHttpClient.Builder()).connectionSpecs(listOf(ConnectionSpec.MODERN_TLS)).dns(homeDns)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        private val quick = client.newBuilder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).build()

        @Volatile private var chosen: String? = null
        @Volatile private var chosenAt = 0L

        /** Picks the home gateway when it answers (checked at most every 2 minutes), else the internet. */
        fun base(internet: String): String {
            val now = System.currentTimeMillis()
            chosen?.let { if (now - chosenAt < 120_000) return it }
            if (LAN_URL.isEmpty()) return internet.also { chosen = it; chosenAt = now }
            val home = runCatching {
                quick.newCall(Request.Builder().url("$LAN_URL/api/server/ping").build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            return (if (home) LAN_URL else internet).also { chosen = it; chosenAt = now }
        }

        /** True when the TV talks to the server directly over the home Wi-Fi. */
        val direct: Boolean get() = LAN_URL.isNotEmpty() && chosen == LAN_URL
    }
}
