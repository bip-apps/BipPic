package app.bippic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import app.bippic.immich.FamilyTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Show on TV": pick a TV (online ones first) and send the photos, as a single photo or a slideshow. */
@Composable
fun ShowOnTvDialog(assetIds: List<String>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var slideshow by remember { mutableStateOf(assetIds.size > 1) }
    var error by remember { mutableStateOf<String?>(null) }
    val tvs by produceState<List<FamilyTv.Tv>?>(null) {
        value = runCatching { withContext(Dispatchers.IO) { FamilyTv.tvs(context).sortedByDescending { it.online } } }
            .onFailure { error = it.message }.getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Show on TV") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                val list = tvs
                when {
                    list == null -> Text("Looking for your TVs…", color = Palette.muted)
                    list.isEmpty() -> Text(error ?: "No TV linked yet. Open BipPic on a TV and link it from Settings.", color = Palette.muted)
                    else -> list.forEach { tv ->
                        Row(Modifier.fillMaxWidth().clip(Gold.medium).clickable {
                            scope.launch {
                                runCatching { withContext(Dispatchers.IO) { FamilyTv.cast(context, tv.id, assetIds, slideshow) } }
                                    .onSuccess { onDone(if (tv.online) "Showing on ${tv.name}" else "${tv.name} will show it when it's on") }
                                    .onFailure { error = it.message }
                            }
                        }.padding(Gold.s3), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Tv, null, tint = Palette.blue)
                            Text(tv.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = Gold.s4))
                            Box(Modifier.size(10.dp()).clip(CircleShape).background(if (tv.online) Palette.green else Palette.muted))
                        }
                    }
                }
                if (assetIds.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("As a slideshow", modifier = Modifier.weight(1f))
                    Switch(slideshow, { slideshow = it })
                }
                error?.takeIf { tvs?.isNotEmpty() == true }?.let { Text(it, color = Palette.amber) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Settings section: share with the family TV, and everything hidden from it (with "show again"). */
@Composable
fun FamilyTvSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(FamilyTv.showMine(context)) }
    var tick by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val hidden by produceState<Pair<List<FamilyTv.Rule>, Map<String, Int>>?>(null, tick) {
        value = runCatching { withContext(Dispatchers.IO) { FamilyTv.hidden(context) } }.getOrNull()
    }
    Column(verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Show my photos on the family TV", style = MaterialTheme.typography.bodyLarge)
                Text("Everything, except what you hide. Look-only: the TV can't change anything.",
                    style = MaterialTheme.typography.labelMedium, color = Palette.muted)
            }
            Switch(on, { v ->
                on = v
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { FamilyTv.setShowMine(context, v) } }
                        .onFailure { message = if ((it as? app.bippic.immich.ImmichException)?.code == 403)
                            "Sign out and in again once to allow this (one more permission)." else it.message }
                }
            })
        }
        val h = hidden
        if (h != null) {
            Text("Hidden from the TV", style = MaterialTheme.typography.titleSmall)
            if (h.first.isEmpty()) Text("Nothing hidden by you. Long-press photos → Hide from TV.", color = Palette.muted,
                style = MaterialTheme.typography.bodySmall)
            h.first.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.label, style = MaterialTheme.typography.bodyMedium)
                        Text(when (r.kind) { "album" -> "Album · ${r.count} photos"; "person" -> "Person · ${r.count} photos"
                            "range" -> "Period"; else -> "${r.count} photos" }, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                    }
                    TextButton(onClick = {
                        scope.launch { runCatching { withContext(Dispatchers.IO) { FamilyTv.dropRule(context, r.id) } }; tick++ }
                    }) { Text("Show again") }
                }
            }
            val auto = h.second
            if (auto.isNotEmpty()) Text("Left out automatically: " + auto.entries.joinToString(" · ") { (k, n) ->
                "$n " + when (k) { "screenshot" -> "screenshots"; "document" -> "documents"; "blurry" -> "blurry"; "duplicate" -> "duplicates"; "burst" -> "extra burst shots"; else -> k }
            }, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        }
        message?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun Int.dp() = androidx.compose.ui.unit.Dp(this.toFloat())
