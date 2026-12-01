package app.bippic.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.TvOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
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
import java.text.DateFormat
import java.util.Date

@Composable
fun ItemViewer(items: List<Item>, start: Int, onChanged: () -> Unit, onClose: () -> Unit,
               onSlideshow: (List<Item>, Int) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (items.size - 1).coerceAtLeast(0))) { items.size }
    val current = items.getOrNull(pager.currentPage) ?: return onClose()
    var favourite by remember(current.key) { mutableStateOf(current.favourite) }
    var confirmDelete by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val kid = remember { app.bippic.immich.Family.get(context).isKid }
    var chrome by remember { mutableStateOf(true) }          // one tap hides everything but the photo
    var details by remember { mutableStateOf(false) }
    var sendTo by remember { mutableStateOf(false) }
    var showOnTv by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(current.key) { current.assetId?.let { id -> withContext(Dispatchers.IO) { LibraryDb.get(context).viewed(id) } } }
    // Actions that need the photo on the server say so instead of doing nothing.
    val onServer = current.assetId != null
    fun needsServer(block: () -> Unit) { if (onServer) block() else message = "Not backed up yet: this works once it's on the server" }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { items[it].key }) { page ->
            val item = items[page]
            if (item.isVideo) VideoPage(item, active = page == pager.currentPage, onSwipeDown = onClose)
            else PhotoPage(item, onTap = { chrome = !chrome }, onSwipeDown = onClose)
        }
        androidx.compose.animation.AnimatedVisibility(chrome, enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
        Row(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent)))
            .statusBarsPadding().padding(Gold.s3), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(DateFormat.getDateInstance(DateFormat.LONG).format(Date(current.taken)),
                    color = Color.White, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(current.city, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(current.taken))).joinToString(" · "),
                    color = Color(0xFFC9D2DC), style = androidx.compose.material3.MaterialTheme.typography.labelMedium)
            }
        }
        }
        androidx.compose.animation.AnimatedVisibility(chrome, enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
        Column(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000))))
            .navigationBarsPadding().padding(horizontal = Gold.s3, vertical = Gold.s3)) {
            Text(when (current.where) {
                Item.Where.BOTH -> "Backed up · also on this phone"
                Item.Where.SERVER_ONLY -> if (current.offlinePath != null) "On the server · ready offline" else "On the server"
                Item.Where.PHONE_ONLY -> "Only on this phone · backs up soon"
            }, color = Color(0xFFC9D2DC), fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp))
            message?.let { Text(it, color = Palette.amber, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)) }
            // One action bar: the everyday actions, labelled; the rest under "More".
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                ViewerAction(Icons.AutoMirrored.Filled.Send, "To family", enabled = onServer) { needsServer { sendTo = true } }
                ViewerAction(Icons.Default.Tv, "TV", enabled = onServer) { needsServer { showOnTv = true } }
                ViewerAction(if (favourite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    "Favourite", enabled = onServer,
                    tint = if (favourite) Color(0xFFFF8FA3) else Color.White) {
                    needsServer {
                        favourite = !favourite
                        val id = current.assetId!!
                        val on = favourite
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    Immich.get(context).put("/api/assets", JSONObject().put("ids", JSONArray().put(id)).put("isFavorite", on))
                                    LibraryDb.get(context).setRemoteFavourite(id, on)
                                }
                                onChanged()
                            }.onFailure { favourite = !on; message = "Couldn't reach the server" }
                        }
                    }
                }
                ViewerAction(Icons.Default.Info, "Info") { details = true }
                if (!kid) ViewerAction(Icons.Default.Delete, "Delete", enabled = onServer) { needsServer { confirmDelete = true } }
                Box {
                    ViewerAction(Icons.Default.MoreVert, "More") { more = true }
                    DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        DropdownMenuItem(text = { Text("Slideshow from here") }, leadingIcon = { Icon(Icons.Default.Slideshow, null) },
                            onClick = { more = false; onSlideshow(items, pager.currentPage) })
                        if (current.localUri != null && !kid) DropdownMenuItem(text = { Text("Share outside the family…") },
                            leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                                more = false
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                    type = if (current.isVideo) "video/*" else "image/*"
                                    putExtra(Intent.EXTRA_STREAM, Uri.parse(current.localUri))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }, "Share"))
                            })
                        if (current.where == Item.Where.SERVER_ONLY) DropdownMenuItem(text = { Text("Save to phone (original quality)") },
                            leadingIcon = { Icon(Icons.Default.Download, null) }, onClick = {
                                more = false
                                message = "Saving the original…"
                                scope.launch {
                                    val ok = runCatching { withContext(Dispatchers.IO) { app.bippic.library.Originals.saveToPhone(context, current) } }
                                        .getOrDefault(false)
                                    message = if (ok) "Saved to Pictures/BipPic in original quality" else "Couldn't save it, try again"
                                    if (ok) onChanged()
                                }
                            })
                        if (current.assetId != null && !kid) DropdownMenuItem(text = { Text("Hide from the family TV") },
                            leadingIcon = { Icon(Icons.Default.TvOff, null) }, onClick = {
                                more = false
                                val id = current.assetId
                                scope.launch {
                                    message = runCatching { withContext(Dispatchers.IO) { app.bippic.immich.FamilyTv.hide(context, listOf(id), label = "1 photo") } }
                                        .fold({ "Hidden from the family TV" }, { it.message ?: "Couldn't reach the server" })
                                }
                            })
                    }
                }
            }
        }
        }
    }
    if (details) DetailsSheet(current, onDismiss = { details = false })
    if (showOnTv) current.assetId?.let { id ->
        ShowOnTvDialog(listOf(id), onDismiss = { showOnTv = false }) { msg -> showOnTv = false; message = msg }
    }
    // "Who can see this?" (circles) in the public build; the family build keeps "Send to…" as it was.
    if (sendTo) WhoCanSeeSheet(listOf(current), onDismiss = { sendTo = false }) { msg -> sendTo = false; message = msg }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Move to the trash?") },
        text = { Text("It goes to your server's trash for 30 days, then it is deleted for everyone who sees it. A copy on this phone stays until Smart storage or you remove it.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                val id = current.assetId ?: return@TextButton
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            Immich.get(context).delete("/api/assets", JSONObject().put("ids", JSONArray().put(id)))
                            LibraryDb.get(context).removeRemote(listOf(id))
                        }
                        onChanged(); onClose()
                    }.onFailure { message = "Couldn't reach the server" }
                }
            }) { Text("Move to trash") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** One button of the viewer's action bar: icon over a short word. Dimmed when it can't be used yet. */
@Composable
private fun ViewerAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true,
                         tint: Color = Color.White, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else 0.4f
    Column(Modifier.width(58.dp).clip(Gold.medium).clickable(onClick = onClick).padding(vertical = Gold.s2),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, label, tint = tint.copy(alpha = alpha), modifier = Modifier.size(24.dp))
        Text(label, color = Color.White.copy(alpha = 0.85f * alpha), fontSize = 11.sp, maxLines = 1,
            modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun PhotoPage(item: Item, onTap: () -> Unit, onSwipeDown: () -> Unit) {
    val context = LocalContext.current
    var preview by remember(item.key) { mutableStateOf<File?>(null) }
    var thumb by remember(item.key) { mutableStateOf<File?>(null) }
    if (item.localUri == null) {
        LaunchedEffect(item.key) {
            item.assetId?.let { thumb = Images.thumbnail(context, it) }
            preview = Images.preview(context, item)
        }
    }
    var scale by remember(item.key) { mutableFloatStateOf(1f) }
    var offset by remember(item.key) { mutableStateOf(Offset.Zero) }
    var pull by remember(item.key) { mutableFloatStateOf(0f) }        // swipe-down distance
    // Zooming into a server photo swaps in the full original (verified), for real detail.
    var original by remember(item.key) { mutableStateOf<File?>(null) }
    val zoomed = scale > 1.2f
    LaunchedEffect(item.key, zoomed) {
        if (zoomed && item.localUri == null && original == null) original = app.bippic.library.Originals.cached(context, item)
    }
    val model: Any? = item.localUri?.let(Uri::parse) ?: original ?: preview ?: thumb
    val backdrop: Any? = item.localUri?.let(Uri::parse) ?: thumb
    Box(Modifier.fillMaxSize()
        .pointerInput(item.key) {
            detectTapGestures(
                onTap = { onTap() },
                onDoubleTap = { at ->
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero }
                    else { scale = 2.5f; offset = Offset((size.width / 2f - at.x) * 1.5f, (size.height / 2f - at.y) * 1.5f) }
                },
            )
        }
        .pointerInput(item.key) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val zoom = event.calculateZoom()
                    val pan = event.calculatePan()
                    when {
                        event.changes.size >= 2 || scale > 1f -> {          // zoom / move inside the photo
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            offset = if (scale == 1f) Offset.Zero else offset + pan
                            event.changes.forEach { it.consume() }
                        }
                        kotlin.math.abs(pan.y) > kotlin.math.abs(pan.x) && (pull > 0f || pan.y > 0f) -> {   // pull down
                            pull = (pull + pan.y).coerceAtLeast(0f)
                            event.changes.forEach { it.consume() }
                        }
                    }
                } while (event.changes.any { it.pressed })
                if (pull > size.height * 0.18f) onSwipeDown() else pull = 0f
            }
        }, contentAlignment = Alignment.Center) {
        // The photo floats over a soft, dimmed, blurred version of itself (Android 12+).
        if (backdrop != null) AsyncImage(model = backdrop, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().blur(55.dp).graphicsLayer { alpha = 0.55f })
        Box(Modifier.fillMaxSize().background(Color(0x66000000)))
        val fade = (1f - pull / 900f).coerceIn(0.3f, 1f)
        if (model != null) AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale * fade.coerceAtLeast(0.85f); scaleY = scaleX
                translationX = offset.x; translationY = offset.y + pull; alpha = fade
            })
        if (model == null) CircularProgressIndicator()
    }
}

