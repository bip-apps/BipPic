package app.bippic.immich

import android.content.Context
import app.bippic.crypto.Vault
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class ImmichException(val code: Int, message: String) : Exception(message)

/**
 * The family's Immich server (v3.1 API, checked against its OpenAPI spec), reached by the most
 * private path that answers: Tailscale (direct at home), then the internet through the tunnel.
 * Signs in once with email + password and keeps only an API key (in the Android Keystore).
 */
class Immich private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("immich", Context.MODE_PRIVATE)
    private val vault = Vault(context)

    enum class Path { TAILSCALE, INTERNET }
    data class Route(val base: String, val path: Path)

    val signedIn: Boolean get() = vault.get("immich_key") != null && prefs.getString("user_id", null) != null
    val userName: String get() = prefs.getString("user_name", "") ?: ""
    val userId: String get() = prefs.getString("user_id", "") ?: ""
    /** How this phone signed in (for the Privacy check): passkey | password | qr; "" if before BipPic noted it. */
    val signInMethod: String get() = prefs.getString("sign_in", "") ?: ""

    /** Addresses to try, in order. Editable in Settings. */
    var tailscaleUrl: String
        get() = prefs.getString("tailscale_url", DEFAULT_TAILSCALE)!!
        set(v) { prefs.edit().putString("tailscale_url", if (v.isBlank()) "" else normalize(v)).apply(); route = null }
    var internetUrls: List<String>
        get() = (prefs.getString("internet_urls", null) ?: DEFAULT_INTERNET.joinToString(" ")).split(" ").filter { it.isNotBlank() }
        set(v) { prefs.edit().putString("internet_urls", v.filter { it.isNotBlank() }.map(::normalize).joinToString(" ")).apply(); route = null }

    /** False until the server's address is known (built in, typed once, or from an invite). */
    val hasAddress: Boolean get() = tailscaleUrl.isNotBlank() || internetUrls.isNotEmpty()

    @Volatile private var route: Route? = null
    @Volatile private var routeCheckedAt = 0L

    /** The best path right now (checked at most every 60 s, or again after a failure). */
    fun route(force: Boolean = false): Route? {
        val now = System.currentTimeMillis()
        if (!force && route != null && now - routeCheckedAt < 60_000) return route
        val candidates = (listOf(Route(tailscaleUrl, Path.TAILSCALE)) + internetUrls.map { Route(it, Path.INTERNET) })
            .filter { it.base.isNotBlank() }
        route = candidates.firstOrNull { ping(it.base) }
        routeCheckedAt = now
        return route
    }

    private fun ping(base: String): Boolean = runCatching {
        quickClient.newCall(Request.Builder().url("$base/api/server/ping").build()).execute().use {
            it.isSuccessful && JSONObject(it.body.string()).optString("res") == "pong"
        }
    }.getOrDefault(false)

    // ---------- sign in ----------

    /** Email + password -> a dedicated API key for this phone. The password is not kept. */
    fun signIn(email: String, password: String) {
        val r = route(force = true) ?: throw ImmichException(0, "Can't reach your server. Check Tailscale or the internet.")
        val login = JSONObject(post(r.base, "/api/auth/login", JSONObject().put("email", email.trim()).put("password", password), auth = null))
        adoptSession(r.base, login, "password")
    }

    /**
     * Turns a fresh Immich session (password or passkey sign-in) into this phone's own API key with
     * only the permissions BipPic needs, then ends the session.
     */
    fun adoptSession(base: String, login: JSONObject, method: String) {
        val token = login.getString("accessToken")
        val device = android.os.Build.MODEL
        val key = JSONObject(post(base, "/api/api-keys", JSONObject()
            .put("name", "BipPic · $device")
            .put("permissions", JSONArray(PERMISSIONS)), auth = "Bearer" to token))
        vault.put("immich_key", key.getString("secret").toByteArray())
        prefs.edit().putString("user_id", login.getString("userId")).putString("user_name", login.getString("name"))
            .putString("user_email", login.getString("userEmail")).putString("sign_in", method).apply()
        runCatching { post(base, "/api/auth/logout", JSONObject(), auth = "Bearer" to token) }   // end the sign-in session
    }

    /**
     * A kid's phone signed in by QR code: the family server made this phone's own key for that kid (no
     * email, no password). Kept like any other key; no sign-in name is stored (a kid has none to show).
     */
    fun adoptKey(key: String, userId: String, name: String) {
        vault.put("immich_key", key.toByteArray())
        prefs.edit().putString("user_id", userId).putString("user_name", name).putString("user_email", "").putString("sign_in", "qr").apply()
        route = null
    }

    fun signOut() {
        vault.remove("immich_key")
        prefs.edit().remove("user_id").remove("user_name").remove("user_email").remove("sign_in").apply()
    }

    private fun apiKey(): String = vault.get("immich_key")?.toString(Charsets.UTF_8) ?: throw ImmichException(401, "Not signed in")
    fun authHeader(): Pair<String, String> = "x-api-key" to apiKey()

    /**
     * A new, read-only key for a TV (looking at photos only: no upload, no changes, no delete).
     * Made with this phone's key, so it can never have more rights than this phone.
     */
    fun createTvKey(tvName: String): String = JSONObject(post("/api/api-keys", JSONObject()
        .put("name", "BipPic TV · $tvName")
        .put("permissions", JSONArray(TV_PERMISSIONS)))).getString("secret")

    // ---------- calls ----------

    fun get(path: String): String = call { base -> request(base, path).get().build() }
    fun post(path: String, body: JSONObject): String =
        call { base -> request(base, path).post(body.toString().toRequestBody(JSON)).build() }
    fun put(path: String, body: JSONObject): String =
        call { base -> request(base, path).put(body.toString().toRequestBody(JSON)).build() }
    fun delete(path: String, body: JSONObject): String =
        call { base -> request(base, path).delete(body.toString().toRequestBody(JSON)).build() }

    fun download(path: String, to: File) {
        val r = route() ?: throw ImmichException(0, "Server not reachable")
        val resp = client.newCall(request(r.base, path).get().build()).execute()
        resp.use {
            if (!it.isSuccessful) throw ImmichException(it.code, "HTTP ${it.code}")
            val tmp = File(to.path + ".part")
            tmp.outputStream().use { out -> it.body.byteStream().copyTo(out) }
            tmp.renameTo(to)
        }
    }

    /** Uploads one original (multipart, as the Immich apps do). Returns (assetId, "created"|"duplicate"). */
    fun upload(file: RequestBody, filename: String, checksum: String, createdAt: String, modifiedAt: String,
               durationMs: Long?, favourite: Boolean): Pair<String, String> {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("assetData", filename, file)
            .addFormDataPart("fileCreatedAt", createdAt)
            .addFormDataPart("fileModifiedAt", modifiedAt)
            .addFormDataPart("filename", filename)
            .addFormDataPart("isFavorite", favourite.toString())
        if (durationMs != null && durationMs > 0) form.addFormDataPart("duration", durationMs.toString())
        val text = call(uploadClient) { base ->
            request(base, "/api/assets").header("x-immich-checksum", checksum).post(form.build()).build()
        }
        val o = JSONObject(text)
        return o.getString("id") to o.getString("status")
    }

    /** The HTTP client for streaming from Immich (videos): same TLS rules, pinned certificate included. */
    val httpClient: OkHttpClient get() = client

    val currentPath: Path? get() = route?.path
    /** The last address that worked (no network call: safe on the main thread). */
    val cachedBase: String get() = route?.base ?: tailscaleUrl

    private fun request(base: String, path: String): Request.Builder =
        Request.Builder().url(base + path).header("x-api-key", apiKey()).header("Accept", "application/json")

    private fun call(c: OkHttpClient = client, build: (String) -> Request): String {
        var r = route() ?: throw ImmichException(0, "Server not reachable")
        repeat(2) { attempt ->
            try {
                c.newCall(build(r.base)).execute().use { resp -> return check(resp) }
            } catch (e: java.io.IOException) {
                if (attempt == 1) throw e
                r = route(force = true) ?: throw e      // the network changed: find another path
            }
        }
        error("unreachable")
    }

    private fun post(base: String, path: String, body: JSONObject, auth: Pair<String, String>?): String {
        val b = Request.Builder().url(base + path).post(body.toString().toRequestBody(JSON))
        if (auth != null) b.header("Authorization", "${auth.first} ${auth.second}")
        return client.newCall(b.build()).execute().use(::check)
    }

    private fun check(resp: Response): String {
        val text = resp.body.string()
        if (!resp.isSuccessful) {
            val msg = runCatching { JSONObject(text).optString("message") }.getOrNull()?.takeIf { it.isNotBlank() }
            throw ImmichException(resp.code, when (resp.code) {
                401 -> "Wrong email or password, or this phone was signed out"
                else -> msg ?: "HTTP ${resp.code}"
            })
        }
        return text
    }

    companion object {
        // Built-in addresses come from the build flavor (app/build.gradle.kts): the "family" build has
        // the household's, the "open" build has none and asks on first launch.
        val DEFAULT_TAILSCALE: String = app.bippic.BuildConfig.PRIVATE_URL
        val DEFAULT_INTERNET: List<String> = app.bippic.BuildConfig.SERVER_URL.split(" ").filter { it.isNotBlank() }

        /** Cloudflare's free plan refuses single uploads above this; bigger files wait for Tailscale. */
        const val INTERNET_UPLOAD_LIMIT = 95L * 1024 * 1024

        // Only what BipPic uses (least privilege).
        private val PERMISSIONS = listOf(
            "asset.read", "asset.view", "asset.download", "asset.upload", "asset.update", "asset.delete",
            "timeline.read", "album.read", "album.create", "albumAsset.create", "person.read", "person.update",
            "memory.read", "user.read", "partner.read", "map.read", "server.about",
            "albumUser.create", "userProfileImage.read",          // send to family members, their photo IDs
            "partner.create", "partner.delete",                 // share with the family TV (read-only), or stop
        )

        /** What a linked TV may do: look, never change. */
        val TV_PERMISSIONS = listOf(
            "asset.read", "asset.view", "asset.download", "timeline.read", "album.read", "person.read",
            "memory.read", "map.read", "user.read", "userProfileImage.read",
        )

        private val JSON = "application/json".toMediaType()
        // Every client here enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
        private val client = HomePin.secure(OkHttpClient.Builder())
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
        private val quickClient = client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(6, TimeUnit.SECONDS).build()
        private val uploadClient = client.newBuilder()
            .writeTimeout(10, TimeUnit.MINUTES).readTimeout(10, TimeUnit.MINUTES).build()

        fun normalize(url: String): String {
            val u = url.trim().trimEnd('/')
            require(!u.startsWith("http://", ignoreCase = true)) { "Addresses must use https://" }
            return if (u.startsWith("https://", ignoreCase = true)) u else "https://$u"
        }

        @Volatile private var instance: Immich? = null
        fun get(context: Context): Immich =
            instance ?: synchronized(this) { instance ?: Immich(context.applicationContext).also { instance = it } }
    }
}
