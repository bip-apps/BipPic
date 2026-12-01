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
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PhoneAndroid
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
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    var more by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var pendingRemove by remember { mutableStateOf(listOf<LibraryDb.Local>()) }
    val removeLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) {
            val done = pendingRemove
            scope.launch {
                withContext(Dispatchers.IO) { app.bippic.storage.SmartStorage.afterTrashed(context, done) }
                message = "Removed ${done.size} from this phone (still in BipPic)"; onChanged(); onClear()
            }
        }
        pendingRemove = emptyList()
    }
    val remoteIds = selected.mapNotNull { it.assetId }
    // On this phone AND linked to a server copy: the only ones "Remove from this phone" may take.
    val removable by androidx.compose.runtime.produceState(emptyList<LibraryDb.Local>(), selected) {
        value = withContext(Dispatchers.IO) {
            val wanted = selected.filter { it.assetId != null }.mapNotNull { it.localUri }.toHashSet()
            if (wanted.isEmpty()) emptyList() else {
                val db = LibraryDb.get(context)
                val links = db.links()
                db.local(order = "taken ASC").filter { it.uri in wanted && it.uri in links }
            }
        }
    }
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
        // Four buttons that always fit, and "More" with every other action, labelled (owner, 2026-11-30:
        // actions hidden off the edge of a scrolling row looked like there was no button at all).
        Row(Modifier.fillMaxWidth().padding(horizontal = Gold.s2), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (remoteIds.isNotEmpty()) DockAction(Icons.AutoMirrored.Filled.Send, if (app.bippic.BuildConfig.CIRCLES) "Share" else "Send",
                Palette.blue) { sendTo = true }
            else if (!kid) DockAction(Icons.Default.Share, "Share") { message = "Preparing…"; scope.launch { message = share(context, selected) } }
            if (remoteIds.isNotEmpty()) DockAction(Icons.Default.Tv, "On TV") { showOnTv = true }
            if (remoteIds.isNotEmpty()) DockAction(Icons.Default.Favorite, "Favourite", androidx.compose.ui.graphics.Color(0xFFFF8FA3)) {
                act("Added to favourites") {
                    Immich.get(context).put("/api/assets", JSONObject().put("ids", JSONArray(remoteIds)).put("isFavorite", true))
                    remoteIds.forEach { LibraryDb.get(context).setRemoteFavourite(it, true) }
                }
            }
            DockAction(androidx.compose.material.icons.Icons.Default.MoreHoriz, "More") { more = true }
        }
    }

    if (more) androidx.compose.material3.ModalBottomSheet(onDismissRequest = { more = false }, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = Gold.s4)) {
            Text("${selected.size} selected", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = Gold.s4, vertical = Gold.s2))
            if (!kid && remoteIds.isNotEmpty()) MoreLine(Icons.Default.Share, "Share outside the family", "Other apps: WhatsApp, email…") {
                more = false; message = "Preparing…"; scope.launch { message = share(context, selected) }
            }
            if (remoteIds.isNotEmpty()) MoreLine(Icons.Default.LibraryAdd, "Add to album") { more = false; pickAlbum = true }
            if (serverOnly.isNotEmpty()) MoreLine(Icons.Default.Download, "Save to this phone", "${serverOnly.size} in original quality") {
                more = false
                act("Saved ${serverOnly.size} to Pictures/BipPic in original quality") {
                    serverOnly.forEach { check(app.bippic.library.Originals.saveToPhone(context, it)) { "couldn't save one of them" } }
                }
            }
            if (remoteIds.isNotEmpty() && !kid) MoreLine(Icons.Default.TvOff, "Not on the family TV") {
                more = false
                act("Hidden from the family TV") { app.bippic.immich.FamilyTv.hide(context, remoteIds, label = "${remoteIds.size} photos") }
            }
            if (!kid) MoreLine(androidx.compose.material.icons.Icons.Default.PhoneAndroid, "Remove from this phone",
                if (removable.isEmpty()) "Only for photos already on the server"
                else "Frees space here only · ${removable.size} stay in BipPic for everyone",
                if (removable.isEmpty()) Palette.muted else Palette.blue) {
                more = false
                if (removable.isNotEmpty()) confirmRemove = true else message = "None of these is both on this phone and safely on the server"
            }
            // Deleting for everyone is set apart, last, in red (owner's test guide, 2026-12-01: right under
            // "Remove from this phone" the two were easy to mix up).
            if (!kid && remoteIds.isNotEmpty()) {
                androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3),
                    color = Palette.muted.copy(alpha = 0.3f))
                Text("FOR EVERYONE IN THE FAMILY", style = MaterialTheme.typography.labelSmall, color = Danger,
                    modifier = Modifier.padding(horizontal = Gold.s4))
                MoreLine(Icons.Default.Delete, "Delete from BipPic for everyone", "Server trash for 30 days, then gone for the whole family",
                    Danger) { more = false; confirmDelete = true }
            }
        }
    }
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("Remove ${removable.size} from this phone?") },
        text = {
            Text("They stay in BipPic on your server. Right before removing, BipPic checks each file with the server again; " +
                "anything not confirmed stays on the phone. Removed items go to the phone's trash for 30 days.\n\n" +
                "Only these ${removable.size}, now: BipPic never removes anything by itself.")
        },
        confirmButton = {
            TextButton(onClick = {
                confirmRemove = false
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { app.bippic.storage.SmartStorage.verifiedOnServer(context, removable) }
                    if (ok.isEmpty()) { message = "The server couldn't confirm them right now: nothing was removed"; return@launch }
                    val pi = app.bippic.storage.SmartStorage.trashRequest(context, ok)
                    if (pi == null) message = "This Android version can't move items to its trash"
                    else {
                        pendingRemove = ok
                        removeLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(pi.intentSender).build())
                    }
                }
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
    )

    if (showOnTv) ShowOnTvDialog(remoteIds, onDismiss = { showOnTv = false }) { msg -> showOnTv = false; message = msg }
    // "Who can see this?" (circles) in the public build; the family build keeps "Send to…" as it was.
    if (sendTo) WhoCanSeeSheet(selected, onDismiss = { sendTo = false }) { msg -> sendTo = false; message = msg; onClear() }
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
        title = { Text("Delete ${remoteIds.size} for everyone?") },
        text = { Text("They go to your server's trash for 30 days, then they are deleted, for everyone in the family. Copies on this phone stay (use Remove from this phone for those).") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                act("Moved to the trash") {
                    Immich.get(context).delete("/api/assets", JSONObject().put("ids", JSONArray(remoteIds)))
                    LibraryDb.get(context).removeRemote(remoteIds)
                }
                onClear()
            }) { Text("Delete for everyone", color = Danger) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** Red for the one action that deletes for the whole family. */
private val Danger = androidx.compose.ui.graphics.Color(0xFFFF6B6B)

/** One line of the "More" sheet: icon, label, and a short explanation. */
@Composable
private fun MoreLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, sub: String? = null,
                     tint: androidx.compose.ui.graphics.Color = Palette.text, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Gold.s4, vertical = Gold.s3),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Gold.s4)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = tint)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
        }
    }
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
