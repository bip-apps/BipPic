package app.bippic.immich

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** "Join a circle" links: the app link (bippic://join), the invite page and typed codes. */
class JoinLinkTest {
    private val fp = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val code = "Ab3_x-Yz0123456789abcdef"

    @Test fun appLinkFromTheServer() {
        // Exactly what the server's app_link gives (Python urllib.parse.quote(url, safe="")).
        val j = JoinLink.parse("bippic://join?s=https%3A%2F%2Fphotos.example.org&c=$code")!!
        assertEquals("https://photos.example.org", j.base)
        assertEquals(code, j.code)
        assertNull(j.fingerprint)
        assertEquals("photos.example.org", j.host)
    }

    @Test fun homeServerWithPortAndFingerprint() {
        val j = JoinLink.parse("bippic://join?s=https%3A%2F%2F192.168.1.20%3A8443%2F&c=$code&fp=${fp.uppercase()}")!!
        assertEquals("https://192.168.1.20:8443", j.base)
        assertEquals(fp, j.fingerprint)
        assertEquals("192.168.1.20", j.host)
    }

    @Test fun refusesBadLinks() {
        assertNull(JoinLink.parse("bippic://join?s=http%3A%2F%2Fphotos.example.org&c=$code"))       // not https
        assertNull(JoinLink.parse("bippic://join?s=https%3A%2F%2Fphotos.example.org"))               // no code
        assertNull(JoinLink.parse("bippic://join?s=https%3A%2F%2Fphotos.example.org&c=a%20b"))       // bad code
        assertNull(JoinLink.parse("bippic://join?s=https%3A%2F%2Fphotos.example.org&c=$code&fp=abc")) // bad pin
        assertNull(JoinLink.parse("bippic://join?s=https%3A%2F%2Fevil.org%2Fx&c=$code"))             // a path
        assertNull(JoinLink.parse("bippic://connect?u=https%3A%2F%2Fa.org&fp=$fp"))
        assertNull(JoinLink.parse("hello"))
        assertNull(JoinLink.parse(null))
    }

    @Test fun invitePage() {
        val j = JoinLink.parse("https://photos.example.org/join/$code")!!
        assertEquals(JoinLink.Join("https://photos.example.org", code), j)
        assertNull(JoinLink.parse("https://photos.example.org/join/$code/BipPic.apk"))
        assertNull(JoinLink.parse("http://photos.example.org/join/$code"))
    }

    @Test fun typedByHand() {
        assertEquals(JoinLink.Join("https://photos.example.org", code), JoinLink.fromTyped("photos.example.org/", " $code "))
        assertEquals(JoinLink.Join("https://192.168.1.20:8443", code), JoinLink.fromTyped("https://192.168.1.20:8443", code))
        // The whole link pasted in the code field wins over the address.
        assertEquals("https://b.org", JoinLink.fromTyped("", "https://b.org/join/$code")!!.base)
        assertNull(JoinLink.fromTyped("http://photos.example.org", code))
        assertNull(JoinLink.fromTyped("", code))
        assertNull(JoinLink.fromTyped("photos.example.org", "short"))
    }

    @Test fun appLinkRoundTrip() {
        val j = JoinLink.Join("https://192.168.1.20:8443", code, fp)
        val link = JoinLink.appLink(j)
        assertEquals("bippic://join?s=https%3A%2F%2F192.168.1.20%3A8443&c=$code&fp=$fp", link)
        assertEquals(j, JoinLink.parse(link))
    }

    @Test fun invitePageWithFingerprintFragment() {
        val j = JoinLink.parse("https://192.168.1.20:8443/join/$code#fp=$fp")!!
        assertEquals(JoinLink.Join("https://192.168.1.20:8443", code, fp), j)
        assertEquals(j, JoinLink.parse("https://192.168.1.20:8443/join/$code#fp=${fp.uppercase()}"))
        assertNull(JoinLink.parse("https://192.168.1.20:8443/join/$code#fp=abc"))     // bad pin: refused
        assertNull(JoinLink.parse("https://192.168.1.20:8443/join/$code#x=1"))
        assertEquals("https://192.168.1.20:8443/join/$code#fp=$fp", JoinLink.qrLink(j))
        assertEquals("https://a.org/join/$code", JoinLink.qrLink(JoinLink.Join("https://a.org", code)))
        // Pasted in "Type a code": the pin comes along.
        assertEquals(fp, JoinLink.fromTyped("", "https://192.168.1.20:8443/join/$code#fp=$fp")!!.fingerprint)
    }

    @Test fun plainServerAddressIsNotAnInviteButCanSignIn() {
        // The admin page's "(or scan this code)": the server's own address.
        assertEquals(JoinLink.Address("https://photos.example.org"), JoinLink.serverAddress("https://photos.example.org/"))
        assertEquals(JoinLink.Address("https://192.168.1.20:8443", fp),
            JoinLink.serverAddress(" https://192.168.1.20:8443#fp=${fp.uppercase()} "))
        assertNull(JoinLink.serverAddress("https://photos.example.org/join/$code"))   // an invite: joined, not this
        assertNull(JoinLink.serverAddress("http://photos.example.org"))               // not https
        assertNull(JoinLink.serverAddress("https://photos.example.org/admin"))        // a path
        assertNull(JoinLink.serverAddress("https://photos.example.org/?x=1"))         // a query
        assertNull(JoinLink.serverAddress("https://192.168.1.20:8443#fp=abc"))        // bad pin: never without it
        assertNull(JoinLink.serverAddress("https://a.org#other"))
        assertNull(JoinLink.serverAddress("hello"))
        assertNull(JoinLink.serverAddress(null))
    }

    @Test fun kidSignInCodeIsAnOrdinaryJoinLink() {
        // A kid's sign-in QR code (no email) has the same forms as an invite: only a one-time code, never a key.
        // The server's sign-in-code answer, for a "Home Wi-Fi only" server and for a domain.
        val home = JoinLink.parse("https://192.168.1.20:7444/join/$code#fp=$fp")!!
        assertEquals("https://192.168.1.20:7444", home.base)
        assertEquals(code, home.code)
        assertEquals(fp, home.fingerprint)
        val domain = JoinLink.parse("https://photos.example.org/join/$code")!!
        assertNull(domain.fingerprint)
        // The phone asks the server what it is before anything: GET <base>/join/<code>/about.
        assertEquals("https://photos.example.org/join/$code", JoinLink.qrLink(domain))
        // Never mistaken for the server's own address (that is "Sign in with it").
        assertNull(JoinLink.serverAddress("https://photos.example.org/join/$code"))
        // Only the code part, no extra path such as /about or /kid.
        assertNull(JoinLink.parse("https://photos.example.org/join/$code/kid"))
    }
}