@Composable
private fun VideoPage(item: Item, active: Boolean, onSwipeDown: () -> Unit) {
    val context = LocalContext.current
    val player = remember(item.key) {
        val builder = ExoPlayer.Builder(context)
        val mediaItem = if (item.localUri != null) MediaItem.fromUri(Uri.parse(item.localUri)) else {
            // Streamed from Immich (its playback version), the key sent as a header, never in the URL.
            val immich = Immich.get(context)
            val base = immich.cachedBase
            // Through BipPic's own HTTPS client, so a "Home Wi-Fi only" server's pinned certificate applies too.
            val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(immich.httpClient)
                .setDefaultRequestProperties(mapOf(immich.authHeader()))
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(http))
            MediaItem.fromUri("$base/api/assets/${item.assetId}/video/playback")
        }
        builder.build().apply { setMediaItem(mediaItem); prepare() }
    }
    LaunchedEffect(active) { player.playWhenReady = active }
    DisposableEffect(player) { onDispose { player.release() } }
    // Swipe down closes, like on photos. Watched before the player sees the touch, without taking it,
    // so the player's own buttons and seek bar still work.
    Box(Modifier.fillMaxSize().pointerInput(item.key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var last = down.position
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.firstOrNull { it.id == down.id }?.let { last = it.position }
            } while (event.changes.any { it.pressed })
            val dy = last.y - down.position.y
            val dx = kotlin.math.abs(last.x - down.position.x)
            if (dy > size.height * 0.18f && dy > dx * 2) onSwipeDown()
        }
    }) {
        AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize())
    }
}
