package app.bipconnect

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owner-initiated setup over a verified SSH connection. No passwords in saved state, logs, or analytics. */
@Composable
fun ProvisionHomeDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var boxFlow by remember { mutableStateOf(false) }
    if (boxFlow) {
        BoxOwnershipDialog { boxFlow = false }
        return
    }
    var wizard by remember { mutableStateOf<SshProvisionCheck.WizardSession?>(null) }
    var lanWizard by remember { mutableStateOf<LanProvision.Session?>(null) }
    val connected = wizard != null || lanWizard != null
    DisposableEffect(lanWizard) {
        val active = lanWizard
        onDispose { active?.close() }
    }
    DisposableEffect(wizard) {
        val active = wizard
        onDispose { active?.close() }
    }
    fun openBrowser(url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    var showAdvanced by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<SshProvisionCheck.Target?>(null) }
    var lanTarget by remember { mutableStateOf<LanProvision.Target?>(null) }
    var confirmed by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<SshProvisionCheck.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun readCode(value: String) {
        code = value.take(320)
        lanTarget = runCatching { LanProvision.parse(code) }.getOrNull()
        target = if (lanTarget == null) runCatching { SshProvisionCheck.parse(code) }.getOrNull() else null
        if (target != null || lanTarget != null) code = ""
        confirmed = false
        password = ""
        report = null
        error = if (target == null && lanTarget == null) "This is not a valid local Bip Home setup code." else null
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { readCode(it) }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) { password = ""; onDismiss() } },
        title = { Text(if (connected) "Finish setup" else if (report != null) "Computer checked" else "Set up a new Bip Home") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val r = report
                val t = target
                when {
                    connected -> {
                        Text("The setup page is connected through an encrypted private connection.", color = MaterialTheme.colorScheme.primary)
                        Text("Finish in the browser. Keep this connection open until installation completes. You can return here to close it; the connection expires after 30 minutes.")
                        Text("The server owner authorized the wizard on the computer. The browser opens a local address; do not enter credentials if the address changes or the connection has closed.", style = MaterialTheme.typography.bodySmall)
                    }
                    r != null -> {
                        Text("SSH identity verified and account accepted.", color = MaterialTheme.colorScheme.primary)
                        Text("Computer: ${r.os} · ${r.arch}")
                        Text("Memory: ${r.memoryKiB / 1048576L} GiB")
                        Text("Free space at /opt: ${r.diskKiB / 1048576L} GiB")
                        Text(if (r.docker) "Docker found" else "Docker not found")
                        Text(when (r.existing) {
                            "1" -> "Existing Bip Home detected. Use its management workflow."
                            "unknown" -> "A Bip Home directory exists. Inspect it before installing."
                            else -> "No configuration found at the standard path."
                        })
                        Text(if (r.meetsBasicRequirements()) "Basic compatibility checks passed."
                             else "This computer needs attention before installation.",
                            style = MaterialTheme.typography.titleSmall)
                        Text("This code only checks compatibility. No files, services or administrator settings were changed. To install, prepare the computer locally and scan its private wizard code.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    lanTarget != null -> {
                        Text("Connect to your computer", style = MaterialTheme.typography.titleMedium)
                        Text(lanTarget!!.host)
                        Text("No server password required. The connection is encrypted and verifies the certificate from your QR code.")
                        Row {
                            Checkbox(checked = confirmed, enabled = !busy, onCheckedChange = { confirmed = it })
                            Text("I scanned this code directly from my own computer.", modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    t == null -> {
                        Text("Create your own home server", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick = { boxFlow = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Activate my Bip Box")
                        }
                        Text("Already have a computer? Continue below.", style = MaterialTheme.typography.bodySmall)
                        Text("1. Prepare your computer", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        Text("With a screen: open the matching development Bip Home Setup on your Linux computer, choose On my phone, and approve preparation.")
                        Text("No screen? In your existing trusted Linux terminal, run bip-home-headless after installing the verified setup package. Copy the private code if using the same phone.", style = MaterialTheme.typography.bodySmall)
                        Text("Windows setup is not available yet. You can also finish the Linux setup on the computer itself.", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            try { openBrowser("https://bip-apps.github.io/home/#phone-setup") }
                            catch (_: Exception) { error = "Open bip-apps.github.io/home on your computer for the illustrated guide." }
                        }, modifier = Modifier.fillMaxWidth()) { Text("View step-by-step guide") }
                        Text("2. Connect to your computer", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        Text("Keep your phone and computer on the same home Wi-Fi. Scan the private code displayed by the setup tool. Advanced SSH setup remains available on a configured private network.")
                        OutlinedButton(onClick = {
                            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("Scan the setup code from your own computer").setBeepEnabled(false).setOrientationLocked(false))
                        }, modifier = Modifier.fillMaxWidth()) { Text("Scan setup code") }
                        OutlinedTextField(code, { code = it.take(320); error = null }, label = { Text("Or paste setup code") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation())
                        Text("Scan only a code shown on your computer. A prepared wizard code is private and works once. Don't share it.", style = MaterialTheme.typography.bodySmall)
                        Text("3. Install and verify", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        Text("After the verified connection, choose your apps and home Wi-Fi in the secure setup page. The server must confirm installation before you pair devices.")
                        TextButton(onClick = { showAdvanced = !showAdvanced }) {
                            Text(if (showAdvanced) "Hide advanced Linux instructions" else "Advanced Linux instructions")
                        }
                        if (showAdvanced) {
                            Text("For administrators using the matching verified development bundle: sudo bash install.sh --phone-prepare opens the locally authorized wizard. bash install.sh --phone-code only checks compatibility.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    else -> {
                        Text("Computer: ${t.host}:${t.port}", style = MaterialTheme.typography.titleMedium)
                        if (t.isWizard()) Text("Open the locally approved installation wizard.")
                        Text("SSH identity: ${t.fingerprint}", style = MaterialTheme.typography.bodySmall)
                        Row {
                            Checkbox(checked = confirmed, enabled = !busy, onCheckedChange = { confirmed = it; if (!it) password = "" })
                            Text("I obtained this code directly from my own computer and trust this identity.",
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        }
                        if (confirmed) {
                            OutlinedTextField(username, { username = it.take(32); error = null }, enabled = !busy,
                                label = { Text("Existing Linux username") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(password, { password = it.take(256); error = null }, enabled = !busy,
                                label = { Text("SSH login password") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                                visualTransformation = PasswordVisualTransformation())
                            Text("The password is sent only through a verified SSH connection to this computer. It is not saved. Key-only SSH accounts are not supported by this pilot. No sudo password is needed.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                connected -> Button(onClick = {
                    try { openBrowser(lanWizard?.homeUrl() ?: wizard!!.homeUrl()) }
                    catch (_: Exception) { error = "The setup connection closed or no browser is available. Return to the computer for a new code." }
                }) { Text("Open setup page") }
                report != null -> TextButton(onClick = onDismiss) { Text("Done") }
                lanTarget != null -> Button(enabled = confirmed && !busy, onClick = {
                    val selected = lanTarget ?: return@Button
                    busy = true
                    error = null
                    scope.launch {
                        val opened = java.util.concurrent.atomic.AtomicReference<LanProvision.Session?>()
                        try {
                            val active = withContext(Dispatchers.IO) {
                                LanProvision.openWizard(selected).also { opened.set(it) }
                            }
                            lanWizard = active
                            opened.set(null)
                            lanTarget = null
                            openBrowser(active.takeSetupUrl())
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            lanWizard?.close(); lanWizard = null
                            error = "Couldn't connect. Keep the computer window open, use the same home Wi-Fi and generate a fresh code if needed."
                        } finally {
                            opened.getAndSet(null)?.close()
                            busy = false
                        }
                    }
                }) { Text(if (busy) "Connecting…" else "Open secure setup") }
                target == null -> Button(enabled = code.isNotBlank(), onClick = { readCode(code) }) { Text("Next") }
                else -> Button(enabled = !busy && confirmed && SshProvisionCheck.validUser(username) && password.isNotBlank(),
                    onClick = {
                        val selected = target ?: return@Button
                        val account = username
                        val secret = password.toByteArray(Charsets.UTF_8)
                        password = ""
                        error = null
                        busy = true
                        scope.launch {
                            try {
                                if (selected.isWizard()) {
                                    // Close even if the composition is cancelled before the result is delivered.
                                    val opened = java.util.concurrent.atomic.AtomicReference<SshProvisionCheck.WizardSession?>()
                                    try {
                                        val active = withContext(Dispatchers.IO) {
                                            SshProvisionCheck.openWizard(selected, account, secret).also { opened.set(it) }
                                        }
                                        wizard = active
                                        opened.set(null)
                                        target = null
                                        openBrowser(active.takeSetupUrl())
                                    } finally { opened.getAndSet(null)?.close() }
                                } else {
                                    report = withContext(Dispatchers.IO) { SshProvisionCheck.check(selected, account, secret) }
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Never show SSH exceptions, remote stderr, addresses or authentication details in logs.
                                wizard?.close(); wizard = null
                                error = "Couldn't open the verified connection. Check the setup code, SSH account, browser and network."
                            } finally {
                                secret.fill(0)
                                busy = false
                            }
                        }
                    }) { Text(if (busy) "Connecting…" else if (target?.isWizard() == true) "Open secure setup" else "Check computer") }
            }
        },
        dismissButton = {
            if (connected) TextButton(onClick = { wizard?.close(); wizard = null; lanWizard?.close(); lanWizard = null; onDismiss() }) { Text("Close connection") }
            else if (report == null) TextButton(enabled = !busy, onClick = {
                password = ""
                if (target != null || lanTarget != null) { target = null; lanTarget = null; confirmed = false; error = null } else onDismiss()
            }) { Text(if (target != null || lanTarget != null) "Back" else "Cancel") }
        }
    )
}
