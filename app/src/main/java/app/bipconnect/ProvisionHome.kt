package app.bipconnect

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owner-initiated, phone-only preflight. No passwords in saved state, logs, or analytics. */
@Composable
fun ProvisionHomeDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<SshProvisionCheck.Target?>(null) }
    var confirmed by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<SshProvisionCheck.Report?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun readCode(value: String) {
        code = value.take(150)
        target = runCatching { SshProvisionCheck.parse(code) }.getOrNull()
        confirmed = false
        password = ""
        report = null
        error = if (target == null) "This is not a valid local Bip Home setup code." else null
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { readCode(it) }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) { password = ""; onDismiss() } },
        title = { Text(if (report != null) "Computer checked" else "Set up a new Bip Home") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val r = report
                val t = target
                when {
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
                        Text("This development pilot checks compatibility only. No files, services or administrator settings were changed. Automatic installation is not available yet.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    t == null -> {
                        Text("Use your own Linux computer with SSH already enabled. On that computer, open the official Bip Home setup tool and display its phone setup code.")
                        Text("Development command: bash install.sh --phone-code", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = {
                            scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("Scan the setup code from your own computer").setBeepEnabled(false).setOrientationLocked(false))
                        }, modifier = Modifier.fillMaxWidth()) { Text("Scan setup code") }
                        OutlinedTextField(code, { code = it.take(150); error = null }, label = { Text("Or paste setup code") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true)
                        Text("The code contains the computer's public SSH identity, not a password.", style = MaterialTheme.typography.bodySmall)
                    }
                    else -> {
                        Text("Computer: ${t.host}:${t.port}", style = MaterialTheme.typography.titleMedium)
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
                report != null -> TextButton(onClick = onDismiss) { Text("Done") }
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
                                report = withContext(Dispatchers.IO) { SshProvisionCheck.check(selected, account, secret) }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Never show SSH exceptions, remote stderr, addresses or authentication details in logs.
                                error = "Couldn't verify or sign in to this computer. Check the setup code, SSH account and network. No installation attempted."
                            } finally {
                                secret.fill(0)
                                busy = false
                            }
                        }
                    }) { Text(if (busy) "Checking…" else "Check computer") }
            }
        },
        dismissButton = {
            if (report == null) TextButton(enabled = !busy, onClick = {
                password = ""
                if (target != null) { target = null; confirmed = false; error = null } else onDismiss()
            }) { Text(if (target != null) "Back" else "Cancel") }
        }
    )
}
