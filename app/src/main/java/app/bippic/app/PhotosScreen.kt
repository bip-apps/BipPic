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
) {
    var backupSheet by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(Library.Filter.ALL) }
    var layout by remember { mutableStateOf(Layout.load(activity)) }
    var layoutMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    androidx.compose.runtime.LaunchedEffect(selected.isNotEmpty()) { SelectionUi.active = selected.isNotEmpty() }
    var update by remember { mutableStateOf<app.bippic.immich.Updater.Available?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        update = runCatching { withContext(Dispatchers.IO) { app.bippic.immich.Updater.check(activity) } }.getOrNull()
    }
    // The whole timeline is read once per refresh; the chips only filter it in memory.
    val all by produceState<List<Item>?>(null, version) {
        value = withContext(Dispatchers.IO) { Library.timeline(activity) }
    }
    val items = remember(all, filter) { all?.let { Library.apply(it, filter) } }
    val onlyOnPhone = remember(all) { all.orEmpty().count { it.where == Item.Where.PHONE_ONLY } }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }

    // Strip of memories (only on "All") and the chips: they scroll away with the photos.
    val top: @Composable () -> Unit = {
        Column {
            if (filter == Library.Filter.ALL) all?.let { HighlightsStrip(it, version, onHighlight) }
            QuickFilters(filter, { filter = it },
                backup = { BackupChip(version, refreshing, onlyOnPhone) { backupSheet = true } },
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
        if (backupSheet) BackupSheet(activity, version, refreshing, onDismiss = { backupSheet = false }) {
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
private fun BackupSheet(activity: MainActivity, version: Int, refreshing: Boolean, onDismiss: () -> Unit, onRefresh: () -> Unit) {
    val progress by Status.progress.collectAsState()
    val immich = remember { Immich.get(activity) }
    val path by produceState<Immich.Path?>(immich.currentPath, version, refreshing) {
        value = withContext(Dispatchers.IO) { immich.route()?.path }
    }
    val freeGb = remember(version) { StatFs(Environment.getDataDirectory().path).availableBytes / 1_000_000_000.0 }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Gold.s5, vertical = Gold.s3).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
            Text(when {
                path == null -> "Server not reachable · backup waits"
                progress.running && progress.pending > 0 -> "Backing up · ${progress.pending} left"
                progress.pending > 0 -> "${progress.pending} waiting for backup"
                else -> "Everything is backed up"
            }, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            Text(when (path) {
                Immich.Path.TAILSCALE -> "Connected through your private link (Tailscale)"
                Immich.Path.INTERNET -> "Connected through the internet"
                null -> "No connection to your server right now"
            }, color = Palette.muted)
            Text("%.1f GB free on this phone · Smart storage %s".format(freeGb, if (SmartStorage.settings(activity).deleteOn) "on" else "off"),
                color = Palette.muted)
            progress.error?.let { Text(it, color = Palette.amber) }
            Row(horizontalArrangement = Arrangement.spacedBy(Gold.s3)) {
                androidx.compose.material3.Button(onClick = { app.bippic.backup.LibraryBackupWorker.runNow(activity); onRefresh() }) {
                    Text(if (refreshing) "Refreshing…" else "Back up and refresh")
                }
            }
        }
    }
}
