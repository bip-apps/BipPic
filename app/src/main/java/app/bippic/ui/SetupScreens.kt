package app.bippic.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.MainActivity
import app.bippic.crypto.RecoveryKey
import app.bippic.data.Account
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun SetupPage(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        content()
    }
}

/** Busy flag + error text + a coroutine runner off the main thread. */
@Composable
private fun rememberTask(): Triple<Boolean, String?, (suspend () -> Unit) -> Unit> {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val run: (suspend () -> Unit) -> Unit = { block ->
        if (!busy) scope.launch {
            busy = true; error = null
            try { withContext(Dispatchers.IO) { block() } } catch (e: Exception) { error = e.message ?: "Something went wrong" }
            busy = false
        }
    }
    return Triple(busy, error, run)
}

@Composable
fun PairScreen(activity: MainActivity, account: Account, onDone: () -> Unit) {
    var server by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    val (busy, error, run) = rememberTask()
    val scanned = activity.scanned.value
    val pair: (String, String) -> Unit = { s, c -> run { account.pair(s, c); withContext(Dispatchers.Main) { onDone() } } }
    LaunchedEffect(scanned) {
        scanned?.let { (s, c) -> server = s; code = c; activity.scanned.value = null; pair(s, c) }
    }
    SetupPage("Welcome to BipPic") {
        Text("Your photos are encrypted on this phone before they go to your home server. " +
            "Nobody else can see them, not even the server.")
        Button(onClick = { activity.scanQr() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Scan the QR code") }
        Text("Or type the server address and the 8-letter code:", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(server, { server = it }, label = { Text("Server address") }, singleLine = true,
            placeholder = { Text("myserver.tail1234.ts.net:8443") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(code, { code = it.uppercase().take(12) }, label = { Text("Code") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Button(onClick = { pair(server, code) }, enabled = !busy && server.isNotBlank() && code.length >= 8,
            modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Connecting…" else "Connect") }
        (error ?: activity.scanError.value)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun NewKeysScreen(account: Account, onDone: () -> Unit) {
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val (busy, error, run) = rememberTask()
    SetupPage("Choose a passphrase") {
        Text("It unlocks your photos on a new phone. Choose a few words only you know " +
            "(at least 10 characters). The server never sees it.")
        OutlinedTextField(pass, { pass = it }, label = { Text("Passphrase") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(again, { again = it }, label = { Text("Same passphrase again") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        val mismatch = again.isNotEmpty() && again != pass
        if (mismatch) Text("The two are not the same", color = MaterialTheme.colorScheme.error)
        Button(onClick = { run { account.createKeys(pass); withContext(Dispatchers.Main) { onDone() } } },
            enabled = !busy && pass.length >= 10 && pass == again, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Making your keys… (a few seconds)" else "Continue")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
fun RecoveryKeyScreen(account: Account, onDone: () -> Unit) {
    val key = remember { account.pendingRecoveryKey() ?: "" }
    var checking by remember { mutableStateOf(false) }
    val positions = remember { RecoveryKey.checkPositions() }
    val typed = remember { mutableStateOf(List(3) { "" }) }
    var wrong by remember { mutableStateOf(false) }
    if (!checking) SetupPage("Your recovery key") {
        Text("Write it on paper and keep it safe. If you lose all your phones AND forget your passphrase, " +
            "this key is the only way to get your photos back. Nobody can reset it for you.")
        Card(Modifier.fillMaxWidth()) {
            Text(key.chunked(20).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 20.sp,
                lineHeight = 30.sp, modifier = Modifier.padding(16.dp))
        }
        Text("No screenshot: they can end up in a cloud backup.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { checking = true }, modifier = Modifier.fillMaxWidth()) { Text("I wrote it down") }
    } else SetupPage("Check your recovery key") {
        Text("Type these groups from your paper (each group is 4 characters).")
        positions.forEachIndexed { i, pos ->
            OutlinedTextField(typed.value[i], { v -> typed.value = typed.value.toMutableList().also { it[i] = v.take(4) } },
                label = { Text("Group $pos") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        if (wrong) Text("That doesn't match. Look at your paper again.", color = MaterialTheme.colorScheme.error)
        Row {
            OutlinedButton(onClick = { checking = false; wrong = false }) { Text("Show it again") }
            Spacer(Modifier.width(12.dp))
            Button(onClick = { if (account.confirmRecovery(positions, typed.value)) onDone() else wrong = true }) { Text("Check") }
        }
    }
}

@Composable
fun UnlockScreen(account: Account, onDone: () -> Unit) {
    var secret by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val (busy, error, run) = rememberTask()
    SetupPage("Unlock your photos") {
        Text("This account already has photos. Type your passphrase, or your recovery key.")
        OutlinedTextField(secret, { secret = it; wrong = false }, label = { Text("Passphrase or recovery key") },
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            run {
                val ok = account.unlock(secret)
                withContext(Dispatchers.Main) { if (ok) onDone() else wrong = true }
            }
        }, enabled = !busy && secret.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Unlocking…" else "Unlock")
        }
        if (wrong) Text("That doesn't open your photos. Check it and try again.", color = MaterialTheme.colorScheme.error)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
