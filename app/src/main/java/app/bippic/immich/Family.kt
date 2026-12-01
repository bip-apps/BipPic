package app.bippic.immich

import android.content.Context
import android.net.Uri
import android.util.Base64
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Passkey sign-in (Immich OAuth through Pocket ID, with PKCE) and the family service on the
 * BipPic server (invites, join requests, approvals, roles).
 */
class Family private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)
    private val immich get() = Immich.get(context)

    /** Where the family service answers (the join links and /family API). */
    var serverUrl: String
        get() = prefs.getString("server", null)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_SERVER.ifBlank { immich.internetUrls.firstOrNull() ?: "" }
        set(v) { prefs.edit().putString("server", Immich.normalize(v)).apply() }

    /** admin | adult | kid, refreshed on each app start. */
    val role: String get() = prefs.getString("role", "adult")!!
    val isAdmin get() = role == "admin"
    /** The admin's invite can offer "Photos and videos" (the server is linked to BipPlay). */
    val canInviteVideos: Boolean get() = prefs.getBoolean("can_invite_videos", false)
    val isKid get() = role == "kid"

    // ---------- passkey sign-in (Immich OAuth + PKCE) ----------

    /** Starts the sign-in: returns the page to open in the browser (Pocket ID asks for the passkey). */
    fun startPasskeySignIn(): String {
        val route = immich.route(force = true) ?: throw ImmichException(0, "Can't reach your server")
        val verifier = b64url(ByteArray(32).also { SecureRandom().nextBytes(it) })
        val state = b64url(ByteArray(16).also { SecureRandom().nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        prefs.edit().putString("pkce_verifier", verifier).putString("pkce_state", state).putString("pkce_base", route.base).apply()
        val body = JSONObject().put("redirectUri", REDIRECT).put("state", state).put("codeChallenge", challenge)
        val resp = http(Request.Builder().url("${route.base}/api/oauth/authorize").post(body.toString().toRequestBody(JSON)).build())
        return JSONObject(resp).getString("url")
    }

    /** Finishes the sign-in with the address the browser came back with. */
    fun finishPasskeySignIn(callback: Uri) {
        val state = prefs.getString("pkce_state", null) ?: throw ImmichException(0, "Sign-in expired, try again")
        val verifier = prefs.getString("pkce_verifier", null)!!
        val base = prefs.getString("pkce_base", null)!!
        if (callback.getQueryParameter("state") != state) throw ImmichException(0, "Sign-in mismatch, try again")
        prefs.edit().remove("pkce_state").remove("pkce_verifier").apply()
        val body = JSONObject().put("url", callback.toString()).put("state", state).put("codeVerifier", verifier)
        val login = JSONObject(http(Request.Builder().url("$base/api/oauth/callback").post(body.toString().toRequestBody(JSON)).build()))
        immich.adoptSession(base, login)
    }

    // ---------- joining with an invite (new person, not signed in yet) ----------

    /** The invite page link or the app link (bippic://join?...) from the QR code, see [JoinLink]. */
    fun parseInvite(text: String): JoinLink.Join? = JoinLink.parse(text)

    /**
     * After the person said OK to "Join the circle at …?" (not signed in): this phone now talks to
     * that server, and for a "Home Wi-Fi only" one trusts exactly the certificate the invite names.
     */
    fun useServerOf(join: JoinLink.Join) {
        if (join.fingerprint != null) HomePin.set(join.host, join.fingerprint)
        val known = (listOf(immich.tailscaleUrl) + immich.internetUrls).mapNotNull { HomePin.hostOf(it) }
        if (join.host !in known) {
            // Another server than the built-in or typed one: only the invite's address from now on.
            immich.tailscaleUrl = ""
            immich.internetUrls = listOf(join.base)
        }
        serverUrl = join.base
    }

    fun requestToJoin(join: JoinLink.Join, name: String, email: String): String {
        val body = JSONObject().put("name", name.trim()).put("email", email.trim())
        val r = JSONObject(http(Request.Builder().url("${join.base}/join/${join.code}").post(body.toString().toRequestBody(JSON)).build()))
        prefs.edit().putString("join_base", join.base).putLong("join_id", r.getLong("request_id"))
            .putString("join_secret", r.getString("secret")).putString("join_email", email.trim()).apply()
        // A circle invite (photos and videos): BipPlay's own link, for "Also join videos in BipPlay".
        val videos = r.optString("videos_link").takeIf { it.startsWith("bipplay://invite?") }
        prefs.edit().putString("videos_link", videos).putString("videos_page", videos?.let { "${join.base}/join/${join.code}" }).apply()
        serverUrl = join.base
        // A build without a built-in server learns it from the invite (BipPic and Immich share it).
        if (!immich.hasAddress) immich.internetUrls = listOf(join.base)
        return r.getString("status")
    }

    val pendingJoin: Boolean get() = prefs.contains("join_secret")
    /** The request waiting is a kid's sign-in code (no email): once approved, the phone signs in by itself. */
    val pendingKid: Boolean get() = prefs.getBoolean("join_kid", false)

    // ---------- a kid's sign-in QR code (no email, no password, no passkey) ----------

    /** What the scanned code is, before asking anything: (a kid's sign-in code?, the name it is for). */
    fun inviteAbout(join: JoinLink.Join): Pair<Boolean, String> {
        val r = JSONObject(http(Request.Builder().url("${join.base}/join/${join.code}/about").get().build()))
        return r.optBoolean("kid") to r.optString("name")
    }

    /**
     * Signs this phone in as the kid the code is for (server: POST /join/{code}/kid): the server hands
     * this phone its own key for that kid, once. "signed_in", or "pending" when an adult other than the
     * admin made the code (then [finishKidJoin] once the admin approved).
     */
    fun redeemKid(join: JoinLink.Join): String {
        val body = JSONObject().put("device", android.os.Build.MODEL ?: "phone")
        val r = JSONObject(http(Request.Builder().url("${join.base}/join/${join.code}/kid").post(body.toString().toRequestBody(JSON)).build()))
        serverUrl = join.base
        if (!immich.hasAddress) immich.internetUrls = listOf(join.base)
        val videos = r.optString("videos_link").takeIf { it.startsWith("bipplay://invite?") }
        prefs.edit().putString("videos_link", videos).putString("videos_page", videos?.let { "${join.base}/join/${join.code}" }).apply()
        return if (r.getString("status") == "signed_in") {
            immich.adoptKey(r.getString("key"), r.getString("user_id"), r.optString("name"))
            "signed_in"
        } else {
            prefs.edit().putString("join_base", join.base).putLong("join_id", r.getLong("request_id"))
                .putString("join_secret", r.getString("secret")).putString("join_email", "").putBoolean("join_kid", true).apply()
            "pending"
        }
    }

    /** A kid's code that waited for the admin, now approved: this phone gets its key and signs in. */
    fun finishKidJoin() {
        val base = prefs.getString("join_base", null) ?: throw ImmichException(0, "No request to finish")
        val id = prefs.getLong("join_id", 0)
        val secret = prefs.getString("join_secret", null) ?: throw ImmichException(0, "No request to finish")
        val body = JSONObject().put("secret", secret).put("device", android.os.Build.MODEL ?: "phone")
        val r = JSONObject(http(Request.Builder().url("$base/join/requests/$id/kid").post(body.toString().toRequestBody(JSON)).build()))
        immich.adoptKey(r.getString("key"), r.getString("user_id"), r.optString("name"))
        forgetJoin()
    }

    /** BipPlay's invite link from a circle invite (null = none, or already opened). */
    val videosLink: String? get() = prefs.getString("videos_link", null)
    /** The invite page, to get BipPlay when it isn't installed yet. */
    val videosPage: String? get() = prefs.getString("videos_page", null)
    fun videosOpened() { prefs.edit().remove("videos_link").remove("videos_page").apply() }
    val joinEmail: String get() = prefs.getString("join_email", "") ?: ""

    /** (status, passkey setup link when approved). */
    fun joinStatus(): Pair<String, String?> {
        val base = prefs.getString("join_base", null) ?: return "none" to null
        val id = prefs.getLong("join_id", 0)
        val secret = prefs.getString("join_secret", null) ?: return "none" to null
        val r = JSONObject(http(Request.Builder().url("$base/join/requests/$id?secret=${Uri.encode(secret)}").get().build()))
        return r.getString("status") to r.optString("setup_url").takeIf { it.isNotBlank() }
    }

    /**
     * "Home Wi-Fi only" circle (no passkeys): the approved person chooses their password, once
     * (server: POST /join/requests/{id}/password). Returns the email to sign in with.
     */
    fun choosePassword(password: String): String {
        val base = prefs.getString("join_base", null) ?: throw ImmichException(0, "No request to finish")
        val id = prefs.getLong("join_id", 0)
        val secret = prefs.getString("join_secret", null) ?: throw ImmichException(0, "No request to finish")
        val body = JSONObject().put("secret", secret).put("password", password)
        val r = JSONObject(http(Request.Builder().url("$base/join/requests/$id/password").post(body.toString().toRequestBody(JSON)).build()))
        return r.optString("email").ifBlank { joinEmail }
    }

    fun joinFinished() {
        val base = prefs.getString("join_base", null) ?: return
        val id = prefs.getLong("join_id", 0)
        val secret = prefs.getString("join_secret", null) ?: return
        runCatching { http(Request.Builder().url("$base/join/requests/$id/done?secret=${Uri.encode(secret)}").post(ByteArray(0).toRequestBody()).build()) }
        prefs.edit().remove("join_base").remove("join_id").remove("join_secret").remove("join_kid").apply()
    }

    fun forgetJoin() { prefs.edit().remove("join_base").remove("join_id").remove("join_secret").remove("join_kid").apply() }

    // ---------- the family (signed in) ----------

    /** [noEmail]: a kid who signs in by QR code (no email, no password; [email] is then empty). */
    data class Member(val id: String, val name: String, val email: String, val role: String, val noEmail: Boolean = false)
    /** [existingAccount]: they already have photos here; approving links that account. [noEmail]: a kid's sign-in code. */
    data class JoinRequest(val id: Long, val name: String, val email: String, val role: String, val invitedBy: String?,
                           val existingAccount: Boolean = false, val noEmail: Boolean = false)
    /** A phone signed in as a kid with no email (the admin can sign it out alone). */
    data class Phone(val id: Long, val name: String, val since: Long)

    fun refreshRole(): String {
        val r = JSONObject(api("GET", "/family/me"))
        prefs.edit().putString("role", r.getString("role")).putBoolean("can_invite_videos", r.optBoolean("can_invite_videos")).apply()
        return r.getString("role")
    }

    fun members(): List<Member> = JSONArray(api("GET", "/family/members")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Member(it.getString("id"), it.getString("name"), it.optString("email"), it.getString("role"), it.optBoolean("no_email")) }
    }

    fun requests(): List<JoinRequest> = if (!isAdmin) emptyList() else JSONArray(api("GET", "/family/requests")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            JoinRequest(it.getLong("id"), it.getString("name"), it.getString("email"), it.getString("role"),
                it.optString("invited_by").takeIf { s -> s.isNotBlank() && s != "null" }, it.optBoolean("existing_account"),
                it.optBoolean("no_email"))
        }
    }

    /**
     * [qrLink]: the one QR code for everyone (invite page, plus `#fp=` for a "Home Wi-Fi only" server);
     * [url]: the invite page, to send; [appLink]: opens BipPic directly (bippic://join?...).
     * [videos]: a circle invite (the same QR code also offers BipPlay); [videosProblem]: asked for
     * videos, but BipPlay couldn't be reached, so it's for photos only (the server's reason).
     */
    data class Invite(val url: String, val qrLink: String, val appLink: String, val approved: Boolean,
                      val videos: Boolean = false, val videosProblem: String? = null, val noEmail: Boolean = false)

    /**
     * [videos]: "Photos and videos" (admin, BipPlay linked); [age]: a kid's age, for BipPlay's kids mode;
     * [noEmail]: a kid's sign-in QR code (their phone scans it and is signed in: no email, no password).
     */
    fun invite(name: String, role: String, videos: Boolean = false, age: Int? = null, noEmail: Boolean = false): Invite {
        val body = JSONObject().put("name", name.trim()).put("role", role)
        if (videos) body.put("videos", true)
        if (videos && role == "kid" && age != null) body.put("age", age)
        if (noEmail && role == "kid") body.put("no_email", true)
        return inviteOf(JSONObject(api("POST", "/family/invites", body)))
    }

    /** Admin: a new sign-in QR code for a kid with no email (a new phone, the same account). */
    fun kidSignInCode(memberId: String): Invite = inviteOf(JSONObject(api("POST", "/family/members/$memberId/sign-in-code", JSONObject())))

    /** Admin: the phones signed in as this kid. */
    fun phones(memberId: String): List<Phone> = JSONArray(api("GET", "/family/members/$memberId/phones")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Phone(it.getLong("id"), it.optString("name"), it.optLong("since")) }
    }

    /** Admin: signs one of the kid's phones out (lost or given away); the others stay signed in. */
    fun signOutPhone(memberId: String, phoneId: Long) { api("DELETE", "/family/members/$memberId/phones/$phoneId") }

    private fun inviteOf(r: JSONObject): Invite {
        val url = r.getString("url")
        // An older server has no app_link: built here from the page link (plus this phone's own pin, if any).
        val parsed = JoinLink.parse(url)?.let { it.copy(fingerprint = HomePin.pinForUrl(it.base)) }
        val appLink = r.optString("app_link").takeIf { it.startsWith("bippic://join") }
            ?: parsed?.let { JoinLink.appLink(it) } ?: url
        val qrLink = r.optString("qr_link").takeIf { it.startsWith("https://") }
            ?: parsed?.let { JoinLink.qrLink(it) } ?: url
        return Invite(url, qrLink, appLink, r.getBoolean("approved"), r.optBoolean("videos"),
            r.optString("videos_problem").takeIf { it.isNotBlank() && it != "null" }, r.optBoolean("no_email"))
    }

    /**
     * Links this person to a TV from the QR code it shows (bippic-tv://link?server=…&code=…):
     * makes a read-only key and hands it to the TV through the family server. Returns the TV's name.
     */
    fun linkTv(qr: String): String {
        val uri = android.net.Uri.parse(qr.trim())
        val code = uri.getQueryParameter("code")
        require(uri.scheme == "bippic-tv" && code != null) { "That's not a BipPic TV code" }
        val server = uri.getQueryParameter("server")?.let { Immich.normalize(it) } ?: serverUrl
        val b = Request.Builder().url("$server/family/tv/$code").header("x-api-key", immich.authHeader().second)
            .post(JSONObject().toString().toRequestBody(JSON)).build()
        return JSONObject(http(b)).optString("tv", "the TV")
    }

    fun approve(id: Long) { api("POST", "/family/requests/$id/approve", JSONObject()) }
    fun refuse(id: Long) { api("POST", "/family/requests/$id/refuse", JSONObject()) }
    fun setRole(memberId: String, role: String) { api("PUT", "/family/members/$memberId", JSONObject().put("role", role)) }
    fun remove(memberId: String) { api("DELETE", "/family/members/$memberId") }

    private fun api(method: String, path: String, body: JSONObject? = null): String {
        val b = Request.Builder().url(serverUrl + path).header("x-api-key", immich.authHeader().second)
        val rb = body?.toString()?.toRequestBody(JSON)
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            "PUT" -> b.put(rb!!)
            else -> b.post(rb ?: ByteArray(0).toRequestBody())
        }
        return http(b.build())
    }

    private fun http(req: Request): String = client.newCall(req).execute().use { resp ->
        val text = resp.body.string()
        if (!resp.isSuccessful) {
            val msg = runCatching { JSONObject(text).optString("detail").ifBlank { JSONObject(text).optString("message") } }.getOrNull()
            throw ImmichException(resp.code, msg?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}")
        }
        text
    }

    companion object {
        const val REDIRECT = "bippic://oauth-callback"
        // From the build flavor: empty in the "open" build (the address is asked on first launch).
        val DEFAULT_SERVER: String = app.bippic.BuildConfig.SERVER_URL.split(" ").firstOrNull { it.isNotBlank() } ?: ""
        private val JSON = "application/json".toMediaType()
        // Enforces a pinned certificate for a "Home Wi-Fi only" server ([HomePin]).
        private val client = HomePin.secure(OkHttpClient.Builder()).connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

        private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        @Volatile private var instance: Family? = null
        fun get(context: Context): Family =
            instance ?: synchronized(this) { instance ?: Family(context.applicationContext).also { instance = it } }
    }
}
