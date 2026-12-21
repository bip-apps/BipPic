package app.bippic.app

import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import app.bippic.MainActivity
import app.bippic.backup.Status
import app.bippic.immich.Immich
import app.bippic.library.Item
import app.bippic.library.Library
import app.bippic.storage.SmartStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PhotosScreen(
    activity: MainActivity, version: Int, onOpen: (List<Item>, Int) -> Unit, onSettings: () -> Unit,
    onRefresh: suspend () -> Unit, waitingApproval: Int = 0, onFamily: () -> Unit = {},
    onSlideshow: (List<Item>) -> Unit = {}, onMap: () -> Unit = {}, onPeople: () -> Unit = {},
    onHighlight: (Highlight) -> Unit = {},
    galleryState: LazyListState, filter: Library.Filter, onFilter: (Library.Filter) -> Unit,
) {
    var backupSheet by remember { mutableStateOf(false) }
    var layout by remember { mutableStateOf(Layout.load(activity)) }
    var layoutMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    androidx.compose.runtime.LaunchedEffect(selected.isNotEmpty()) { SelectionUi.active = selected.isNotEmpty() }
    DisposableEffect(Unit) { onDispose { SelectionUi.active = false } }
    var update by remember { mutableStateOf<app.bippic.immich.Updater.Available?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        update = runCatching { withContext(Dispatchers.IO) { app.bippic.immich.Updater.check(activity) } }.getOrNull()
    }
    // The whole timeline is read once per refresh; the chips only filter it in memory.
    val all by produceState<List<Item>?>(null, version) {
        value = withContext(Dispatchers.IO) { Library.timeline(activity) }
    }
    val items = remember(all, filter) { all?.let { Library.apply(it, filter) } }
    // What backup will still send: only-on-this-phone items in the chosen folders (videos, start date).
    val backupChanges by Status.changes.collectAsState()
    val progress by Status.progress.collectAsState()
    val waitingHere by produceState<Int?>(null, all, backupChanges, progress) {
        value = null
        if (all != null) value = withContext(Dispatchers.IO) { runCatching { Library.waiting(activity, Status.rules(activity)).size }.getOrNull() }
    }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }

    // Strip of memories (only on "All") and the chips: they scroll away with the photos.
    val top: @Composable () -> Unit = {
        Column {
            if (filter == Library.Filter.ALL) all?.let { HighlightsStrip(it, version, onHighlight) }
            QuickFilters(filter, { next ->
                if (next != filter) {
                    selected = emptySet()
                    onFilter(next)
                    scope.launch { galleryState.scrollToItem(0) }
                }
            },
                backup = { BackupChip(version, refreshing, waitingHere) { backupSheet = true } },
                onPeople = onPeople, onPlaces = onMap)
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) {
            SelectionHeader(selected.size, items.orEmpty().size, onClear = { selected = emptySet() },
                onSelectAll = { selected = items.orEmpty().map { it.key }.toSet() })
        } else TabHeader("Photos", onSettings) {
            Box {
                IconButton(onClick = { layoutMenu = true }) { Icon(Icons.Default.Dashboard, "View and slideshow") }
                androidx.compose.material3.DropdownMenu(expanded = layoutMenu, onDismissRequest = { layoutMenu = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Play a slideshow", fontWeight = FontWeight.Medium) },
                        leadingIcon = { Icon(Icons.Default.Slideshow, null) },
                        onClick = { layoutMenu = false; items?.takeIf { it.isNotEmpty() }?.let(onSlideshow) },
                    )
                    androidx.compose.material3.HorizontalDivider()
                    Layout.entries.forEach { l ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = {
                                Column {
                                    Text(l.label, fontWeight = if (l == layout) FontWeight.Bold else FontWeight.Medium)
                                    Text(l.hint, fontSize = 12.sp, color = Palette.muted)
                                }
                            },
                            leadingIcon = { if (l == layout) Icon(Icons.Default.Check, null, tint = Palette.blue) },
                            onClick = { layout = l; Layout.save(activity, l); layoutMenu = false },
                        )
                    }
                }
            }
        }
        if (waitingApproval > 0) Text(
            if (waitingApproval == 1) "1 person wants to join the family · Review" else "$waitingApproval people want to join · Review",
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.ground,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(Palette.amber).clickable(onClick = onFamily).padding(horizontal = 14.dp, vertical = 10.dp))
        update?.let { u ->
            val st = app.bippic.immich.Updater.status.value
            val label = when (st) {
                is app.bippic.immich.Updater.Status.Downloading ->
                    "Downloading the update… " + (st.percent?.let { "$it %" } ?: "")
                is app.bippic.immich.Updater.Status.Failed -> "${st.message} · Try again"
                null -> "A new BipPic is ready (${u.versionName}) · Update"
            }
            Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(if (st is app.bippic.immich.Updater.Status.Failed) Palette.amber else Palette.green)
                .clickable(enabled = st !is app.bippic.immich.Updater.Status.Downloading) {
                    scope.launch { withContext(Dispatchers.IO) { app.bippic.immich.Updater.downloadAndInstall(activity) } }
                }.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(label, style = androidx.compose.material3.MaterialTheme.typography.labelLarge, color = Palette.ground)
                if (st is app.bippic.immich.Updater.Status.Downloading) {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (st.percent ?: 0) / 100f },
                        modifier = Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(50)),
                        color = Palette.ground, trackColor = Palette.ground.copy(alpha = 0.25f))
                    Text("You can keep using BipPic. Leave it open: Android opens the installer when it's done.",
                        fontSize = 11.sp, color = Palette.ground.copy(alpha = 0.8f), modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        BackupFolderQuestion()   // once, for people who backed up before folders could be chosen
        FirstBackupChoice()      // once, after the first sign-in or join on this phone
        if (backupSheet) BackupSheet(activity, version, refreshing, waitingHere, onDismiss = { backupSheet = false }) {
            scope.launch { refreshing = true; onRefresh(); refreshing = false }
        }
        val list = items
        when {
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Column(Modifier.fillMaxSize()) {
                top()
                Text(if (filter == Library.Filter.ALL) "Nothing here yet. New photos from this phone and your family server appear here."
                    else "Nothing in “${filter.label}” yet.", color = Palette.muted, modifier = Modifier.padding(32.dp))
            }
            else -> Gallery(list, layout, onOpen = { i -> onOpen(list, i) }, modifier = Modifier.weight(1f),
                state = galleryState,
                header = if (selected.isEmpty()) ({ item(key = "top") { top() } }) else null,
                selection = if (selected.isEmpty()) null else selected,
                onSelect = { i -> val k = list[i].key; selected = if (k in selected) selected - k else selected + k })
        }
        if (selected.isNotEmpty()) {
            val chosen = items.orEmpty().filter { it.key in selected }
            SelectionBar(chosen, onClear = { selected = emptySet() }, onChanged = { scope.launch { onRefresh() } })
        }
    }
}

