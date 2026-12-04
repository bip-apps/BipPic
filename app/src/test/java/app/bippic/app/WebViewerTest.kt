package app.bippic.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Settings > "Open on another device: web viewer" and the Privacy check's web viewer line. */
class WebViewerTest {
    @Test fun theLinkIsTheServersOwnWebPath() {
        assertEquals("https://photos.example.org/web/", WebViewer.link("https://photos.example.org"))
        assertEquals("https://photos.example.org/web/", WebViewer.link(" https://photos.example.org/ "))
        assertEquals("https://192.168.1.20:8443/web/", WebViewer.link("https://192.168.1.20:8443"))
    }

    @Test fun noUsableAddressNoLink() {
        assertNull(WebViewer.link(""))
        assertNull(WebViewer.link("https://"))
        assertNull(WebViewer.link("http://photos.example.org"))       // HTTPS only, never plain HTTP
        assertNull(WebViewer.link("https://photos example.org"))
    }

    @Test fun privacyLineSaysHowManyBrowsersAndOpensTheList() {
        val none = PrivacyWords.webLine(0)
        assertEquals(PrivacyWords.Tone.GOOD, none.tone)
        assertNull(none.action)
        assertEquals("Web viewer: no browser is signed in as you.", none.text)
        assertEquals("Web viewer: 1 browser signed in", PrivacyWords.webLine(1).text)
        val two = PrivacyWords.webLine(2)
        assertEquals("Web viewer: 2 browsers signed in", two.text)
        assertEquals("See them", two.action)              // the list: each browser with its own Sign out
        assertEquals("See it", PrivacyWords.webLine(1).action)
        assertEquals("web", two.key)
    }
}
