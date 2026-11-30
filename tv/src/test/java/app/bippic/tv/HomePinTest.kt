package app.bippic.tv

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Pure checks of the TV's "Home Wi-Fi only" address box and the fingerprint compare. */
class HomePinTest {
    private val abc = "abc".toByteArray()
    private val abcFp = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun matches() {
        assertTrue(HomePin.matches(abc, abcFp))
        assertFalse(HomePin.matches("abd".toByteArray(), abcFp))
    }

    @Test fun typedAddressWithFingerprint() {
        assertEquals("https://192.168.1.20:8443" to abcFp, HomePin.parseTyped("192.168.1.20:8443#fp=$abcFp"))
        assertEquals("https://192.168.1.20:8443" to abcFp, HomePin.parseTyped(" https://192.168.1.20:8443/#fp=${abcFp.uppercase()} "))
    }

    @Test fun typedAddressWithoutFingerprint() =
        assertEquals("https://photos.example.org" to null, HomePin.parseTyped("photos.example.org"))

    @Test fun typedConnectLink() =
        assertEquals("https://192.168.1.20:8443" to abcFp, HomePin.parseTyped("bippic://connect?u=https://192.168.1.20:8443&fp=$abcFp"))

    @Test fun badFingerprintIsRefused() = assertNull(HomePin.parseTyped("192.168.1.20:8443#fp=1234"))
}
