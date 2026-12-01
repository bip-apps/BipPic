package app.bippic.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.bippic.backup.BackupRules
import app.bippic.backup.LibraryBackupWorker
import app.bippic.backup.Status
import app.bippic.library.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Said wherever backup can be narrowed or turned off: nothing already sent goes away. */
const val BACKUP_KEEPS = "Already backed-up photos stay in your library. Turning backup off or unticking a folder " +
    "never deletes anything, on the server or on this phone."

/**
 * The phone's gallery folders with a tick each: how many items, how many already backed up.
 * [initial] null means every folder (how BipPic worked before). Saves the ticked folder ids, plus
 * "any camera folder" when a camera folder is ticked, so a new camera folder keeps backing up.
 */
@Composable
fun BackupFoldersDialog(
    title: String, intro: String, initial: Set<String>?, saveLabel: String = "Save", laterLabel: String = "Cancel",
    onSave: (Set<String>) -> Unit, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val folders by produceState<List<BackupRules.Folder>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { Library.folders(context) }.getOrDefault(emptyList()) }
    }
    var ticked by remember { mutableStateOf<Set<String>?>(null) }
    val list = folders
    if (list != null && ticked == null) ticked = BackupRules.preselect(list, initial)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(intro, style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
                // "Selected photos only" access: BipPic sees only those, so the folders look (almost) empty.
                val limited = remember {
                    android.os.Build.VERSION.SDK_INT >= 34 &&
                        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_MEDIA_IMAGES) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED &&
                        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (limited) {
                    Text("BipPic can only see the photos you once selected, so your folders can't be listed. Allow all photos " +
                        "(Photos and videos > Allow all), then come back.", style = MaterialTheme.typography.bodySmall, color = Palette.amber)
                    androidx.compose.material3.TextButton(onClick = {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", context.packageName, null)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Allow all photos") }
                }
                when {
                    list == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    list.isEmpty() -> Text(if (limited) "No folders visible yet." else "No photo folders found on this phone yet.", color = Palette.muted)
                    else -> LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        items(list, key = { it.id }) { f ->
                            val on = f.id in ticked.orEmpty()
                            Row(Modifier.fillMaxWidth().clickable { ticked = if (on) ticked.orEmpty() - f.id else ticked.orEmpty() + f.id },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(on, { ticked = if (on) ticked.orEmpty() - f.id else ticked.orEmpty() + f.id })
                                Column(Modifier.weight(1f)) {
                                    Text(f.name + if (f.isCamera) " (camera)" else "", style = MaterialTheme.typography.bodyLarge)
                                    Text("${f.count} items · ${f.backedUp} backed up", style = MaterialTheme.typography.bodySmall,
                                        color = Palette.muted)
                                }
                            }
                        }
                    }
                }
                Text(BACKUP_KEEPS, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            }
        },
        confirmButton = {
            TextButton(enabled = !list.isNullOrEmpty(), onClick = {
                val ids = ticked.orEmpty()
                val withCamera = if (list.orEmpty().any { it.isCamera && it.id in ids }) ids + BackupRules.CAMERA else ids
                onSave(withCamera)
            }) { Text(saveLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(laterLabel) } },
    )
}

/**
 * Asked once, after updating, to someone who backed up before folders could be chosen. Every
 * folder is ticked (what happened until now), so saving as is changes nothing already chosen.
 * Until they answer, backup keeps taking every folder; "Later" asks again next time.
 */
@Composable
fun BackupFolderQuestion() {
    val context = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        ask = withContext(Dispatchers.IO) { runCatching { Status.needsFolderQuestion(context) }.getOrDefault(false) }
    }
    if (ask) BackupFoldersDialog(
        title = "What should BipPic back up?",
        intro = "You can now choose folders. Until now BipPic backed up every folder, so all are ticked: untick " +
            "what you don't want (screenshots, WhatsApp…). New folders are only backed up once you tick them.",
        initial = null, saveLabel = "Save", laterLabel = "Later",
        onSave = { ids -> Status.saveFolders(context, ids); LibraryBackupWorker.schedule(context); ask = false },
        onDismiss = { ask = false },
    )
}

/**
 * "Back up this phone?" once, right after the first sign-in or join on this phone (owner, 2026-11-30:
 * the person chooses whether backup is automatic, and what it takes). Shows the defaults (automatic,
 * camera folder, videos, Wi-Fi only) so "Done" as is keeps them; automatic backup waits until then.
 * Never shown to someone already using BipPic ([Status.signedIn]). All of it stays in Settings > Backup.
 */
@Composable
fun FirstBackupChoice() {
    val context = LocalContext.current
    var ask by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        ask = withContext(Dispatchers.IO) { runCatching { Status.firstChoicePending(context) }.getOrDefault(false) }
    }
    if (!ask) return
    var s by remember { mutableStateOf(Status.settings(context)) }
    var folders by remember { mutableStateOf(Status.folders(context)) }
    var pickFolders by remember { mutableStateOf(false) }
    val folderList by produceState(emptyList<BackupRules.Folder>(), folders) {
        value = withContext(Dispatchers.IO) { runCatching { Library.folders(context) }.getOrDefault(emptyList()) }
    }
    AlertDialog(
        onDismissRequest = {},   // one tap on Done; nothing is sent by itself until then
        title = { Text("Back up this phone?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("BipPic can copy new photos from this phone to your family server by itself. You can change this any " +
                    "time in Settings > Backup.", style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
                Line("Back up automatically", if (s.auto) "New photos, by themselves" else "Off: only when you tap Back up now",
                    s.auto) { s = s.copy(auto = it) }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { pickFolders = true },
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Folders to back up", style = MaterialTheme.typography.bodyLarge)
                        Text(BackupRules.summary(folderList, folders), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                    }
                    Text("Change", style = MaterialTheme.typography.labelLarge, color = Palette.blue)
                }
                Line("Back up videos", null, s.videos) { s = s.copy(videos = it) }
                Line("Only on Wi-Fi", "Saves mobile data", s.wifiOnly) { s = s.copy(wifiOnly = it) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Status.saveFolders(context, folders)
                Status.saveSettings(context, s)
                Status.firstChoiceDone(context)
                LibraryBackupWorker.schedule(context)
                LibraryBackupWorker.runNow(context, manual = false)   // does nothing when automatic backup is off
                ask = false
            }) { Text("Done") }
        },
    )
    if (pickFolders) BackupFoldersDialog(
        title = "Folders to back up",
        intro = "Tick the folders BipPic should back up from this phone. The camera is ticked to start with.",
        initial = folders,
        onSave = { ids -> folders = ids; pickFolders = false },
        onDismiss = { pickFolders = false },
    )
}

/** One switch line of the first backup question: the whole row toggles. */
@Composable
private fun Line(title: String, sub: String?, on: Boolean, flip: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { flip(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
        }
        androidx.compose.material3.Switch(on, flip)
    }
}
