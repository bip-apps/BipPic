package app.bippic.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bippic.immich.Family
import app.bippic.immich.ImmichException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/*
 * A friend's BipPic (circles step 2, public build): someone invited as a Friend has no account in the family's
 * library at all. Their app opens on "Shared with you": the albums and photos adults shared with Friends, as the
 * cleaned copies the server makes (large, date and town only), with likes and short comments. Nothing else: no
 * timeline, people, map, memories, TV, family or invites. Saving is offered only where the sharer allowed it.
 */

@Composable
fun FriendHome(onSignedOut: () -> Unit) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    var open by remember { mutableStateOf<Family.SharedAlbum?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var removed by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    val albums by produceState<List<Family.SharedAlbum>?>(null, tick) {
        value = runCatching { withContext(Dispatchers.IO) { family.sharedAlbums() } }.onFailure {
            if (it is ImmichException && it.code == 401) removed = true else error = it.message ?: "Couldn't reach the server"
        }.getOrDefault(emptyList())
    }
    fun signOut() { family.friendSignOut(); onSignedOut() }

    if (removed) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Not shared with you any more") },
            text = { Text("This phone was signed out as a friend. Ask for a new invite if it was a mistake.") },
            confirmButton = { TextButton(onClick = { signOut() }) { Text("OK") } },
        )
        return
    }
    open?.let { a -> SharedAlbumScreen(a, onBack = { open = null; tick++ }, onRemoved = { removed = true }); return }

    Column(Modifier.fillMaxSize().background(Palette.ground).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = Gold.s5, top = Gold.s4, end = Gold.s2), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Shared with you", style = MaterialTheme.typography.headlineMedium)
                Text(family.friendFrom.takeIf { it.isNotBlank() }?.let { "Photos $it and their family share with you" }
                    ?: "Photos a family shares with you", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Refresh") }, onClick = { menu = false; error = null; tick++ })
                    DropdownMenuItem({ Text("Sign out of this phone") }, onClick = { menu = false; confirmSignOut = true })
                }
            }
        }
        error?.let { Text(it, color = Palette.amber, modifier = Modifier.padding(horizontal = Gold.s5, vertical = Gold.s2)) }
        val list = albums
        when {
            list == null -> Box(Modifier.fillMaxWidth().padding(Gold.s6), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Text("Nothing shared with you yet. When someone shares photos with friends, they appear here.",
                color = Palette.muted, modifier = Modifier.padding(Gold.s5))
            else -> LazyColumn(Modifier.weight(1f).navigationBarsPadding()) {
                items(list, key = { it.id }) { a -> AlbumCard(a) { open = a } }
            }
        }
    }
    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        title = { Text("Sign out of this phone?") },
        text = { Text("You'll need a new invite to see these photos again on this phone.") },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; signOut() }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
    )
}

