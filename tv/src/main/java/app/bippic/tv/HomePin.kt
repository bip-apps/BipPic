package app.bippic.tv

import android.content.Context
import okhttp3.OkHttpClient
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * "Home Wi-Fi only" servers (no domain, no Tailscale) on the TV: the server uses its own
 * (self-signed) certificate on its home address, and the TV's first-launch address box takes it
 * with its fingerprint (SHA-256 of the certificate, 64 lowercase hex characters), as the installer
 * shows it:
 *
 *   `https://192.168.1.20:8443#fp=<sha256>`   (the `https://` may be left out)
 *
 * The phone's connect link (`bippic://connect?u=…&fp=…`) is accepted there too, pasted or typed.
 * For that one host BipPic TV then trusts exactly that certificate and nothing else, not even one
 * from a public authority. Every other host keeps the normal checks (system authorities only, see
 * network_security_config.xml); with no pin stored nothing changes. The pin is kept encrypted with
 * the TV's Keystore key, like the TV's token ([TvStore]).
 *
 * The fingerprint is a plain SHA-256 from the platform: it is part of how TLS identifies the
 * server, not BipPic's own cryptography (that stays libsodium).
 */
object HomePin {
    // ---------- pure functions (unit-tested) ----------

    /** "AB:cd:…" or "abcd…" -> 64 lowercase hex characters, or null if it isn't a SHA-256 fingerprint. */
    fun normalize(raw: String?): String? {
        val hex = raw?.trim()?.replace(":", "")?.lowercase() ?: return null
        return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    /** SHA-256 of a certificate's DER bytes, lowercase hex. */
    fun fingerprint(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }

    /** True only when the certificate's fingerprint is exactly [pin] (compared in constant time). */
    fun matches(der: ByteArray, pin: String?): Boolean {
        val want = normalize(pin) ?: return false
        val wanted = ByteArray(32) { i -> want.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        return MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(der), wanted)
    }

    /** A connect link: the server's https address and its certificate fingerprint. */
    data class Connect(val url: String, val fingerprint: String) {
        val host: String get() = hostOf(url) ?: ""
    }

    /**
     * `bippic://connect?u=<https url>&fp=<sha256>` -> [Connect], or null when it isn't one or a part is
     * wrong (no https, a bad fingerprint: never used without its pin).
     */
    fun parseConnect(text: String?): Connect? {
        val raw = text?.trim().orEmpty()
        if (!raw.startsWith("bippic://connect", ignoreCase = true)) return null
        val params = raw.substringAfter('?', "").split('&').mapNotNull { part ->
            val k = part.substringBefore('=', "")
            if (k.isEmpty()) null else k to java.net.URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }.toMap()
        val url = params["u"]?.trim()?.trimEnd('/') ?: return null
        if (!url.startsWith("https://", ignoreCase = true) || hostOf(url).isNullOrEmpty()) return null
        val fp = normalize(params["fp"]) ?: return null
        return Connect(url, fp)
    }

    fun hostOf(url: String): String? = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()

    /**
     * What was typed in the TV's address box -> (https address, fingerprint or null), or null when a
     * fingerprint is there but malformed (never used silently without it).
     * "192.168.1.20:8443#fp=ab12…" -> ("https://192.168.1.20:8443", "ab12…"); "photos.example.org" -> (…, null).
     */
    fun parseTyped(text: String): Pair<String, String?>? {
        parseConnect(text)?.let { return it.url to it.fingerprint }
        val raw = text.trim()
        val address = "https://" + raw.substringBefore('#').trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        if (!raw.contains('#')) return address to null
        val fp = raw.substringAfter('#').split('&').firstOrNull { it.startsWith("fp=") }?.removePrefix("fp=")
        return address to (normalize(fp) ?: return null)
    }

    // ---------- the stored pin ----------

    @Volatile private var store: TvStore? = null
    @Volatile private var cache: Pair<String, String>? = null
    @Volatile private var loaded = false

    /** Called when the app starts (before any server call). */
    fun init(context: Context) {
        if (store == null) store = TvStore(context.applicationContext)
    }

    private fun entry(): Pair<String, String>? {
        if (!loaded) {
            val v = store ?: return null   // not started yet: no pin, so a self-signed server just fails
            cache = v.pin?.split(' ')?.takeIf { it.size == 2 }
                ?.let { (host, fp) -> normalize(fp)?.let { host to it } }
            loaded = true
        }
        return cache
    }

    /** The pinned fingerprint for [host], or null (normal certificate checks). */
    fun pinFor(host: String): String? = entry()?.takeIf { it.first.equals(host, ignoreCase = true) }?.second

    /** The pinned fingerprint for the server at [url], or null. */
    fun pinForUrl(url: String): String? = hostOf(url)?.let(::pinFor)

    /** Pins [fingerprint] for [host] (replacing any older pin), or forgets the pin when either is null. */
    fun set(host: String?, fingerprint: String?) {
        val v = store ?: return
        val fp = normalize(fingerprint)
        val e = if (host.isNullOrBlank() || fp == null) null else host.lowercase() to fp
        v.pin = e?.let { "${it.first} ${it.second}" }
        cache = e
        loaded = true
        // Never resume a connection checked under the old rule.
        forgetSessions()
    }

    fun forget() = set(null, null)

    // ---------- OkHttp ----------

    private val contexts = java.util.concurrent.CopyOnWriteArrayList<SSLContext>()
    private val pools = java.util.concurrent.CopyOnWriteArrayList<okhttp3.ConnectionPool>()

    /**
     * Makes [builder] enforce the stored pin (for the pinned host only); built on the system's own
     * trust manager, which still decides for every other host. Use for every client that talks to
     * the family server or Immich.
     */
    fun secure(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val system = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val trust = PinnedTrustManager(system, ::pinFor)
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        contexts += context
        val pool = okhttp3.ConnectionPool()
        pools += pool
        return builder.sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier(PinnedHostnameVerifier(::pinFor))
            .connectionPool(pool)
    }

    private fun forgetSessions() {
        for (c in contexts) runCatching {
            val sessions = c.clientSessionContext
            sessions.ids.toList().forEach { id -> sessions.getSession(id)?.invalidate() }
        }
        for (p in pools) runCatching { p.evictAll() }
    }

    private val defaultVerifier: HostnameVerifier by lazy { OkHttpClient().hostnameVerifier }

    /** Pinned host: the leaf certificate must be the pinned one. Others: OkHttp's normal name check. */
    private class PinnedHostnameVerifier(private val pinFor: (String) -> String?) : HostnameVerifier {
        override fun verify(hostname: String, session: SSLSession): Boolean {
            val pin = pinFor(hostname.lowercase()) ?: return defaultVerifier.verify(hostname, session)
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull() ?: return false
            return matches(leaf.encoded, pin)
        }
    }

    /** Pinned host: only the pinned leaf certificate. Any other host, or one we can't tell: the system decides. */
    private class PinnedTrustManager(
        private val system: X509TrustManager,
        private val pinFor: (String) -> String?,
    ) : X509ExtendedTrustManager() {
        private fun checkPinned(chain: Array<out X509Certificate>?, pin: String) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("No certificate from the server")
            if (!matches(leaf.encoded, pin)) throw CertificateException("The server's certificate is not the one this TV was given")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            val pin = runCatching { (socket as? SSLSocket)?.handshakeSession?.peerHost }.getOrNull()?.let { pinFor(it.lowercase()) }
            when {
                pin != null -> checkPinned(chain, pin)
                system is X509ExtendedTrustManager -> system.checkServerTrusted(chain, authType, socket)
                else -> system.checkServerTrusted(chain, authType)
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            val pin = runCatching { engine?.handshakeSession?.peerHost ?: engine?.peerHost }.getOrNull()?.let { pinFor(it.lowercase()) }
            when {
                pin != null -> checkPinned(chain, pin)
                system is X509ExtendedTrustManager -> system.checkServerTrusted(chain, authType, engine)
                else -> system.checkServerTrusted(chain, authType)
            }
        }

        // No host known: only the normal system check (a pinned self-signed certificate fails here, safely).
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            system.checkServerTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            if (system is X509ExtendedTrustManager) system.checkClientTrusted(chain, authType, socket)
            else system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            if (system is X509ExtendedTrustManager) system.checkClientTrusted(chain, authType, engine)
            else system.checkClientTrusted(chain, authType)

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            system.checkClientTrusted(chain, authType)

        override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
    }
}
