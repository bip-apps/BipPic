package app.bippic.data

import android.content.Context
import android.os.Build
import app.bippic.crypto.Crypto
import app.bippic.crypto.RecoveryKey
import app.bippic.crypto.Vault
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * This phone's account: pairing, keys (docs/DESIGN.md), and opening album/file keys.
 * The master key lives only in the [Vault] (Android Keystore) and in memory.
 */
class Account(private val context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    private val vault = Vault(context)
    val db = LocalDb(context)
    private val albumKeys = ConcurrentHashMap<Long, ByteArray>()

    enum class State { NOT_PAIRED, NEEDS_NEW_KEYS, NEEDS_UNLOCK, NEEDS_RECOVERY_CHECK, READY }

    val serverUrl: String? get() = prefs.getString("server", null)
    val deviceName: String get() = prefs.getString("device_name", null) ?: "${Build.MANUFACTURER} ${Build.MODEL}"

    fun state(): State = when {
        serverUrl == null || vault.get("token") == null -> State.NOT_PAIRED
        vault.get("mk") == null -> if (prefs.getBoolean("keys_exist", false)) State.NEEDS_UNLOCK else State.NEEDS_NEW_KEYS
        vault.get("recovery") != null -> State.NEEDS_RECOVERY_CHECK
        else -> State.READY
    }

    fun api(): Api = Api(checkNotNull(serverUrl) { "not paired" }, vault.get("token")?.toString(Charsets.UTF_8))

    private fun masterKey(): ByteArray = checkNotNull(vault.get("mk")) { "locked" }

    // ---------- pairing ----------

    /** Pairs with the 8-letter code (typed, or from the QR code). Returns the next state. */
    fun pair(server: String, code: String): State {
        val url = Api.normalize(server)
        val r = Api(url, null).pair(code, deviceName)
        vault.put("token", r.getString("token").toByteArray(Charsets.UTF_8))
        prefs.edit().putString("server", url).putLong("person_id", r.getLong("person_id")).apply()
        val keys = api().keys()
        prefs.edit().putBoolean("keys_exist", keys != null).apply()
        return state()
    }

    // ---------- keys: first phone ----------

    /** Makes all keys for a new person. Returns the recovery key to show (until checked). */
    fun createKeys(passphrase: String): String {
        require(passphrase.length >= 10) { "Use at least 10 characters" }
        val mk = Crypto.newKey()
        val salt = Crypto.random(Crypto.SALT_BYTES)
        val kek = Crypto.passphraseKey(passphrase, salt)
        val recovery = Crypto.newKey()
        val (pk, sk) = Crypto.boxKeyPair()
        val body = JSONObject()
            .put("master_key", Api.sealed(Crypto.seal(mk, kek)))
            .put("kek_salt", Api.b64(salt))
            .put("kek_ops_limit", Crypto.OPS_MODERATE)
            .put("kek_mem_limit", Crypto.MEM_MODERATE)
            .put("recovery_master_key", Api.sealed(Crypto.seal(mk, recovery)))
            .put("public_key", Api.b64(pk))
            .put("private_key", Api.sealed(Crypto.seal(sk, mk)))
        api().putKeys(body)
        kek.fill(0); sk.fill(0)
        vault.put("mk", mk)
        vault.put("recovery", recovery)       // kept only until the person proves they wrote it down
        prefs.edit().putBoolean("keys_exist", true).apply()
        return RecoveryKey.format(recovery)
    }

    fun pendingRecoveryKey(): String? = vault.get("recovery")?.let { RecoveryKey.format(it) }

    /** True when the typed groups match; then the recovery key is forgotten by this phone. */
    fun confirmRecovery(positions: List<Int>, typed: List<String>): Boolean {
        val groups = pendingRecoveryKey()?.split("-") ?: return false
        val ok = positions.zip(typed).all { (pos, t) ->
            groups[pos - 1] == t.uppercase().trim().replace('O', '0').replace('I', '1').replace('L', '1')
        }
        if (ok) vault.remove("recovery")
        return ok
    }

    // ---------- keys: another phone of the same person ----------

    /** Opens the master key with the passphrase or the recovery key. False if neither fits. */
    fun unlock(secret: String): Boolean {
        val k = checkNotNull(api().keys()) { "no keys on the server" }
        val mk = RecoveryKey.parse(secret)?.let { Crypto.open(Api.sealed(k.getJSONObject("recovery_master_key")), it) }
            ?: run {
                val kek = Crypto.passphraseKey(secret, Api.unb64(k.getString("kek_salt")),
                    k.getLong("kek_ops_limit"), k.getLong("kek_mem_limit"))
                Crypto.open(Api.sealed(k.getJSONObject("master_key")), kek).also { kek.fill(0) }
            }
            ?: return false
        vault.put("mk", mk)
        return true
    }

    // ---------- album and file keys ----------

    fun albumKey(album: LocalDb.Album): ByteArray = albumKeys.getOrPut(album.id) {
        checkNotNull(Crypto.open(Crypto.Sealed(album.keyEnc, album.keyNonce), masterKey())) { "album key" }
    }

    fun fileKey(p: LocalDb.Photo): ByteArray {
        val album = checkNotNull(db.album(p.albumId)) { "album missing" }
        return checkNotNull(Crypto.open(Crypto.Sealed(p.keyEnc, p.keyNonce), albumKey(album))) { "file key" }
    }

    fun dedupKey(): ByteArray = Crypto.subKey(masterKey(), "dedup")

    /** The album phones back up into ("Camera"); made on first use, shared by the person's phones. */
    fun cameraAlbum(): LocalDb.Album {
        db.albums("kind = ?", arrayOf("camera")).firstOrNull()?.let { return it }
        sync()
        db.albums("kind = ?", arrayOf("camera")).firstOrNull()?.let { return it }
        val ck = Crypto.newKey()
        val key = Crypto.seal(ck, masterKey())
        val meta = Crypto.seal(JSONObject().put("name", "Camera").put("kind", "camera").toString().toByteArray(), ck)
        val id = api().createAlbum(key, meta)
        val album = LocalDb.Album(id, "Camera", "camera", key.enc, key.nonce)
        db.upsertAlbum(album)
        return album
    }

    // ---------- sync ----------

    /** Brings this phone's copy up to date with the server. Returns how many changes it applied. */
    @Synchronized
    fun sync(): Int {
        val api = api()
        var cursor = db.getKv("cursor")?.toLong() ?: 0L
        var applied = 0
        do {
            val r = api.sync(cursor)
            val albums = r.getJSONArray("albums")
            for (i in 0 until albums.length()) {
                val a = albums.getJSONObject(i)
                val id = a.getLong("id")
                if (a.getBoolean("deleted")) { db.deleteAlbum(id); albumKeys.remove(id); continue }
                val key = Api.sealed(a.getJSONObject("key"))
                val ck = Crypto.open(key, masterKey()) ?: continue        // not ours to open
                val meta = Crypto.open(Api.sealed(a.getJSONObject("meta")), ck)?.let { JSONObject(String(it)) } ?: continue
                db.upsertAlbum(LocalDb.Album(id, meta.optString("name", "Album"), meta.optString("kind", "album"), key.enc, key.nonce))
                albumKeys[id] = ck
            }
            val files = r.getJSONArray("files")
            for (i in 0 until files.length()) {
                val f = files.getJSONObject(i)
                val id = f.getLong("id")
                if (f.getBoolean("deleted")) { db.deleteFile(id); Media.forget(context, id); continue }
                val album = db.album(f.getLong("album_id")) ?: continue
                val key = Api.sealed(f.getJSONObject("key"))
                val fk = Crypto.open(key, albumKey(album)) ?: continue
                val m = Crypto.open(Api.sealed(f.getJSONObject("meta")), fk)?.let { JSONObject(String(it)) } ?: continue
                db.upsertFile(LocalDb.Photo(
                    id = id, albumId = album.id, keyEnc = key.enc, keyNonce = key.nonce,
                    name = m.optString("name"), mime = m.optString("mime", "image/jpeg"),
                    taken = m.optLong("taken"), size = m.optLong("size"),
                    width = m.optInt("w"), height = m.optInt("h"), durationMs = m.optLong("duration_ms"),
                    lat = if (m.has("lat")) m.getDouble("lat") else null,
                    lon = if (m.has("lon")) m.getDouble("lon") else null,
                    favourite = f.optBoolean("favourite"),
                    trashedAt = if (f.isNull("trashed_at")) null else f.getLong("trashed_at"),
                ))
            }
            applied += albums.length() + files.length()
            cursor = r.getLong("cursor")
            db.setKv("cursor", cursor.toString())
        } while (r.getBoolean("more"))
        return applied
    }

    fun signOut() {
        vault.clear()
        prefs.edit().clear().apply()
        context.deleteDatabase("bippic.db")
        Media.clearCache(context)
    }

    companion object {
        @Volatile private var instance: Account? = null
        fun get(context: Context): Account =
            instance ?: synchronized(this) { instance ?: Account(context.applicationContext).also { instance = it } }
    }
}
