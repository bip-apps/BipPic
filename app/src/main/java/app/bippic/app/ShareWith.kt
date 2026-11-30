package app.bippic.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bippic.immich.Family
import app.bippic.immich.Immich
import app.bippic.immich.ImmichException
import app.bippic.library.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "Send to…" inside the family: pick people (or everyone) by their photo and name. Photos go into
 * a shared album between you and exactly those people, reused each time (like a conversation),
 * so they find everything you sent them in Sharing.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ShareWithSheet(items: List<Item>, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = remember { Immich.get(context).userId }
    var picked by remember { mutableStateOf(setOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val people by produceState<List<Family.Member>?>(null) {
        value = runCatching { withContext(Dispatchers.IO) { Family.get(context).members().filter { it.id != me } } }
            .onFailure { error = it.message }.getOrDefault(emptyList())
    }
    val ids = items.mapNotNull { it.assetId }
    val everyone = people.orEmpty().isNotEmpty() && picked.size == people.orEmpty().size

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Gold.s5, vertical = Gold.s3),
            verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
            Text(if (ids.size == 1) "Send this to…" else "Send ${ids.size} to…", style = MaterialTheme.typography.headlineSmall)
            if (ids.size < items.size) Text("${items.size - ids.size} not backed up yet won't be sent.", color = Palette.muted,
                style = MaterialTheme.typography.bodySmall)
            val list = people
            when {
                list == null -> Text("Loading the family…", color = Palette.muted)
                list.isEmpty() -> Text(error ?: "No one else in the family yet. Invite someone from Settings → Family.", color = Palette.muted)
                else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
                    // "Everyone" first, then each person: photo ID + name.
                    Person(name = "Everyone", selected = everyone, avatar = {
                        Box(Modifier.fillMaxSize().background(Palette.chip), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Groups, null, tint = Palette.text, modifier = Modifier.size(28.dp))
                        }
                    }) { picked = if (everyone) emptySet() else list.map { it.id }.toSet() }
                    list.forEach { m ->
                        Person(name = m.name.substringBefore(' '), selected = m.id in picked, avatar = { Avatar(m) }) {
                            picked = if (m.id in picked) picked - m.id else picked + m.id
                        }
                    }
                }
            }
            error?.takeIf { people?.isNotEmpty() == true }?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall) }
            Button(enabled = !busy && picked.isNotEmpty() && ids.isNotEmpty(), modifier = Modifier.fillMaxWidth(), onClick = {
                val to = people.orEmpty().filter { it.id in picked }
                scope.launch {
                    busy = true; error = null
                    runCatching { withContext(Dispatchers.IO) { send(context, to, ids, everyone) } }
                        .onSuccess {
                            app.bippic.notify.Notify.show(context, app.bippic.notify.Notify.SENT,
                                ("sent" + System.currentTimeMillis()).hashCode(), it, app.bippic.notify.Notify.plural(ids.size))
                            onDone(it)
                        }
                        .onFailure { e ->
                            error = if (e is ImmichException && e.code == 403)
                                "Sign out of BipPic and sign in again once to allow sharing (one more permission)."
                            else e.message ?: "Couldn't reach the server"
                        }
                    busy = false
                }
            }) {
                Text(when {
                    busy -> "Sending…"
                    picked.isEmpty() -> "Choose who"
                    everyone -> "Send to everyone"
                    else -> "Send to " + people.orEmpty().filter { it.id in picked }.joinToString(", ") { it.name.substringBefore(' ') }
                })
            }
        }
    }
}

@Composable
private fun Person(name: String, selected: Boolean, avatar: @Composable () -> Unit, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(72.dp).clickable(onClick = onClick)) {
        Box {
            Box(Modifier.size(60.dp).clip(CircleShape)
                .border(if (selected) 3.dp else 0.dp, if (selected) Palette.blue else Color.Transparent, CircleShape)) { avatar() }
            if (selected) Box(Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(Palette.blue)
                .border(2.dp, Palette.card, CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Check, null, tint = Palette.ground, modifier = Modifier.size(14.dp))
            }
        }
        Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = Gold.s2))
    }
}

/** The person's Immich profile photo, or their initial on their own colour. */
@Composable
fun Avatar(m: Family.Member) {
    val context = LocalContext.current
    val file by produceState<File?>(null, m.id) {
        value = withContext(Dispatchers.IO) {
            val out = File(File(context.cacheDir, "avatars").apply { mkdirs() }, "${m.id}.img")
            if (out.exists() && out.length() > 0) out
            else runCatching { Immich.get(context).download("/api/users/${m.id}/profile-image", out); out }.getOrNull()
        }
    }
    val colors = listOf(Palette.amber, Palette.blue, Palette.green, Color(0xFFFF8FA3), Color(0xFFC9B6FF))
    Box(Modifier.fillMaxSize().background(colors[Math.floorMod(m.id.hashCode(), colors.size)]), contentAlignment = Alignment.Center) {
        Text(m.name.take(1).uppercase(), color = Palette.ground, style = MaterialTheme.typography.headlineSmall)
        file?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * Adds the photos to the shared album between me and exactly [to] (made the first time, then
 * reused). The album is tagged in its description so BipPic finds it again.
 */
private fun send(context: Context, to: List<Family.Member>, assetIds: List<String>, everyone: Boolean): String {
    val immich = Immich.get(context)
    val tag = "bippic:share:" + to.map { it.id }.sorted().joinToString(",")
    val owned = JSONArray(immich.get("/api/albums?isOwned=true"))      // only albums I made
    val existing = (0 until owned.length()).map { owned.getJSONObject(it) }
        .firstOrNull { it.optString("description") == tag }
    val names = to.joinToString(", ") { it.name.substringBefore(' ') }
    if (existing == null) {
        val users = JSONArray()
        to.forEach { users.put(JSONObject().put("userId", it.id).put("role", "editor")) }   // they can send back
        immich.post("/api/albums", JSONObject()
            .put("albumName", if (everyone) "Family · from ${immich.userName.substringBefore(' ')}" else "${immich.userName.substringBefore(' ')} & $names")
            .put("description", tag).put("albumUsers", users).put("assetIds", JSONArray(assetIds)))
    } else {
        immich.put("/api/albums/${existing.getString("id")}/assets", JSONObject().put("ids", JSONArray(assetIds)))
    }
    return if (everyone) "Sent to everyone" else "Sent to $names"
}