@Composable
private fun AlbumCard(a: Family.SharedAlbum, onOpen: () -> Unit) {
    val now = System.currentTimeMillis() / 1000
    Column(Modifier.fillMaxWidth().padding(horizontal = Gold.s4, vertical = Gold.s2).clip(Gold.large).background(Palette.card)
        .clickable(onClick = onOpen)) {
        Box(Modifier.fillMaxWidth().height(180.dp).background(Palette.tile)) {
            a.cover?.let { n -> SharedImage(a.id, n, ContentScale.Crop, Modifier.fillMaxSize()) }
        }
        Column(Modifier.padding(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
            Text(a.title.ifBlank { if (a.count == 1) "1 photo" else "${a.count} photos" }, style = MaterialTheme.typography.titleMedium)
            Text(listOfNotNull("From ${a.from}", if (a.count == 1) "1 photo" else "${a.count} photos",
                a.expiresAt?.let { CircleWords.ends(it, now) }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        }
    }
}

/** One shared copy, fetched with this phone's friend key and kept in the app's private cache. */
@Composable
private fun SharedImage(id: Long, n: Int, scale: ContentScale, modifier: Modifier) {
    val context = LocalContext.current
    val file by produceState<File?>(null, id, n) {
        value = runCatching { withContext(Dispatchers.IO) { Family.get(context).sharedPhoto(id, n) } }.getOrNull()
    }
    file?.let { AsyncImage(it, null, contentScale = scale, modifier = modifier) }
}

@Composable
private fun SharedAlbumScreen(a: Family.SharedAlbum, onBack: () -> Unit, onRemoved: () -> Unit) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var viewer by remember { mutableStateOf<Int?>(null) }
    var comment by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val detail by produceState<Family.SharedAlbumDetail?>(null, a.id, tick) {
        value = runCatching { withContext(Dispatchers.IO) { family.sharedAlbum(a.id) } }.onFailure {
            if (it is ImmichException && it.code == 401) onRemoved() else message = it.message
        }.getOrNull()
    }
    BackHandler { if (viewer != null) viewer = null else onBack() }
    val d = detail
    viewer?.let { start ->
        if (d != null) { PhotoViewer(d, start, onChanged = { tick++ }, onClose = { viewer = null }); return }
    }
    Column(Modifier.fillMaxSize().background(Palette.ground)) {
        PageHeader(a.title.ifBlank { "Shared with you" }, onBack, sub = "From ${a.from}" + if (a.download) "" else " · view only")
        message?.let { Text(it, color = Palette.amber, modifier = Modifier.padding(horizontal = Gold.s5)) }
        if (d == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Column }
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().navigationBarsPadding(),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            itemsIndexed(d.photos, key = { _, p -> p.n }) { i, p ->
                Box(Modifier.aspectRatio(1f).background(Palette.tile).clickable { viewer = i }) {
                    SharedImage(a.id, p.n, ContentScale.Crop, Modifier.fillMaxSize())
                    if (p.likes > 0) Row(Modifier.align(Alignment.BottomStart).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Favorite, null, tint = Color.White, modifier = Modifier.padding(end = 2.dp).height(14.dp))
                        Text("${p.likes}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (d.album.comments) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(Gold.s5), verticalArrangement = Arrangement.spacedBy(Gold.s2)) {
                    Text("Comments", style = MaterialTheme.typography.titleMedium)
                    if (d.comments.isEmpty()) Text("No comments yet.", color = Palette.muted)
                    d.comments.forEach { c ->
                        Column {
                            Text(c.by, style = MaterialTheme.typography.labelMedium, color = if (c.friend) Palette.muted else Palette.blue)
                            Text(c.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    OutlinedTextField(comment, { comment = it.take(280) }, label = { Text("Write a comment") },
                        modifier = Modifier.fillMaxWidth())
                    Button(enabled = comment.isNotBlank(), onClick = {
                        val text = comment
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { family.commentShared(a.id, text) } }
                                .onSuccess { comment = ""; tick++ }.onFailure { message = it.message }
                        }
                    }) { Text("Send") }
                    Text("${a.from} and their family see your comments. Other friends see them as \"A friend\".",
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
            }
        }
    }
}

@Composable
private fun PhotoViewer(d: Family.SharedAlbumDetail, start: Int, onChanged: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = start) { d.photos.size }
    val likes = remember { mutableStateOf(d.photos.associate { it.n to (it.liked to it.likes) }) }
    var message by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
            SharedImage(d.album.id, d.photos[i].n, ContentScale.Fit, Modifier.fillMaxSize())
        }
        val p = d.photos[pager.currentPage]
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(Gold.s2), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Text("${pager.currentPage + 1} / ${d.photos.size}", color = Color.White, modifier = Modifier.weight(1f))
            if (d.album.download) IconButton(onClick = {
                scope.launch {
                    message = runCatching { withContext(Dispatchers.IO) { family.saveSharedPhoto(d.album.id, p.n) } }
                        .fold({ "Saved to Pictures/BipPic" }, { it.message ?: "Couldn't save" })
                }
            }) { Icon(Icons.Default.Download, "Save to this phone", tint = Color.White) }
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f))
            .navigationBarsPadding().padding(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
            message?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(CircleWords.caption(p.date, p.place), color = Color.White, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium)
                val (liked, count) = likes.value[p.n] ?: (false to 0)
                IconButton(onClick = {
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { family.likeShared(d.album.id, p.n) } }
                            .onSuccess { likes.value = likes.value + (p.n to it); onChanged() }
                            .onFailure { message = it.message }
                    }
                }) {
                    Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, if (liked) "Unlike" else "Like",
                        tint = if (liked) Color(0xFFFF6B8A) else Color.White)
                }
                if (count > 0) Text("$count", color = Color.White)
            }
        }
    }
}
