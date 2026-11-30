package app.bippic.crypto

import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.PwHash
import com.goterl.lazysodium.interfaces.SecretStream
import com.sun.jna.NativeLong
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * All cryptography of BipPic, on libsodium only (docs/DESIGN.md).
 *
 * - secretbox (XSalsa20-Poly1305): keys and small metadata
 * - secretstream (XChaCha20-Poly1305): photo/video content in 4 MiB chunks
 * - Argon2id: passphrase -> key
 * - sealed boxes (X25519): album keys for other family members
 * - BLAKE2b keyed: de-duplication hashes the server can't match against known pictures
 */
object Crypto {
    private val na by lazy { SodiumAndroid().also { check(it.sodium_init() >= 0) { "libsodium init failed" } } }

    const val KEY_BYTES = 32
    const val NONCE_BYTES = 24
    const val MAC_BYTES = 16
    const val SALT_BYTES = 16
    const val CHUNK = 4 * 1024 * 1024
    private const val STREAM_HEADER = 24
    private const val STREAM_ABYTES = 17
    const val ENC_CHUNK = CHUNK + STREAM_ABYTES

    // Argon2id "moderate": ~1 s and 256 MiB on a phone; only for the passphrase.
    const val OPS_MODERATE = 3L
    const val MEM_MODERATE = 268_435_456L

    class Sealed(val enc: ByteArray, val nonce: ByteArray)

    fun random(n: Int): ByteArray = ByteArray(n).also { na.randombytes_buf(it, n) }

    fun newKey(): ByteArray = random(KEY_BYTES)

    fun seal(message: ByteArray, key: ByteArray): Sealed {
        val nonce = random(NONCE_BYTES)
        val out = ByteArray(message.size + MAC_BYTES)
        check(na.crypto_secretbox_easy(out, message, message.size.toLong(), nonce, key) == 0) { "seal failed" }
        return Sealed(out, nonce)
    }

    /** Null when the key is wrong or the data was changed. */
    fun open(sealed: Sealed, key: ByteArray): ByteArray? {
        if (sealed.enc.size < MAC_BYTES) return null
        val out = ByteArray(sealed.enc.size - MAC_BYTES)
        return if (na.crypto_secretbox_open_easy(out, sealed.enc, sealed.enc.size.toLong(), sealed.nonce, key) == 0) out
        else null
    }

    fun passphraseKey(passphrase: String, salt: ByteArray, ops: Long = OPS_MODERATE, mem: Long = MEM_MODERATE): ByteArray {
        val pw = passphrase.toByteArray(Charsets.UTF_8)
        val out = ByteArray(KEY_BYTES)
        val ok = na.crypto_pwhash(out, KEY_BYTES.toLong(), pw, pw.size.toLong(), salt, ops, NativeLong(mem),
            PwHash.Alg.PWHASH_ALG_ARGON2ID13.value)
        pw.fill(0)
        check(ok == 0) { "not enough memory for the passphrase key" }
        return out
    }

    /** (public, secret) X25519 key pair. */
    fun boxKeyPair(): Pair<ByteArray, ByteArray> {
        val pk = ByteArray(32)
        val sk = ByteArray(32)
        check(na.crypto_box_keypair(pk, sk) == 0)
        return pk to sk
    }

    fun sealTo(message: ByteArray, publicKey: ByteArray): ByteArray {
        val out = ByteArray(message.size + 48)
        check(na.crypto_box_seal(out, message, message.size.toLong(), publicKey) == 0)
        return out
    }

    fun openSealed(cipher: ByteArray, publicKey: ByteArray, secretKey: ByteArray): ByteArray? {
        if (cipher.size < 48) return null
        val out = ByteArray(cipher.size - 48)
        return if (na.crypto_box_seal_open(out, cipher, cipher.size.toLong(), publicKey, secretKey) == 0) out else null
    }

    /** Keyed BLAKE2b-256 of a whole stream (de-duplication). */
    fun keyedHash(input: InputStream, key: ByteArray): ByteArray {
        val state = ByteArray(na.crypto_generichash_statebytes())
        check(na.crypto_generichash_init(state, key, key.size, 32) == 0)
        val buf = ByteArray(1024 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) check(na.crypto_generichash_update(state, buf.copyOf(n), n.toLong()) == 0)
        }
        val out = ByteArray(32)
        check(na.crypto_generichash_final(state, out, 32) == 0)
        return out
    }

    /** Sub-key for one purpose, so the master key itself is used for nothing but wrapping. */
    fun subKey(master: ByteArray, purpose: String): ByteArray {
        // Fixed format label from before the BipPic rename: changing it would change every derived key.
        val msg = "bipphotos:$purpose".toByteArray()
        val out = ByteArray(32)
        check(na.crypto_generichash(out, 32, msg, msg.size.toLong(), master, master.size) == 0)
        return out
    }

    /** Encrypts [input] into [output] as a secretstream: header, then 4 MiB chunks, last tagged FINAL. */
    fun encryptStream(input: InputStream, output: OutputStream, key: ByteArray) {
        val state = SecretStream.State()
        val header = ByteArray(STREAM_HEADER)
        check(na.crypto_secretstream_xchacha20poly1305_init_push(state, header, key) == 0)
        output.write(header)
        var current = readFully(input, CHUNK)
        while (true) {
            val next = if (current.size == CHUNK) readFully(input, CHUNK) else ByteArray(0)
            val last = next.isEmpty()
            val tag = if (last) SecretStream.TAG_FINAL else SecretStream.TAG_MESSAGE
            val out = ByteArray(current.size + STREAM_ABYTES)
            check(na.crypto_secretstream_xchacha20poly1305_push(state, out, null, current, current.size.toLong(),
                null, 0L, tag) == 0) { "encrypt failed" }
            output.write(out)
            if (last) break
            current = next
        }
    }

    /** Decrypts a whole secretstream; throws if it was changed or cut short. */
    fun decryptStream(input: InputStream, output: OutputStream, key: ByteArray) {
        val state = SecretStream.State()
        val header = readFully(input, STREAM_HEADER)
        require(header.size == STREAM_HEADER) { "file too short" }
        check(na.crypto_secretstream_xchacha20poly1305_init_pull(state, header, key) == 0) { "bad header" }
        val tag = ByteArray(1)
        while (true) {
            val cipher = readFully(input, ENC_CHUNK)
            require(cipher.size >= STREAM_ABYTES) { "file cut short" }
            val msg = ByteArray(cipher.size - STREAM_ABYTES)
            require(na.crypto_secretstream_xchacha20poly1305_pull(state, msg, null, tag, cipher, cipher.size.toLong(),
                null, 0L) == 0) { "file damaged or wrong key" }
            output.write(msg)
            if (tag[0] == SecretStream.TAG_FINAL) break
        }
        require(input.read() == -1) { "unexpected data after the end" }
    }

    fun encryptBytes(plain: ByteArray, key: ByteArray): ByteArray =
        java.io.ByteArrayOutputStream().also { encryptStream(plain.inputStream(), it, key) }.toByteArray()

    fun decryptToFile(encrypted: File, out: File, key: ByteArray) {
        encrypted.inputStream().buffered().use { i -> out.outputStream().buffered().use { o -> decryptStream(i, o, key) } }
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }
}
