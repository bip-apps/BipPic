package app.bipconnect

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Bip Connect local DNS-SD pilot. Discovery never grants trust: names received
 * over multicast are just hints. Do not resolve, connect, persist addresses,
 * trust advertised pins or send invitations/credentials based on these hints.
 * The existing QR/invite verification and confirmation paths remain unchanged.
 */
@Suppress("DEPRECATION")
private class LocalHomeScan(context: Context, private val onChange: (List<String>, Boolean, String?) -> Unit) {
    private val manager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val names = linkedSetOf<String>()
    private var stopped = false
    private var started = false
    private var requested = false
    private val timeout = Runnable { close("Search finished. You can still join with an invitation.") }

    private fun label(info: NsdServiceInfo): String? {
        if (info.serviceType.orEmpty().trimEnd('.') != "_bip-home._tcp") return null
        return info.serviceName.orEmpty().filter { !it.isISOControl() && it !in '\u202A'..'\u202E' && it !in '\u2066'..'\u2069' }
            .trim().take(48).ifBlank { null }
    }

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {
            main.post {
                started = true
                if (stopped) stopRequest()
            }
        }
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (!stopped && names.size < 8) {
                    label(info)?.let { names.add(it) }
                    onChange(names.toList(), true, null)
                }
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                if (!stopped) {
                    label(info)?.let { names.remove(it) }
                    onChange(names.toList(), true, null)
                }
            }
        }
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            main.post { requested = false; close("Nearby search unavailable. Use an invitation instead.") }
        }
        override fun onStopDiscoveryFailed(type: String, code: Int) {
            main.post { requested = false; if (!stopped) close("Nearby search stopped. Use an invitation instead.") }
        }
        override fun onDiscoveryStopped(type: String) {
            main.post { requested = false; if (!stopped) close("Nearby search finished.") }
        }
    }

    fun start() {
        if (manager == null) {
            close("Nearby search is unavailable on this device.")
            return
        }
        onChange(emptyList(), true, null)
        try {
            requested = true
            manager.discoverServices("_bip-home._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
            main.postDelayed(timeout, 7000)
        } catch (_: Exception) {
            requested = false
            close("Nearby search unavailable. Use an invitation instead.")
        }
    }

    private fun stopRequest() {
        if (!requested || !started) return
        requested = false
        runCatching { manager?.stopServiceDiscovery(listener) }
    }

    fun close(message: String? = null, notify: Boolean = true) {
        if (stopped) return
        stopped = true
        main.removeCallbacks(timeout)
        stopRequest()
        if (notify) onChange(names.toList(), false, message)
    }
}

/** Explicit, bounded local scan. Never connects or sends a pairing code. */
@Composable
fun NearbyHomes(enabled: Boolean = true) {
    val context = LocalContext.current
    var scan by remember { mutableStateOf<LocalHomeScan?>(null) }
    var results by remember { mutableStateOf<List<String>>(emptyList()) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose { scan?.close(notify = false) }
    }
    fun dismiss() {
        scan?.close(notify = false)
        running = false
        dialog = false
    }
    Button(
        enabled = enabled && !running,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            scan?.close(notify = false)
            dialog = true
            scan = LocalHomeScan(context) { names, busy, feedback ->
                results = names
                running = busy
                message = feedback
            }.also { it.start() }
        }
    ) { Text("Find my Bip Home") }
    if (dialog) {
        AlertDialog(
            onDismissRequest = { dismiss() },
            title = { Text("Nearby Bip Homes") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (running) Text("Looking on your home network…")
                    if (results.isNotEmpty()) {
                        Text("Found nearby · not yet verified", style = MaterialTheme.typography.labelMedium)
                        results.forEach { name -> Text(name, style = MaterialTheme.typography.bodyMedium) }
                        Text("Ask the owner of your home to show an invitation or installation QR code. A nearby name alone does not prove its identity.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!running && results.isEmpty()) Text("No Bip Home was announced nearby. You can still join with an invitation.")
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { TextButton(onClick = { dismiss() }) { Text("Done") } }
        )
    }
}
