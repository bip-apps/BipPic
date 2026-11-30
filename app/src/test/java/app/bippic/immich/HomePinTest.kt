package app.bippic.immich

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Pure checks of the "Home Wi-Fi only" pinning: fingerprints and the connect link. */
class HomePinTest {
    // SHA-256 of the bytes "abc" (a well-known test vector), standing in for a certificate's DER bytes.
    private val abc = "abc".toByteArray()
    private val abcFp = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun fingerprintIsLowercaseHexSha256() = assertEquals(abcFp, HomePin.fingerprint(abc))

    @Test fun normalize() {
        assertEquals(abcFp, HomePin.normalize(abcFp.uppercase().chunked(2).joinToString(":")))
        assertNull(HomePin.normalize(abcFp.dropLast(1)))
        assertNull(HomePin.normalize(abcFp.dropLast(1) + "x"))
        assertNull(HomePin.normalize(null))
    }

    @Test fun matchesOnlyTheExactCertificate() {
        assertTrue(HomePin.matches(abc, abcFp))
        assertFalse(HomePin.matches("abd".toByteArray(), abcFp))
        assertFalse(HomePin.matches(abc, abcFp.replaceRange(0, 1, "c")))
        assertFalse(HomePin.matches(abc, null))
    }

    @Test fun connectLink() {
        val c = HomePin.parseConnect("bippic://connect?u=https%3A%2F%2F192.168.1.20%3A8443&fp=$abcFp")!!
        assertEquals("https://192.168.1.20:8443", c.url)
        assertEquals("192.168.1.20", c.host)
        assertEquals(abcFp, c.fingerprint)
        // Unencoded address works too.
        assertEquals("https://192.168.1.20:8443", HomePin.parseConnect("bippic://connect?u=https://192.168.1.20:8443/&fp=$abcFp")!!.url)
    }

    @Test fun badConnectLinksAreRefused() {
        assertNull(HomePin.parseConnect("bippic://connect?u=http://192.168.1.20:8443&fp=$abcFp"))   // not https
        assertNull(HomePin.parseConnect("bippic://connect?u=https://192.168.1.20:8443"))           // no pin
        assertNull(HomePin.parseConnect("bippic://connect?u=https://192.168.1.20:8443&fp=abc"))    // bad pin
        assertNull(HomePin.parseConnect("bippic://pair?server=x&code=y"))
        assertNull(HomePin.parseConnect(null))
    }
}
