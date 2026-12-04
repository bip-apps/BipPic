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
        immich.adoptSession(base, login, "passkey")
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

    /** What a scanned invite is: a kid's sign-in code, a friend invite (circles), or a normal invite. */
    data class InviteKind(val kid: Boolean, val friend: Boolean, val name: String)

    /** What the scanned code is, before asking anything (the name it is for). */
    fun inviteAbout(join: JoinLink.Join): InviteKind {
        val r = JSONObject(http(Request.Builder().url("${join.base}/join/${join.code}/about").get().build()))
        return InviteKind(r.optBoolean("kid"), r.optBoolean("friend"), r.optString("name"))
    }

    // ---------- a friend (circles, public build): not in the family, sees only what's shared with Friends ----------

    /** This phone is signed in as a friend (a BipPic-only key from the server; no Immich account at all). */
    val isFriend: Boolean get() = linkVault.get("friend_key") != null
    /** The friend's own name, and the first name of who invited them. */
    val friendName: String get() = prefs.getString("friend_name", "") ?: ""
    val friendFrom: String get() = prefs.getString("friend_from", "") ?: ""
    /** The request waiting is a friend invite an adult made: once approved, the phone signs in by itself. */
    val pendingFriend: Boolean get() = prefs.getBoolean("join_friend", false)

    private fun adoptFriend(r: JSONObject, base: String) {
        linkVault.put("friend_key", r.getString("friend_key").toByteArray())
        prefs.edit().putString("friend_name", r.optString("name")).putString("friend_from", r.optString("from")).apply()
        serverUrl = base
        if (!immich.hasAddress) immich.internetUrls = listOf(base)
    }

    /**
     * Signs this phone in as the friend the invite is for (server: POST /join/{code}/friend): "signed_in", or
     * "pending" when an adult other than the admin made the invite (then [finishFriendJoin] once approved).
     */
    fun redeemFriend(join: JoinLink.Join): String {
        val body = JSONObject().put("device", android.os.Build.MODEL ?: "phone")
        val r = JSONObject(http(Request.Builder().url("${join.base}/join/${join.code}/friend").post(body.toString().toRequestBody(JSON)).build()))
        return if (r.getString("status") == "signed_in") { adoptFriend(r, join.base); "signed_in" } else {
            serverUrl = join.base
            prefs.edit().putString("join_base", join.base).putLong("join_id", r.getLong("request_id"))
                .putString("join_secret", r.getString("secret")).putString("join_email", "").putBoolean("join_friend", true).apply()
            "pending"
        }
    }

    /** A friend invite that waited for the admin, now approved: this phone gets its friend key. */
    fun finishFriendJoin() {
        val base = prefs.getString("join_base", null) ?: throw ImmichException(0, "No request to finish")
        val id = prefs.getLong("join_id", 0)
        val secret = prefs.getString("join_secret", null) ?: throw ImmichException(0, "No request to finish")
        val body = JSONObject().put("secret", secret).put("device", android.os.Build.MODEL ?: "phone")
        adoptFriend(JSONObject(http(Request.Builder().url("$base/join/requests/$id/friend").post(body.toString().toRequestBody(JSON)).build())), base)
        forgetJoin()
    }

    /** Signs this phone out as a friend (and forgets the copies it kept to show). */
    fun friendSignOut() {
        linkVault.remove("friend_key")
        prefs.edit().remove("friend_name").remove("friend_from").apply()
        java.io.File(context.cacheDir, "friend").deleteRecursively()
    }

    data class SharedAlbum(val id: Long, val title: String, val from: String, val count: Int, val updatedAt: Long,
                           val expiresAt: Long?, val download: Boolean, val comments: Boolean, val cover: Int?)
    data class SharedPhoto(val n: Int, val width: Int, val height: Int, val date: String?, val place: String?,
                           val likes: Int, val liked: Boolean)
    data class Comment(val by: String, val friend: Boolean, val text: String, val at: Long)
    data class SharedAlbumDetail(val album: SharedAlbum, val photos: List<SharedPhoto>, val comments: List<Comment>)

    private fun friendCall(method: String, path: String, body: JSONObject? = null): String {
        val key = linkVault.get("friend_key")?.toString(Charsets.UTF_8) ?: throw ImmichException(401, "Not signed in")
        val b = Request.Builder().url(serverUrl + path).header("x-api-key", key)
        if (method == "POST") b.post((body ?: JSONObject()).toString().toRequestBody(JSON)) else b.get()
        return http(b.build())
    }

    private fun sharedAlbumOf(o: JSONObject) = SharedAlbum(o.getLong("id"), o.optString("title"), o.optString("from"),
        o.optInt("count"), o.optLong("updated_at"), if (o.isNull("expires_at")) null else o.optLong("expires_at"),
        o.optBoolean("download"), o.optBoolean("comments"), if (o.isNull("cover")) null else o.optInt("cover"))

    private fun commentsOf(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map {
        Comment(it.optString("by"), it.optBoolean("friend"), it.optString("text"), it.optLong("at"))
    }

    /** A friend: what's shared with them, newest first. */
    fun sharedAlbums(): List<SharedAlbum> {
        val list = JSONArray(friendCall("GET", "/friends/albums")).let { a -> (0 until a.length()).map { sharedAlbumOf(a.getJSONObject(it)) } }
        // Copies of shares that ended are forgotten on this phone too.
        val keep = list.map { it.id.toString() }.toSet()
        java.io.File(context.cacheDir, "friend").listFiles()?.filter { it.name.substringBefore('_') !in keep }?.forEach { it.delete() }
        return list
    }

    fun sharedAlbum(id: Long): SharedAlbumDetail {
        val o = JSONObject(friendCall("GET", "/friends/albums/$id"))
        val items = o.getJSONArray("items")
        return SharedAlbumDetail(sharedAlbumOf(o), (0 until items.length()).map { items.getJSONObject(it) }.map {
            SharedPhoto(it.getInt("n"), it.optInt("width"), it.optInt("height"), it.optString("date").takeIf { s -> s.isNotBlank() && s != "null" },
                it.optString("place").takeIf { s -> s.isNotBlank() && s != "null" }, it.optInt("likes"), it.optBoolean("liked"))
        }, commentsOf(o.optJSONArray("comments")))
    }

    /** One shared copy, kept in this app's private cache (never in the phone's gallery). */
    fun sharedPhoto(id: Long, n: Int): java.io.File {
        val dir = java.io.File(context.cacheDir, "friend").apply { mkdirs() }
        val f = java.io.File(dir, "${id}_$n.jpg")
        if (f.length() > 0) return f
        val key = linkVault.get("friend_key")?.toString(Charsets.UTF_8) ?: throw ImmichException(401, "Not signed in")
        client.newCall(Request.Builder().url("$serverUrl/friends/albums/$id/p/$n.jpg").header("x-api-key", key).build()).execute().use { r ->
            if (!r.isSuccessful) throw ImmichException(r.code, "HTTP ${r.code}")
            val tmp = java.io.File(dir, "${id}_$n.part")
            tmp.outputStream().use { out -> r.body.byteStream().copyTo(out) }
            tmp.renameTo(f)
        }
        return f
    }

    /** Saves one shared photo to the phone's Pictures/BipPic (only when the sharer allowed downloads: the server checks). */
    fun saveSharedPhoto(id: Long, n: Int) {
        val key = linkVault.get("friend_key")?.toString(Charsets.UTF_8) ?: throw ImmichException(401, "Not signed in")
        val bytes = client.newCall(Request.Builder().url("$serverUrl/friends/albums/$id/p/$n.jpg?download=1").header("x-api-key", key).build())
            .execute().use { r ->
                if (!r.isSuccessful) throw ImmichException(r.code, runCatching { JSONObject(r.body.string()).optString("detail") }.getOrNull() ?: "HTTP ${r.code}")
                r.body.bytes()
            }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "BipPic-$id-$n.jpg")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/BipPic")
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw ImmichException(0, "Couldn't save")
        context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
    }

    /** Toggles this friend's like on one photo: (liked, how many likes). */
    fun likeShared(id: Long, n: Int): Pair<Boolean, Int> =
        JSONObject(friendCall("POST", "/friends/albums/$id/p/$n/like")).let { it.optBoolean("liked") to it.optInt("likes") }

    fun commentShared(id: Long, text: String) { friendCall("POST", "/friends/albums/$id/comments", JSONObject().put("text", text.take(280))) }

    // ---------- the family's friends, and sharing with them (adults and the admin) ----------

    data class FriendInfo(val id: String, val name: String, val invitedBy: String, val since: Long, val phones: Int, val canRemove: Boolean)

    /** The family's friends (empty on a server without circles). */
    fun friends(): List<FriendInfo> {
        val text = try { api("GET", "/family/friends") } catch (e: ImmichException) { if (e.code == 404 || e.code == 403) return emptyList() else throw e }
        return JSONArray(text).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map {
            FriendInfo(it.getString("id"), it.optString("name"), it.optString("invited_by"), it.optLong("since"), it.optInt("phones"),
                it.optBoolean("can_remove"))
        } }
    }

    /** Removes a friend: their phones are signed out at once, they leave every share. */
    fun removeFriend(id: String) { api("DELETE", "/family/friends/$id") }

    /** A friend's new phone: a one-time invite for the same friend. */
    fun friendSignInCode(id: String): Invite = inviteOf(JSONObject(api("POST", "/family/friends/$id/sign-in-code", JSONObject())), friend = true)

    data class FriendView(val name: String, val count: Int, val lastAt: Long)
    data class FriendsShare(val id: Long, val title: String, val album: Boolean, val count: Int, val state: String, val live: Boolean,
                            val createdAt: Long, val expiresAt: Long?, val everyone: Boolean, val to: List<String>,
                            val download: Boolean, val views: List<FriendView>, val likes: Int, val comments: Int,
                            val by: String, val cover: String?)
    data class FriendsActivity(val views: List<FriendView>, val comments: List<Comment>, val likes: Int)

    private fun viewsOf(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map {
        FriendView(it.optString("name"), it.optInt("count"), it.optLong("last_at"))
    }

    /**
     * Shares photos (or an album, [albumId]) with friends: [to] null = all friends (also those who join later),
     * else these friends' ids. [expiryDays] null = until stopped. [download]: friends may save them.
     * Returns a one-line message for the screen.
     */
    fun shareWithFriends(assetIds: List<String>, albumId: String?, title: String, to: List<String>?, expiryDays: Int?,
                         download: Boolean): String {
        val body = JSONObject().put("title", title.take(60)).put("download", download)
            .put("to", if (to == null) "all" else JSONArray(to))
        if (albumId != null) body.put("album_id", albumId) else body.put("asset_ids", JSONArray(assetIds))
        if (expiryDays != null) body.put("expiry_days", expiryDays)
        val r = JSONObject(api("POST", "/friends/shares", body))
        val n = r.optInt("count")
        val out = mutableListOf(if (n == 1) "Shared 1 photo with friends" else "Shared $n photos with friends")
        r.optInt("videos_left_out").takeIf { it > 0 }?.let { out += "videos left out" }
        r.optInt("not_yours_left_out").takeIf { it > 0 }?.let { out += "$it not yours left out" }
        return out.joinToString(" · ")
    }

    fun friendsShares(): List<FriendsShare> {
        val text = try { api("GET", "/friends/shares") } catch (e: ImmichException) { if (e.code == 404) return emptyList() else throw e }
        return JSONArray(text).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map {
            val to = it.optJSONArray("to")
            FriendsShare(it.getLong("id"), it.optString("title"), it.optBoolean("album"), it.optInt("count"), it.optString("state"),
                it.optBoolean("live"), it.optLong("created_at"), if (it.isNull("expires_at")) null else it.optLong("expires_at"),
                it.optBoolean("everyone"), (0 until (to?.length() ?: 0)).map { i -> to!!.getJSONObject(i).optString("name") },
                it.optJSONObject("policy")?.optBoolean("download") == true, viewsOf(it.optJSONArray("views")), it.optInt("likes"),
                it.optInt("comments"), it.optString("by"), it.optString("cover").takeIf { s -> s.isNotBlank() && s != "null" })
        } }
    }

    fun friendsActivity(id: Long): FriendsActivity = JSONObject(api("GET", "/friends/shares/$id/activity")).let { o ->
        val likes = o.optJSONArray("likes")
        FriendsActivity(viewsOf(o.optJSONArray("views")), commentsOf(o.optJSONArray("comments")),
            (0 until (likes?.length() ?: 0)).sumOf { likes!!.getJSONObject(it).optInt("count") })
    }

    fun replyToFriends(id: Long, text: String) { api("POST", "/friends/shares/$id/comments", JSONObject().put("text", text.take(280))) }
    fun stopFriendsShare(id: Long) { api("DELETE", "/friends/shares/$id") }
    /** An album shared with friends: adds its new photos, removes those taken out. */
    fun updateFriendsShare(id: Long): Pair<Int, Int> =
        JSONObject(api("POST", "/friends/shares/$id/update", JSONObject())).let { it.optInt("added") to it.optInt("removed") }
    fun stopAllFriendsShares(): Int = try {
        JSONObject(api("POST", "/friends/shares/stop-all", JSONObject())).optInt("stopped")
    } catch (e: ImmichException) { if (e.code == 404) 0 else throw e }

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
        prefs.edit().remove("join_base").remove("join_id").remove("join_secret").remove("join_kid").remove("join_friend").apply()
    }

    fun forgetJoin() {
        prefs.edit().remove("join_base").remove("join_id").remove("join_secret").remove("join_kid").remove("join_friend").apply()
    }

    // ---------- the family (signed in) ----------

    /** [noEmail]: a kid who signs in by QR code (no email, no password; [email] is then empty). */
    data class Member(val id: String, val name: String, val email: String, val role: String, val noEmail: Boolean = false)
    /** [existingAccount]: they already have photos here; approving links that account. [noEmail]: a kid's sign-in code. */
    data class JoinRequest(val id: Long, val name: String, val email: String, val role: String, val invitedBy: String?,
                           val existingAccount: Boolean = false, val noEmail: Boolean = false, val friend: Boolean = false)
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
                it.optBoolean("no_email"), it.optBoolean("friend"))
        }
    }

    /**
     * [qrLink]: the one QR code for everyone (invite page, plus `#fp=` for a "Home Wi-Fi only" server);
     * [url]: the invite page, to send; [appLink]: opens BipPic directly (bippic://join?...).
     * [videos]: a circle invite (the same QR code also offers BipPlay); [videosProblem]: asked for
     * videos, but BipPlay couldn't be reached, so it's for photos only (the server's reason).
     */
    data class Invite(val url: String, val qrLink: String, val appLink: String, val approved: Boolean,
                      val videos: Boolean = false, val videosProblem: String? = null, val noEmail: Boolean = false,
                      val friend: Boolean = false)

    /**
     * [videos]: "Photos and videos" (admin, BipPlay linked); [age]: a kid's age, for BipPlay's kids mode;
     * [noEmail]: a kid's sign-in QR code (their phone scans it and is signed in: no email, no password).
     */
    fun invite(name: String, role: String, videos: Boolean = false, age: Int? = null, noEmail: Boolean = false): Invite {
        val body = JSONObject().put("name", name.trim()).put("role", role)
        if (videos) body.put("videos", true)
        if (videos && role == "kid" && age != null) body.put("age", age)
        if (noEmail && role == "kid") body.put("no_email", true)
        return inviteOf(JSONObject(api("POST", "/family/invites", body)), friend = role == "friend")
    }

    /** Admin: a new sign-in QR code for a kid with no email (a new phone, the same account). */
    fun kidSignInCode(memberId: String): Invite = inviteOf(JSONObject(api("POST", "/family/members/$memberId/sign-in-code", JSONObject())))

    /** Admin: the phones signed in as this kid. */
    fun phones(memberId: String): List<Phone> = JSONArray(api("GET", "/family/members/$memberId/phones")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Phone(it.getLong("id"), it.optString("name"), it.optLong("since")) }
    }

    /** Admin: signs one of the kid's phones out (lost or given away); the others stay signed in. */
    fun signOutPhone(memberId: String, phoneId: Long) { api("DELETE", "/family/members/$memberId/phones/$phoneId") }

    private fun inviteOf(r: JSONObject, friend: Boolean = false): Invite {
        val url = r.getString("url")
        // An older server has no app_link: built here from the page link (plus this phone's own pin, if any).
        val parsed = JoinLink.parse(url)?.let { it.copy(fingerprint = HomePin.pinForUrl(it.base)) }
        val appLink = r.optString("app_link").takeIf { it.startsWith("bippic://join") }
            ?: parsed?.let { JoinLink.appLink(it) } ?: url
        val qrLink = r.optString("qr_link").takeIf { it.startsWith("https://") }
            ?: parsed?.let { JoinLink.qrLink(it) } ?: url
        return Invite(url, qrLink, appLink, r.getBoolean("approved"), r.optBoolean("videos"),
            r.optString("videos_problem").takeIf { it.isNotBlank() && it != "null" }, r.optBoolean("no_email"), friend)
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

    // ---------- circles (public apps): who can see what, and links for people outside the family ----------

    /**
     * One circle of "Who can see this?", with the server's own words. [available]: it can be used now;
     * otherwise [reason] says why in one line (Home Wi-Fi only, Tailscale only, "Ask a parent", coming soon).
     */
    data class CircleInfo(val name: String, val label: String, val summary: String, val available: Boolean,
                          val reason: String?, val expiryChoices: List<Int>)

    /** The circles this server offers; null when it has none (switched off, or an older server): Family only, as before. */
    fun circles(): List<CircleInfo>? {
        val text = try { api("GET", "/circles") } catch (e: ImmichException) { if (e.code == 404) return null else throw e }
        val r = JSONObject(text)
        val arr = r.getJSONArray("circles")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { c ->
            val name = c.getString("name")
            val status = r.optJSONObject(name)
            val choices = c.optJSONArray("expiry_choices") ?: JSONArray()
            CircleInfo(name, c.optString("label", name), c.optString("summary"),
                available = name == "family" || status?.optBoolean("available") == true,
                reason = status?.optString("reason")?.takeIf { it.isNotBlank() && it != "null" },
                expiryChoices = (0 until choices.length()).filter { !choices.isNull(it) }.map { choices.getInt(it) })
        }
    }

    /**
     * A link for people outside the family. [link] is known only on the phone that made it (the server keeps
     * just a hash of it), kept in this phone's Keystore-backed [Vault] until the link ends.
     */
    data class OutsideLink(val id: Long, val link: String?, val title: String, val count: Int, val state: String,
                           val live: Boolean, val createdAt: Long, val expiresAt: Long, val views: Int, val viewLimit: Int?,
                           val lastOpenedAt: Long?, val pin: Boolean, val wrongPins: Int, val by: String, val cover: String?,
                           val videosLeftOut: Int = 0)

    data class LinkEvent(val at: Long, val kind: String)

    private val linkVault by lazy { app.bippic.crypto.Vault(context) }

    /** "Others": the server makes cleaned copies (smaller, no location, no camera details) behind a new link. */
    fun createOthersLink(assetIds: List<String>, title: String, expiryDays: Int, pin: String?, viewLimit: Int?): OutsideLink {
        val body = JSONObject().put("circle", "others").put("asset_ids", JSONArray(assetIds)).put("title", title.take(60))
            .put("expiry_days", expiryDays)
        if (!pin.isNullOrBlank()) body.put("pin", pin)
        if (viewLimit != null) body.put("view_limit", viewLimit)
        val r = JSONObject(api("POST", "/circles/shares", body))
        val id = r.getLong("id")
        val link = r.getString("link")
        linkVault.put("outside_link_$id", link.toByteArray())
        return OutsideLink(id, link, title, r.optInt("count"), r.optString("state"), true, System.currentTimeMillis() / 1000,
            r.optLong("expires_at"), 0, viewLimit, null, !pin.isNullOrBlank(), 0, "", null, r.optInt("videos_left_out"))
    }

    /** The links I made (the admin: the family's), newest first. Ended ones stay listed for 30 days, without photos. */
    fun outsideLinks(): List<OutsideLink> = JSONArray(api("GET", "/circles/shares")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            val id = it.getLong("id")
            val live = it.optBoolean("live")
            if (!live) linkVault.remove("outside_link_$id")
            OutsideLink(id, if (live) linkVault.get("outside_link_$id")?.toString(Charsets.UTF_8) else null,
                it.optString("title"), it.optInt("count"), it.optString("state"), live, it.optLong("created_at"),
                it.optLong("expires_at"), it.optInt("views"), if (it.isNull("view_limit")) null else it.optInt("view_limit"),
                if (it.isNull("last_opened_at")) null else it.optLong("last_opened_at"), it.optBoolean("pin"),
                it.optInt("wrong_pins"), it.optString("by"), it.optString("cover").takeIf { s -> s.isNotBlank() && s != "null" })
        }
    }

    fun linkLog(id: Long): List<LinkEvent> = JSONArray(api("GET", "/circles/shares/$id/log")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { LinkEvent(it.getLong("at"), it.getString("kind")) }
    }

    fun stopLink(id: Long) { api("DELETE", "/circles/shares/$id"); linkVault.remove("outside_link_$id") }

    /** "Stop all outside shares": mine (the admin: every link of the family). Returns how many stopped. */
    fun stopAllLinks(): Int = JSONObject(api("POST", "/circles/shares/stop-all", JSONObject())).optInt("stopped")

    /**
     * The Privacy check's facts from the server (GET /family/privacy, read only): what is shared outside the
     * family (mine; the admin: the family's), who is in the family, how the server is reached. Null when the
     * server is older and doesn't have it (the screen then shows what this phone knows).
     */
    fun privacy(): app.bippic.app.PrivacyWords.Report? {
        val text = try { api("GET", "/family/privacy") } catch (e: ImmichException) { if (e.code == 404) return null else throw e }
        return privacyOf(JSONObject(text))
    }

    /** The web viewer's address on this family server (Settings > Open on another device). */
    val webViewerUrl: String? get() = app.bippic.app.WebViewer.link(serverUrl)

    /** One browser signed in to the web viewer as this person ("Chrome on Windows"); times in seconds. */
    data class WebBrowser(val id: Long, val label: String, val since: Long, val lastSeen: Long)

    /** The browsers signed in to the web viewer as this person, most recently used first. */
    fun webBrowsers(): List<WebBrowser> {
        val arr = JSONObject(api("GET", "/family/web/sessions")).optJSONArray("browsers") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            WebBrowser(o.getLong("id"), o.optString("label").ifBlank { "A browser" }, o.optLong("since"), o.optLong("last_seen"))
        }
    }

    /** Signs one browser out of the web viewer (its Immich key is deleted on the server). */
    fun webSignOut(id: Long) { api("DELETE", "/family/web/sessions/$id") }

    /** Signs every browser out of the web viewer (this person's). Returns how many. */
    fun webSignOutAll(): Int = JSONObject(api("POST", "/family/web/sessions/sign-out-all", JSONObject())).optInt("signed_out")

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

        /** GET /family/privacy's answer, read leniently (missing parts: not told). */
        fun privacyOf(r: JSONObject): app.bippic.app.PrivacyWords.Report {
            fun JSONObject.longOrNull(k: String): Long? = if (isNull(k) || !has(k)) null else optLong(k)
            fun JSONObject.intOrNull(k: String): Int? = if (isNull(k) || !has(k)) null else optInt(k)
            fun JSONArray?.strings(): List<String> = (0 until (this?.length() ?: 0)).map { this!!.optString(it) }
            val p = r.optJSONObject("people") ?: JSONObject()
            val s = r.optJSONObject("server") ?: JSONObject()
            val o = r.optJSONObject("outside")
            val outside = o?.let {
                val l = it.optJSONObject("links") ?: JSONObject()
                val f = it.optJSONObject("friends") ?: JSONObject()
                app.bippic.app.PrivacyWords.Outside(it.optString("scope") == "family", l.optInt("live"),
                    l.longOrNull("soonest_end"), l.longOrNull("last_opened_at"), f.optInt("live"), f.optBoolean("everyone"),
                    f.optJSONArray("to").strings(), f.longOrNull("soonest_end"), f.longOrNull("last_seen_at"))
            }
            return app.bippic.app.PrivacyWords.Report(r.optString("role", "adult"), r.optBoolean("circles"),
                app.bippic.app.PrivacyWords.People(p.optInt("members"), p.optJSONArray("admins").strings(),
                    p.optInt("adults"), p.optInt("kids"), p.intOrNull("friends"), p.intOrNull("pending"), p.intOrNull("kid_phones"),
                    p.optJSONArray("frames")?.strings()),
                app.bippic.app.PrivacyWords.Server(s.optString("access", "domain"), s.optBoolean("outside_links"),
                    s.optBoolean("pinned")),
                outside, r.optJSONObject("web")?.optInt("browsers"))
        }

        private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        @Volatile private var instance: Family? = null
        fun get(context: Context): Family =
            instance ?: synchronized(this) { instance ?: Family(context.applicationContext).also { instance = it } }
    }
}
