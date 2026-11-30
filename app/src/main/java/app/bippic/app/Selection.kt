package app.bippic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.TvOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.bippic.immich.Family
import app.bippic.immich.Immich
import app.bippic.library.Images
import app.bippic.library.Item
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** While selecting, the app's tab bar steps aside for the action dock. */
object SelectionUi { var active by androidx.compose.runtime.mutableStateOf(false) }

/** Top of the screen while selecting: close, how many, select all. One clean line. */
@Composable
fun SelectionHeader(count: Int, total: Int, onClear: () -> Unit, onSelectAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Gold.s2, vertical = Gold.s2),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClear) { Icon(Icons.Default.Close, "Stop selecting") }
        Text(if (count == 1) "1 selected" else "$count selected", style = MaterialTheme.typography.headlineSmall,
            maxLines = 1, modifier = Modifier.weight(1f).padding(start = Gold.s2))
        if (count < total) TextButton(onClick = onSelectAll) { Text("Select all") }
    }
}

/** One action of the dock: icon above a short label, thumb-sized. */
@Composable
private fun DockAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = Palette.text,
                       onClick: () -> Unit) {
    Column(Modifier.width(72.dp).clip(Gold.medium).clickable(onClick = onClick).padding(vertical = Gold.s3),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Palette.muted)
    }
}

/** Bottom of the screen while selecting: every action, labelled, where the thumb is. */
@Composable
fun SelectionBar(selected: List<Item>, onClear: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kid = remember { Family.get(context).isKid }
    var message by remember { mutableStateOf<String?>(null) }
    var pickAlbum by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var sendTo by remember { mutableStateOf(false) }
    var showOnTv by remember { mutableStateOf(false) }
    val remoteIds = selected.mapNotNull { it.assetId }
    val serverOnly = selected.filter { it.localUri == null && it.assetId != null }

    fun act(done: String, block: suspend () -> Unit) = scope.launch {
        runCatching { withContext(Dispatchers.IO) { block() } }
            .onSuccess { message = done; onChanged() }
            .onFailure { message = it.message ?: "Couldn't reach the server" }
    }

    Column(Modifier.fillMaxWidth().background(Palette.card).navigationBarsPadding().padding(top = Gold.s2)) {
        val note = message ?: if (selected.size > remoteIds.size) "${selected.size - remoteIds.size} not backed up yet: only Share works for those" else null
        note?.let {
            Text(it, color = if (message != null) Palette.amber else Palette.muted, style = MaterialTheme.typography.labelMedium,
                maxLines = 2, modifier = Modifier.padding(horizontal = Gold.s4, vertical = Gold.s1))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Gold.s2),
            horizontalArrangement = Arrangement.spacedBy(Gold.s1)) {
            if (!kid) DockAction(Icons.Default.Share, "Share") { message = "Preparing…"; scope.launch { message = share(context, selected) } }
            if (remoteIds.isNotEmpty()) DockAction(Icons.AutoMirrored.Filled.Send, "Send", Palette.blue) { sendTo = true }
            if (remoteIds.isNotEmpty()) DockAction(Icons.Default.Tv, "On TV") { showOnTv = true }
            if (remoteIds.isNotEmpty() && !kid) DockAction(Icons.Default.TvOff, "Not on TV") {
                act("Hidden from the family TV") { app.bippic.immich.FamilyTv.hide(context, remoteIds, label = "${remoteIds.size} photos") }
            }
            if (remoteIds.isNotEmpty()) DockAction(Icons.Default.LibraryAdd, "Album") { pickAlbum = true }
            if (remoteIds.isNotEmpty()) DockAction(Icons.Default.Favorite, "Favourite", androidx.compose.ui.graphics.Color(0xFFFF8FA3)) {
                act("Added to favourites") {
                    Immich.get(context).put("/api/assets", JSONObject().put("ids", JSONArray(remoteIds)).put("isFavorite", true))
                    remoteIds.forEach { LibraryDb.get(context).setRemoteFavourite(it, true) }
                }
            }
            if (serverOnly.isNotEmpty()) DockAction(Icons.Default.Download, "Save") {
                act("Saved ${serverOnly.size} to Pictures/BipPic in original quality") {
                    serverOnly.forEach { check(app.bippic.library.Originals.saveToPhone(context, it)) { "couldn't save one of them" } }
                }
            }
            if (!kid && remoteIds.isNotEmpty()) DockAction(Icons.Default.Delete, "Delete") { confirmDelete = true }
        }
    }

    if (showOnTv) ShowOnTvDialog(remoteIds, onDismiss = { showOnTv = false }) { msg -> showOnTv = false; message = msg }
    if (sendTo) ShareWithSheet(selected, onDismiss = { sendTo = false }) { msg -> sendTo = false; message = msg; onClear() }
    if (pickAlbum) AlbumPicker(onDismiss = { pickAlbum = false }) { albumId, name ->
        pickAlbum = false
        act("Added to “$name”") {
            val immich = Immich.get(context)
            val id = albumId ?: JSONObject(immich.post("/api/albums", JSONObject().put("albumName", name))).getString("id")
            immich.put("/api/albums/$id/assets", JSONObject().put("ids", JSONArray(remoteIds)))
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Move ${remoteIds.size} to the trash?") },
        text = { Text("They go to your server's trash for 30 days, then they are deleted. Copies on this phone stay until Smart storage or you remove them.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                act("Moved to the trash") {
                    Immich.get(context).delete("/api/assets", JSONObject().put("ids", JSONArray(remoteIds)))
                    LibraryDb.get(context).removeRemote(remoteIds)
                }
                onClear()
            }) { Text("Move to trash") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** Albums to add to, plus "New album". (albumId == null means create one with that name.) */
@Composable
private fun AlbumPicker(onDismiss: () -> Unit, onPick: (String?, String) -> Unit) {
    val context = LocalContext.current
    var newName by remember { mutableStateOf("") }
    val albums by produceState(emptyList<Pair<String, String>>()) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val a = JSONArray(Immich.get(context).get("/api/albums"))
                (0 until a.length()).map { a.getJSONObject(it) }.map { it.getString("id") to it.optString("albumName", "Album") }
            }
        }.getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to an album") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gold.s2)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newName, { newName = it.take(60) }, singleLine = true, placeholder = { Text("New album") },
                        modifier = Modifier.weight(1f))
                    TextButton(enabled = newName.isNotBlank(), onClick = { onPick(null, newName.trim()) }) { Text("Create") }
                }
                albums.forEach { (id, name) ->
                    Text(name, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(id, name) }.padding(vertical = Gold.s3))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Shares the selection with any app: photos on this phone as they are; server-only photos as
 * their large preview, copied for the moment of sharing. Returns a message, or null.
 */
private suspend fun share(context: Context, items: List<Item>): String? {
    val uris = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        items.mapNotNull { item ->
            // Server photos are shared as their original (verified), with their real name.
            item.localUri?.let(Uri::parse) ?: app.bippic.library.Originals.cached(context, item)?.let { src ->
                val name = runCatching { app.bippic.library.Originals.meta(context, item.assetId!!).name }.getOrDefault("${item.assetId}.jpg")
                val copy = File(dir, name); src.copyTo(copy, overwrite = true)
                FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
            }
        }
    }
    if (uris.isEmpty()) return "Nothing to share right now"
    val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    send.type = if (items.all { it.isVideo }) "video/*" else if (items.any { it.isVideo }) "*/*" else "image/*"
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Share ${items.size}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return null
}
