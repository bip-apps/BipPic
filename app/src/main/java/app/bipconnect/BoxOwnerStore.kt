package app.bipconnect

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The owner secret is persisted before CLAIM, encrypted under Android Keystore.
 * Never persist the printed claim. Keep ciphertext out of cloud backup. */
internal class BoxOwnerStore(context: Context) {
    private val folder = File(context.applicationContext.noBackupFilesDir, "bip-box-owners")
    private val alias = "bip.box.owner.v1"
    internal class Record(val owner: String, val endpoint: BoxOwnership.Endpoint)
    private fun file(label: BoxOwnership.Label) = AtomicFile(File(folder, label.id + ".enc"))
    private fun key(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(alias, null)
        if (existing != null) return existing as SecretKey
        check(create) { "Ownership key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }
    @Synchronized fun load(label: BoxOwnership.Label): Record? {
        val bytes = try { file(label).openRead().use { it.readBytes() } } catch (_: FileNotFoundException) { return null }
        require(bytes.size in 29..2048)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes.copyOfRange(0,12)))
        cipher.updateAAD(label.id.toByteArray(Charsets.US_ASCII))
        val plain = cipher.doFinal(bytes.copyOfRange(12, bytes.size))
        try {
            val obj=JSONObject(String(plain, Charsets.UTF_8))
            require(obj.getString("id")==label.id && obj.getString("pin")==label.pin)
            val owner=obj.getString("owner")
            require(owner.matches(Regex("[0-9a-f]{64}")))
            return Record(owner,BoxOwnership.Endpoint(obj.getString("host"),obj.getInt("port")))
        } finally { plain.fill(0) }
    }
    @Synchronized fun prepare(label: BoxOwnership.Label, endpoint: BoxOwnership.Endpoint): Record {
        val record=Record(load(label)?.owner ?: BoxOwnership.newOwner(),endpoint)
        check(folder.isDirectory || folder.mkdirs())
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        require(cipher.iv.size==12)
        cipher.updateAAD(label.id.toByteArray(Charsets.US_ASCII))
        val plain=JSONObject().put("id",label.id).put("pin",label.pin).put("owner",record.owner)
            .put("host",endpoint.host).put("port",endpoint.port).toString().toByteArray(Charsets.UTF_8)
        val bytes=try { cipher.iv + cipher.doFinal(plain) } finally { plain.fill(0) }
        val target=file(label)
        val stream=target.startWrite()
        try { stream.write(bytes); target.finishWrite(stream) } catch(e: Exception) { target.failWrite(stream); throw e }
        // Re-open and decrypt before sending any claim. Never generate a new
        // secret if an existing encrypted record cannot be recovered.
        val checked=checkNotNull(load(label))
        check(checked.owner==record.owner)
        return checked
    }
}
