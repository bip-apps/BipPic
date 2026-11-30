package app.bippic.data

import android.util.Base64
import app.bippic.crypto.Crypto
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, message: String, val body: JSONObject? = null) : Exception(message)

/** The BipPic home server (server/README.md). HTTPS only; everything sent is already encrypted. */
class Api(baseUrl: String, private val token: String?) {
    val base: String = normalize(baseUrl)

    fun pair(code: String, deviceName: String): JSONObject =
        post("/pair", JSONObject().put("code", code).put("device_name", deviceName))

    fun me(): JSONObject = get("/me")

    /** Null when this person has no keys yet (first phone). */
    fun keys(): JSONObject? = try { get("/keys") } catch (e: ApiException) { if (e.code == 404) null else throw e }

    fun putKeys(body: JSONObject) { put("/keys", body) }

    fun createAlbum(key: Crypto.Sealed, meta: Crypto.Sealed): Long =
        post("/albums", JSONObject().put("key", sealed(key)).put("meta", sealed(meta))).getLong("id")

    fun startUpload(): String = post("/uploads", JSONObject()).getString("id")

    fun uploadedParts(id: String): Set<Int> {
        val arr = get("/uploads/$id").getJSONArray("parts_received")
        return (0 until arr.length()).map { arr.getInt(it) }.toSet()
    }

    fun putPart(id: String, n: Int, bytes: ByteArray, len: Int) {
        val req = request("/uploads/$id/parts/$n")
            .put(bytes.toRequestBody(OCTET, 0, len))
            .build()
        call(req).close()
    }

    fun completeUpload(id: String, parts: Int) {
        post("/uploads/$id/complete", JSONObject().put("parts", parts))
    }

    /** Returns the new file id; [ApiException] 409 with "file_id" when it was already backed up. */
    fun createFile(albumId: Long, contentId: String, thumbId: String, key: Crypto.Sealed, meta: Crypto.Sealed,
                   dedupHash: String): Long =
        post("/files", JSONObject().put("album_id", albumId).put("content_id", contentId).put("thumb_id", thumbId)
            .put("key", sealed(key)).put("meta", sealed(meta)).put("dedup_hash", dedupHash)).getLong("id")

    fun existing(dedupHash: String): Long? {
        val r = get("/files/exists?dedup_hash=$dedupHash")
        return if (r.optBoolean("exists")) r.getLong("file_id") else null
    }

    fun sync(since: Long): JSONObject = get("/sync?since=$since&limit=1000")

    fun setFavourite(fileId: Long, on: Boolean) { patch("/files/$fileId", JSONObject().put("favourite", on)) }
    fun trash(fileId: Long) { post("/files/$fileId/trash", JSONObject()) }
    fun restore(fileId: Long) { post("/files/$fileId/restore", JSONObject()) }
    fun deleteForGood(fileId: Long) { call(request("/files/$fileId").delete().build()).close() }

    /** Downloads the encrypted content or thumbnail of a file to [to]. */
    fun download(fileId: Long, thumbnail: Boolean, to: File) {
        val path = if (thumbnail) "/files/$fileId/thumbnail" else "/files/$fileId/content"
        call(request(path).get().build()).use { resp ->
            to.outputStream().use { out -> resp.body.byteStream().copyTo(out) }
        }
    }

    // ---------- plumbing ----------

    private fun get(path: String) = json(call(request(path).get().build()))
    private fun post(path: String, body: JSONObject) = json(call(request(path).post(body.toString().toRequestBody(JSON)).build()))
    private fun put(path: String, body: JSONObject) = json(call(request(path).put(body.toString().toRequestBody(JSON)).build()))
    private fun patch(path: String, body: JSONObject) = json(call(request(path).patch(body.toString().toRequestBody(JSON)).build()))

    private fun request(path: String): Request.Builder {
        val b = Request.Builder().url(base + path)
        if (token != null) b.header("Authorization", "Bearer $token")
        return b
    }

    private fun call(req: Request): Response {
        val resp = client.newCall(req).execute()
        if (!resp.isSuccessful) {
            val text = resp.body.string()
            resp.close()
            val body = runCatching { JSONObject(text) }.getOrNull()
            val detail = body?.opt("detail")
            val msg = when (detail) {
                is String -> detail
                is JSONObject -> detail.optString("error", detail.toString())
                else -> "HTTP ${resp.code}"
            }
            throw ApiException(resp.code, msg, (detail as? JSONObject) ?: body)
        }
        return resp
    }

    private fun json(resp: Response): JSONObject = resp.use { JSONObject(it.body.string()) }

    companion object {
        private val JSON = "application/json".toMediaType()
        private val OCTET = "application/octet-stream".toMediaType()

        // Enforces a pinned certificate for a "Home Wi-Fi only" server (immich/HomePin.kt).
        private val client = app.bippic.immich.HomePin.secure(OkHttpClient.Builder())
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))   // TLS only
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        /** "myserver.tail1234.ts.net:8443" -> "https://myserver.tail1234.ts.net:8443". Never http. */
        fun normalize(url: String): String {
            val u = url.trim().trimEnd('/')
            require(!u.startsWith("http://", ignoreCase = true)) { "The server address must use https://" }
            return if (u.startsWith("https://", ignoreCase = true)) u else "https://$u"
        }

        fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
        fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)

        fun sealed(s: Crypto.Sealed): JSONObject = JSONObject().put("enc", b64(s.enc)).put("nonce", b64(s.nonce))
        fun sealed(o: JSONObject): Crypto.Sealed = Crypto.Sealed(unb64(o.getString("enc")), unb64(o.getString("nonce")))

        @Suppress("unused")
        private fun JSONArray.ints() = (0 until length()).map { getInt(it) }
    }
}
