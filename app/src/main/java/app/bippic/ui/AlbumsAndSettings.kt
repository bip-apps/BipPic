package app.bippic.ui

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.bippic.BuildConfigInfo
import app.bippic.MainActivity
import app.bippic.backup.BackupWorker
import app.bippic.backup.Status
import app.bippic.data.Account
import app.bippic.data.LocalDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun AlbumsScreen(account: Account, version: Int, onOpen: (Shelf) -> Unit) {
    val albums by produceState(emptyList<Pair<LocalDb.Album, LocalDb.Photo?>>(), version) {
        value = withContext(Dispatchers.IO) { account.db.albums().map { it to account.db.inAlbum(it.id).firstOrNull() } }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Albums", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        ShelfRow(Icons.Default.Favorite, "Favourites") { onOpen(Shelf.Favourites) }
        albums.forEach { (album, cover) ->
            Row(Modifier.fillMaxWidth().clickable { onOpen(Shelf.InAlbum(album)) }, verticalAlignment = Alignment.CenterVertically) {
                if (cover != null) Thumbnail(cover, Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)))
                else Icon(Icons.Default.PhotoAlbum, null, Modifier.size(64.dp))
                Text(album.name, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        HorizontalDivider()
        ShelfRow(Icons.Default.Delete, "Trash") { onOpen(Shelf.Trash) }
    }
}

@Composable
private fun ShelfRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(28.dp))
        Text(label, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun SettingsScreen(activity: MainActivity, account: Account, onSignedOut: () -> Unit) {
    val progress by Status.progress.collectAsState()
    var settings by remember { mutableStateOf(Status.settings(activity)) }
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var confirmSignOut by remember { mutableStateOf(false) }
    val me by produceState<JSONObject?>(null) { value = runCatching { withContext(Dispatchers.IO) { account.api().me() } }.getOrNull() }
    val backedUp by produceState(0, progress) { value = withContext(Dispatchers.IO) { account.db.uploadedCount() } }

    // "Free up space": Android asks the person to confirm; nothing is deleted silently.
    var pendingDelete by remember { mutableStateOf<List<String>>(emptyList()) }
    val deleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            val done = pendingDelete
            scope.launch { withContext(Dispatchers.IO) { account.db.forgetUploaded(done) } }
            message = "Freed space: ${done.size} items removed from this phone (they stay in BipPic)."
        }
        pendingDelete = emptyList()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

        Text("Backup", style = MaterialTheme.typography.titleMedium)
        Text(when {
            progress.running && progress.pending > 0 -> "Backing up… ${progress.pending} left"
            progress.error != null -> "Paused: ${progress.error}"
            progress.lastRun > 0 -> "Up to date · checked ${DateUtils.getRelativeTimeSpanString(progress.lastRun)}"
            else -> "Waiting for the first backup"
        })
        Text("$backedUp items from this phone are in BipPic", style = MaterialTheme.typography.bodySmall)
        Toggle("Only on Wi-Fi", settings.wifiOnly) { settings = settings.copy(wifiOnly = it); Status.saveSettings(activity, settings) }
        Toggle("Only while charging", settings.chargingOnly) { settings = settings.copy(chargingOnly = it); Status.saveSettings(activity, settings) }
        Button(onClick = { BackupWorker.runNow(activity); message = "Backup started" }) { Text("Back up now") }

        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT < 30) { message = "Needs Android 11 or newer"; return@OutlinedButton }
            scope.launch {
                val uris = withContext(Dispatchers.IO) { account.db.uploadedUris() }
                if (uris.isEmpty()) { message = "Nothing to remove yet"; return@launch }
                pendingDelete = uris
                val pi = MediaStore.createDeleteRequest(activity.contentResolver, uris.map(Uri::parse))
                deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }
        }) { Text("Free up space on this phone") }
        Text("Removes from this phone the photos and videos already safe in BipPic. Android asks you first.",
            style = MaterialTheme.typography.bodySmall)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        HorizontalDivider()
        Text("Account", style = MaterialTheme.typography.titleMedium)
        me?.let {
            Text("${it.optString("name")} · ${it.optInt("files")} items · ${android.text.format.Formatter.formatFileSize(activity, it.optLong("bytes_used"))}")
            Text("Server ${account.serverUrl} · version ${it.optString("server_version")}", style = MaterialTheme.typography.bodySmall)
        } ?: Text("Server not reachable right now", style = MaterialTheme.typography.bodySmall)
        Text("This phone: ${account.deviceName} · BipPic ${BuildConfigInfo.versionName(activity)}",
            style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { confirmSignOut = true }) { Text("Remove BipPic from this phone", color = MaterialTheme.colorScheme.error) }
    }
    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        title = { Text("Remove from this phone?") },
        text = { Text("Your photos stay safe on your home server. To use BipPic here again you'll need a new pairing code and your passphrase or recovery key.") },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; account.signOut(); onSignedOut() }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}
