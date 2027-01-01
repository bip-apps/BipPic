package app.bipconnect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.*
import kotlin.coroutines.resume

/**
 * Bounded discovery matching only the private QR device ID. The DNS-SD endpoint
 * is untrusted until its certificate is verified by BoxOwnership.
 */
@Suppress("DEPRECATION")
private suspend fun discoverBox(context: Context, label: BoxOwnership.Label): BoxOwnership.Endpoint? =
    withTimeoutOrNull(14000) {
        suspendCancellableCoroutine { cont ->
            val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            if (manager == null) { cont.resume(null); return@suspendCancellableCoroutine }
            val main = Handler(Looper.getMainLooper())
            var finished = false
            var started = false
            var resolving = false
            var requested = false
            lateinit var listener: NsdManager.DiscoveryListener
            fun cleanup() {
                if (requested && started) {
                    requested = false
                    runCatching { manager.stopServiceDiscovery(listener) }
                }
            }
            fun finish(value: BoxOwnership.Endpoint?) {
                if (finished) return
                finished = true
                cleanup()
                if (cont.isActive) cont.resume(value)
            }
            fun matches(info: NsdServiceInfo) =
                info.serviceName == "Bip Box ${label.id}" &&
                    info.serviceType.orEmpty().trimEnd('.') == "_bip-box._tcp"
            listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) { main.post { started = true; if (finished) cleanup() } }
                override fun onServiceFound(info: NsdServiceInfo) { main.post {
                    if (finished || resolving || !matches(info)) return@post
                    resolving = true
                    try {
                        manager.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { main.post { resolving = false } }
                            override fun onServiceResolved(info: NsdServiceInfo) { main.post {
                                if (finished) return@post
                                resolving = false
                                val endpoint = runCatching {
                                    require(matches(info))
                                    require(info.attributes["v"]?.toString(Charsets.US_ASCII) == "1")
                                    require(info.attributes["id"]?.toString(Charsets.US_ASCII) == label.id)
                                    BoxOwnership.Endpoint(requireNotNull(info.host?.hostAddress), info.port)
                                }.getOrNull()
                                if (endpoint != null) finish(endpoint)
                            } }
                        })
                    } catch (_: Exception) { resolving = false }
                } }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onStartDiscoveryFailed(type: String, error: Int) { main.post { requested = false; finish(null) } }
                override fun onStopDiscoveryFailed(type: String, error: Int) { main.post { requested = false; finish(null) } }
                override fun onDiscoveryStopped(type: String) { main.post { requested = false; finish(null) } }
            }
            cont.invokeOnCancellation { main.post { finished = true; cleanup() } }
            try {
                requested = true
                manager.discoverServices("_bip-box._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Exception) { requested = false; finish(null) }
        }
    }

@Composable
internal fun BoxOwnershipDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { BoxOwnerStore(context) }
    var label by remember { mutableStateOf<BoxOwnership.Label?>(null) }
    var code by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun read(value: String) {
        label = runCatching { BoxOwnership.parse(value) }.getOrNull()
        code = ""
        error = if (label == null) "This is not a Bip Box ownership QR." else null
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result -> result.contents?.let { read(it) } }
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(if (done) "Bip Box ownership verified" else "Activate my Bip Box") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    done -> {
                        Text("Your ownership was verified through an encrypted connection.", color = MaterialTheme.colorScheme.primary)
                        Text("Your ownership key is protected on this phone. This development pilot does not install Bip Home or connect your media yet.")
                        Text("Use this same app to retry or verify ownership. Other Bip apps and family devices will join through authorized invitations in a later stage.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    label != null -> {
                        Text("Ready to find your box", style = MaterialTheme.typography.titleMedium)
                        Text("Keep the phone on the same home Wi-Fi. Bip Connect will find the matching box and verify the certificate from your private QR before sending the ownership claim.")
                        Text("Only activate a Bip Box you own. This pilot requires the local ownership listener to be armed. No server passwords or domain needed.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        Text("Connect your Bip Box to power and your home network.")
                        Text("Scan the private ownership QR provided with your own Bip Box. Never share its QR or code.")
                        OutlinedButton(enabled = !working, modifier = Modifier.fillMaxWidth(), onClick = {
                            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("Scan your private Bip Box ownership QR").setBeepEnabled(false).setOrientationLocked(false))
                        }) { Text("Scan ownership QR") }
                        OutlinedTextField(code, { code = it.take(180); error = null }, singleLine = true,
                            label = { Text("Or paste ownership code") }, modifier = Modifier.fillMaxWidth(),
                            visualTransformation = PasswordVisualTransformation())
                        Text("Development preview · automatic first-boot activation is not enabled yet.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (working) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Finding and verifying your Bip Box…") }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                done -> Button(onClick = onDismiss) { Text("Done") }
                label == null -> Button(enabled = code.isNotBlank() && !working, onClick = { read(code) }) { Text("Next") }
                else -> Button(enabled = !working, onClick = {
                    val selected = label ?: return@Button
                    working = true; error = null
                    scope.launch {
                        try {
                            val previous = withContext(Dispatchers.IO) { store.load(selected) }
                            // A lost reply may have withdrawn DNS-SD. Retry authenticated
                            // status at the saved endpoint before discovery.
                            val recovered = previous?.let {
                                withContext(Dispatchers.IO) {
                                    try { BoxOwnership.status(selected, it.endpoint, it.owner) }
                                    catch (_: Exception) { false }
                                }
                            } ?: false
                            val ok = if (recovered) true else {
                                val endpoint = discoverBox(context, selected) ?: previous?.endpoint
                                    ?: throw IllegalStateException("No matching announcement")
                                withContext(Dispatchers.IO) {
                                    val record = store.prepare(selected, endpoint)
                                    BoxOwnership.status(selected, endpoint, record.owner) ||
                                        BoxOwnership.claim(selected, endpoint, record.owner)
                                }
                            }
                            if (!ok) throw IllegalStateException("Claim refused")
                            done = true; label = null
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) {
                            error = "Couldn't verify ownership. Keep the box on home Wi-Fi, check its local activation window and scan the original QR again. A saved ownership attempt will be reused safely."
                        } finally { working = false }
                    }
                }) { Text(if (working) "Verifying…" else "Find and activate") }
            }
        },
        dismissButton = if (!done) {
            { TextButton(enabled = !working, onClick = { if (label != null) { label = null; error = null } else onDismiss() }) {
                Text(if (label != null) "Back" else "Cancel")
            } }
        } else null
    )
}
