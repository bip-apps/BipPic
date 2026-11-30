package app.bippic.app

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.bippic.MainActivity
import app.bippic.library.LibraryDb
import app.bippic.storage.SmartStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Free up space on this phone" (owner, 2026-11-30): the person reviews what is already safely on the
 * server and chooses what to remove, then approves. Nothing is ever removed by itself, and an approval
 * covers only these items, now: next time, the person reviews and approves again.
 */
@Composable
fun FreeUpSpaceScreen(activity: MainActivity, onClose: () -> Unit, onApproved: (List<LibraryDb.Local>) -> Unit) {
    var keepFavourites by remember { mutableStateOf(true) }
    var keepRecent by remember { mutableStateOf(true) }
    val all by produceState<List<LibraryDb.Local>?>(null, keepFavourites, keepRecent) {
        value = withContext(Dispatchers.IO) {
            runCatching { SmartStorage.reviewCandidates(activity, keepFavourites, if (keepRecent) 30 else 0) }.getOrDefault(emptyList())
        }
    }
    val monthFmt = remember { SimpleDateFormat("MMMM yyyy", Locale.getDefault()) }
    val months = remember(all) { all.orEmpty().groupBy { monthFmt.format(Date(it.taken)) } }
    // Months unticked by the person (everything starts ticked).
    var skipped by remember(all) { mutableStateOf(setOf<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val chosen = months.filterKeys { it !in skipped }.values.flatten()
    val bytes = chosen.sumOf { it.size }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Palette.ground).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Free up space on this phone", style = MaterialTheme.typography.headlineSmall)
            Text("These photos and videos are safely on your BipPic server. Choose what to remove from this phone; " +
                "they stay in BipPic. Nothing is removed until you approve.", color = Palette.muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep favourites on the phone", Modifier.weight(1f)); Switch(keepFavourites, { keepFavourites = it })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep the last 30 days on the phone", Modifier.weight(1f)); Switch(keepRecent, { keepRecent = it })
            }
            val list = all
            when {
                list == null -> Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Text("Nothing to remove: everything on this phone is either not on the server yet, or kept by " +
                    "the choices above.", color = Palette.muted)
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { skipped = emptySet() }) { Text("Select all") }
                        TextButton(onClick = { skipped = months.keys }) { Text("Select none") }
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        items(months.entries.toList(), key = { it.key }) { (month, items) ->
                            val on = month !in skipped
                            Row(Modifier.fillMaxWidth().clickable { skipped = if (on) skipped + month else skipped - month },
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(on, { skipped = if (on) skipped + month else skipped - month })
                                Column(Modifier.weight(1f)) {
                                    Text(month.replaceFirstChar { it.uppercase() })
                                    Text("${items.size} items · ${Formatter.formatShortFileSize(activity, items.sumOf { it.size })}",
                                        style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                                }
                            }
                        }
                    }
                }
            }
            if (list.isNullOrEmpty()) Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("Close") }
                Spacer(Modifier.weight(1f))
                Button(onClick = { confirm = true }, enabled = chosen.isNotEmpty()) {
                    Text(if (chosen.isEmpty()) "Nothing chosen" else "Remove ${chosen.size} · ${Formatter.formatShortFileSize(activity, bytes)}")
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Remove ${chosen.size} items from this phone?") },
        text = {
            Text("They stay in BipPic on your server. Right before removing, BipPic checks each file with the server again; " +
                "anything not confirmed stays on the phone. Removed items go to the phone's trash for 30 days.\n\n" +
                "This removes only these ${chosen.size} items, now. BipPic never removes anything by itself later: next " +
                "time, you review and approve again.")
        },
        confirmButton = { Button(onClick = { confirm = false; onApproved(chosen); onClose() }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}
