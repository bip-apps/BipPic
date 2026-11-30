package app.bippic

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.mutableStateOf
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import app.bippic.app.AppRoot

class MainActivity : ComponentActivity() {
    /** Server address + code read from a vault pairing QR code: bippic://pair?server=...&code=... */
    val scanned = mutableStateOf<Pair<String, String>?>(null)
    val scanError = mutableStateOf<String?>(null)

    /** The address the passkey page came back with (bippic://oauth-callback?code=...&state=...). */
    val oauthCallback = mutableStateOf<Uri?>(null)

    /** A "Home Wi-Fi only" server to connect to (bippic://connect link or QR code), waiting for the OK. */
    val connect = mutableStateOf<app.bippic.immich.HomePin.Connect?>(null)
    val connectError = mutableStateOf<String?>(null)

    /** "Join a circle" (bippic://join link, invite QR code or typed code), waiting for the OK. */
    val join = mutableStateOf<app.bippic.immich.JoinLink.Join?>(null)
    /** The join the person said OK to: the sign-in screen opens its profile form with it. */
    val joinConfirmed = mutableStateOf<app.bippic.immich.JoinLink.Join?>(null)

    /** Where a tapped notification leads: sharing, family, update. */
    val openTarget = mutableStateOf<String?>(null)

    private var onScan: ((String) -> Unit)? = null

    private val qrScanner = registerForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@registerForActivityResult
        // The installer's QR code for a "Home Wi-Fi only" server, whatever scan was asked for.
        app.bippic.immich.HomePin.parseConnect(text)?.let { connect.value = it; onScan = null; return@registerForActivityResult }
        // A "Join a circle" app link, whatever scan was asked for (the confirm explains what happens).
        if (text.trim().startsWith("bippic://join", ignoreCase = true)) {
            onScan = null
            val j = app.bippic.immich.JoinLink.parse(text)
            if (j != null) join.value = j else connectError.value = "That invite is not valid (it needs an https address and a code)"
            return@registerForActivityResult
        }
        onScan?.let { it(text); onScan = null; return@registerForActivityResult }
        val uri = runCatching { Uri.parse(text) }.getOrNull()
        val server = uri?.getQueryParameter("server")
        val code = uri?.getQueryParameter("code")
        if (uri?.scheme == "bippic" && server != null && code != null) scanned.value = server to code
        else scanError.value = "That's not a BipPic QR code"
    }

    /** Vault pairing scan (result in [scanned]). */
    fun scanQr() = scan(null, "Point at the BipPic QR code")

    /** Any other scan: the text goes to [onResult]. */
    fun scan(onResult: ((String) -> Unit)?, prompt: String) {
        onScan = onResult
        qrScanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(prompt)
            .setBeepEnabled(false).setOrientationLocked(false))
    }

    /** Opens a web page inside the app (passkey pages), with the browser's own passkey support. */
    fun openPage(url: String) {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, Uri.parse(url))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        setContent { AppRoot(this) }
    }

    override fun onResume() {
        super.onResume()
        app.bippic.immich.Updater.onScreen = true
    }

    override fun onPause() {
        app.bippic.immich.Updater.onScreen = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra(app.bippic.notify.Notify.EXTRA_OPEN)?.let { openTarget.value = it }
        val data = intent?.data ?: return
        if (data.scheme == "bippic" && data.host == "oauth-callback") oauthCallback.value = data
        if (data.scheme == "bippic" && data.host == "connect") {
            val c = app.bippic.immich.HomePin.parseConnect(data.toString())
            if (c != null) connect.value = c else connectError.value = "That connect link is not valid (it needs an https address and a fingerprint)"
        }
        if (data.scheme == "bippic" && data.host == "join") {
            val j = app.bippic.immich.JoinLink.parse(data.toString())
            if (j != null) join.value = j else connectError.value = "That invite is not valid (it needs an https address and a code)"
        }
    }
}
