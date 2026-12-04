package app.bippic.app

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.immich.Family
import app.bippic.immich.FamilyActivity
import app.bippic.notify.Notify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Family tab: everything about the people you share with, in one place.
 *  1. the two ways to bring someone in: invite them into the family, or share the app with a friend;
 *  2. what the family added lately (newest first; tap opens the album);
 *  3. the shared albums;
 *  4. the members, their roles and the TVs (its own page).
 */
@Composable
fun FamilyTab(push: (Overlay) -> Unit, waitingApproval: Int) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    var inviting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val download = remember { downloadPage(context) }
    val start = remember { FamilyActivity.cached(context).takeIf { it.isNotEmpty() } }   // last result, read once
    val events by produceState(start, tick) {
        value = runCatching { withContext(Dispatchers.IO) { FamilyActivity.recent(context, force = tick > 0) } }
            .onFailure { error = it.message }.getOrDefault(value ?: emptyList())
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TabHeader("Family", onSettings = { push(Overlay.Settings) }, sub = "What you share, and who with") {
            IconButton(onClick = { tick++ }) { Icon(Icons.Default.Refresh, "Refresh") }
        }
        if (waitingApproval > 0) Text(
            if (waitingApproval == 1) "1 person wants to join the family · Review" else "$waitingApproval people want to join · Review",
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Palette.ground,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp).fillMaxWidth().clip(Gold.medium)
                .background(Palette.amber).clickable { push(Overlay.Family) }.padding(horizontal = 14.dp, vertical = 10.dp))

        // This week in our family: the weekly digest, made on the family server (hidden when it has none).
        DigestCard(onOpen = { push(Overlay.Digest) }, modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))

        // 1. Bring people in.
        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!family.isKid) Button(onClick = { inviting = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.PersonAdd, null, Modifier.size(18.dp)); Text("  Invite to our family")
            }
            if (download != null) OutlinedButton(onClick = { shareBipPic(context, download) }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Share, null, Modifier.size(18.dp)); Text("  Share BipPic with a friend")
            }
            val why = listOfNotNull(
                if (!family.isKid) "An invite brings someone into this family's photos." else null,
                if (download != null) "Sharing the app gives a friend the download page: they use their own server, never yours." else null,
            ).joinToString(" ")
            if (why.isNotEmpty()) Text(why, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
        error?.let { Text(it, color = Palette.amber, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 18.dp)) }
        // Where you stand, in one line (green "All private", or amber "2 things shared outside the family").
        PrivacyCheckLine({ push(Overlay.Privacy) }, Modifier.padding(horizontal = 18.dp, vertical = 6.dp))

        // 2. What's new.
        Section("Latest from the family")
        val list = events
        when {
            list == null -> CircularProgressIndicator(Modifier.padding(horizontal = 18.dp, vertical = 8.dp).size(24.dp))
            list.isEmpty() -> Text("Nothing new in the shared albums these last 30 days.", color = Palette.muted,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 18.dp))
            else -> list.take(20).forEach { e -> ActivityRow(e) {
                push(Overlay.Results(e.albumName) { FamilyActivity.albumItems(context, e.albumId) })
            } }
        }

        // 3. Shared albums.
        Section("Shared albums")
        AlbumGrid(push, shared = true)

        // Photo frames ("Grandparents mode"): adults set them up; hearts from them, quietly, on my photos.
        if (!family.isKid) FramesEntry(onOpen = { push(Overlay.Frames) },
            onHearts = { title, items -> push(Overlay.Results(title) { items }) })

        // 4. Members and TVs.
        Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp).fillMaxWidth().clip(Gold.medium).background(Palette.card)
            .clickable { push(Overlay.Family) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Groups, null, tint = Palette.blue)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Members and TVs", fontWeight = FontWeight.SemiBold)
                Text(if (family.isAdmin) "Roles, join requests, the family TVs" else "Who is in the family", fontSize = 12.sp, color = Palette.muted)
            }
            Icon(Icons.Default.ChevronRight, null, tint = Palette.muted)
        }
        Spacer(Modifier.height(24.dp))
    }
    InviteFlow(inviting, onClose = { inviting = false }, onError = { error = it })
}

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 18.dp, top = 18.dp, bottom = 8.dp))
}

/** "Samira added 12 photos to Thanksgiving · 2 h ago", with the newest photo on the right. */
@Composable
private fun ActivityRow(e: FamilyActivity.Event, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Palette.blue), contentAlignment = Alignment.Center) {
            Text(e.who.take(1).uppercase(), color = Palette.ground, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            val what = if (e.items.all { it.isVideo }) (if (e.items.size == 1) "1 video" else "${e.items.size} videos")
                else Notify.plural(e.items.size)
            Text("${e.who} added $what to ${e.albumName}", fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(ago(e.at), fontSize = 12.sp, color = Palette.muted)
        }
        e.items.firstOrNull()?.let { Thumb(it, Modifier.size(52.dp).clip(Gold.small)) }
    }
}

/** "just now", "5 min ago", "2 h ago", "yesterday", "3 days ago", or the date. */
fun ago(ms: Long, now: Long = System.currentTimeMillis()): String {
    val min = (now - ms) / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} h ago"
        min < 48 * 60 -> "yesterday"
        min < 7 * 24 * 60 -> "${min / (24 * 60)} days ago"
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(ms))
    }
}

/**
 * The family server's public download page ("for friends", /family/get), or null when this phone
 * doesn't know a server yet (the open version before setup): then the button is hidden.
 */
fun downloadPage(context: Context): String? =
    runCatching { Family.get(context).serverUrl }.getOrNull()?.trimEnd('/')?.takeIf { it.startsWith("https://") }?.let { "$it/family/get" }

/** Android's share sheet with a short, honest message and the download page. */
fun shareBipPic(context: Context, url: String) {
    val text = "BipPic: private family photos on your own server, no ads, no tracking. For Android phones and Fire TV: $url"
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
    }, "Share BipPic"))
}