/** Details behind the symbol: backup, connection, space; refresh. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun BackupSheet(activity: MainActivity, version: Int, refreshing: Boolean, waitingHere: Int?, onDismiss: () -> Unit,
                        onRefresh: () -> Unit) {
    val progress by Status.progress.collectAsState()
    var settings by remember { mutableStateOf(Status.settings(activity)) }
    var pickFolders by remember { mutableStateOf(false) }
    val immich = remember { Immich.get(activity) }
    val path by produceState<Immich.Path?>(immich.currentPath, version, refreshing) {
        value = withContext(Dispatchers.IO) { immich.route()?.path }
    }
    val freeGb = remember(version) { StatFs(Environment.getDataDirectory().path).availableBytes / 1_000_000_000.0 }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Gold.s5, vertical = Gold.s3).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
            val display = backupDisplay(activity, progress, settings, path != null, waitingHere)
            Text(display.label, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            if (!settings.auto && waitingHere != null && waitingHere > 0)
                Text("$waitingHere waiting in chosen folders", color = Palette.muted)
            Text("Queue status covers the items BipPic knows about in your chosen folders. It is not a verification of every file.", color = Palette.muted, fontSize = 13.sp)
            // Automatic backup on or off, right here.
            Row(Modifier.fillMaxWidth().clickable {
                settings = settings.copy(auto = !settings.auto); Status.saveSettings(activity, settings)
                app.bippic.backup.LibraryBackupWorker.schedule(activity)
            }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Back up automatically")
                    Text(if (settings.auto) "New photos from the chosen folders" else "Off: tap Back up now when you want",
                        color = Palette.muted, fontSize = 13.sp)
                }
                androidx.compose.material3.Switch(settings.auto, {
                    settings = settings.copy(auto = it); Status.saveSettings(activity, settings)
                    app.bippic.backup.LibraryBackupWorker.schedule(activity)
                })
            }
            Text(when (path) {
                Immich.Path.TAILSCALE -> "Connected through your private link (Tailscale)"
                Immich.Path.INTERNET -> "Connected through the internet"
                null -> "No connection to your server right now"
            }, color = Palette.muted)
            Text("%.1f GB free on this phone".format(freeGb),
                color = Palette.muted)
            progress.error?.let { Text(it, color = Palette.amber) }
            if (!settings.auto) Text(BACKUP_KEEPS, color = Palette.muted, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(Gold.s3)) {
                androidx.compose.material3.Button(onClick = { app.bippic.backup.LibraryBackupWorker.runNow(activity, manual = true); onRefresh() }) {
                    Text(if (refreshing) "Refreshing…" else if (settings.auto) "Back up and refresh" else "Back up now")
                }
                androidx.compose.material3.OutlinedButton(onClick = { pickFolders = true }) { Text("Choose folders") }
            }
        }
    }
    if (pickFolders) BackupFoldersDialog(
        title = "Folders to back up",
        intro = "Tick the folders BipPic should back up from this phone.",
        initial = Status.folders(activity),
        onSave = { ids ->
            Status.saveFolders(activity, ids); pickFolders = false
            app.bippic.backup.LibraryBackupWorker.schedule(activity)
        },
        onDismiss = { pickFolders = false },
    )
}
