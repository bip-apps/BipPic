package app.bippic.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Restore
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import app.bippic.data.Account
import app.bippic.data.LocalDb
import app.bippic.data.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun Viewer(account: Account, photos: List<LocalDb.Photo>, start: Int, onChanged: () -> Unit, onClose: () -> Unit) {
    val pager = rememberPagerState(initialPage = start) { photos.size }
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    val current = photos.getOrNull(pager.currentPage) ?: return onClose()
    var favourite by remember(current.id) { mutableStateOf(current.favourite) }

    fun act(block: () -> Unit, close: Boolean) {
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { block(); account.sync() } }
            onChanged()
            if (close) onClose()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { photos[it].id }) { page ->
            val p = photos[page]
            if (p.isVideo) VideoPage(p, active = page == pager.currentPage) else PhotoPage(p)
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(current.taken)),
                    color = Color.White)
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)) {
            if (current.trashedAt == null) {
                IconButton(onClick = { favourite = !favourite; act({ account.api().setFavourite(current.id, favourite) }, false) }) {
                    Icon(if (favourite) Icons.Default.Favorite else Icons.Default.FavoriteBorder, "Favourite", tint = Color.White)
                }
                IconButton(onClick = { act({ account.api().trash(current.id) }, true) }) {
                    Icon(Icons.Default.Delete, "Move to trash", tint = Color.White)
                }
            } else {
                IconButton(onClick = { act({ account.api().restore(current.id) }, true) }) {
                    Icon(Icons.Default.Restore, "Restore", tint = Color.White)
                }
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(Icons.Default.DeleteForever, "Delete for good", tint = Color.White)
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete for good?") },
        text = { Text("It is removed from your home server and from all your phones. This can't be undone.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; act({ account.api().deleteForGood(current.id) }, true) }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
private fun rememberOriginal(p: LocalDb.Photo): Pair<File?, String?> {
    val context = LocalContext.current
    var file by remember(p.id) { mutableStateOf<File?>(null) }
    var error by remember(p.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(p.id) {
        runCatching { Media.original(context, p) }.onSuccess { file = it }.onFailure { error = it.message ?: "Can't open it" }
    }
    return file to error
}

@Composable
private fun PhotoPage(p: LocalDb.Photo) {
    val context = LocalContext.current
    val (file, error) = rememberOriginal(p)
    var thumb by remember(p.id) { mutableStateOf<File?>(null) }
    LaunchedEffect(p.id) { thumb = runCatching { Media.thumbnail(context, p) }.getOrNull() }
    var scale by remember(p.id) { mutableFloatStateOf(1f) }
    var offset by remember(p.id) { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().pointerInput(p.id) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                offset = if (scale == 1f) Offset.Zero else offset + pan
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        val model = file ?: thumb     // the sharp photo replaces the thumbnail when it arrives
        if (model != null) AsyncImage(model = model, contentDescription = p.name, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            })
        if (file == null && error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        error?.let { Text(it, color = Color.White) }
    }
}

@Composable
private fun VideoPage(p: LocalDb.Photo, active: Boolean) {
    val context = LocalContext.current
    val (file, error) = rememberOriginal(p)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            error != null -> Text(error, color = Color.White)
            file == null -> CircularProgressIndicator()
            else -> {
                val player = remember(file) {
                    ExoPlayer.Builder(context).build().apply {
                        setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                        prepare()
                    }
                }
                LaunchedEffect(active) { player.playWhenReady = active }
                DisposableEffect(player) { onDispose { player.release() } }
                AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
