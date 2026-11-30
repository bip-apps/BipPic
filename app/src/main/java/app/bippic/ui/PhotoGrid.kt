package app.bippic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import app.bippic.data.Account
import app.bippic.data.LocalDb
import app.bippic.data.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val monthFormat = SimpleDateFormat("MMMM yyyy", Locale.getDefault())

@Composable
fun PhotoGrid(
    account: Account,
    shelf: Shelf,
    version: Int,
    onOpen: (List<LocalDb.Photo>, Int) -> Unit,
    onBack: (() -> Unit)?,
    onRefresh: (suspend () -> Unit)? = null,
) {
    val photos by produceState(emptyList<LocalDb.Photo>(), shelf, version) {
        value = withContext(Dispatchers.IO) {
            when (shelf) {
                Shelf.Timeline -> account.db.timeline()
                Shelf.Favourites -> account.db.favourites()
                Shelf.Trash -> account.db.trash()
                is Shelf.InAlbum -> account.db.inAlbum(shelf.album.id)
            }
        }
    }
    val title = when (shelf) {
        Shelf.Timeline -> "Photos"
        Shelf.Favourites -> "Favourites"
        Shelf.Trash -> "Trash"
        is Shelf.InAlbum -> shelf.album.name
    }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 8.dp).weight(1f))
            if (onRefresh != null) IconButton(enabled = !refreshing, onClick = {
                scope.launch { refreshing = true; onRefresh(); refreshing = false }
            }) { Icon(Icons.Default.Refresh, "Refresh") }
        }
        if (shelf == Shelf.Trash) Text("Items are deleted for good 30 days after they were put here.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
        if (photos.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (shelf == Shelf.Timeline) "Your backed-up photos will appear here." else "Nothing here yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        // Group by month, newest first, with a header row per month.
        val groups = remember(photos) { photos.withIndex().groupBy { monthFormat.format(Date(it.value.taken)) } }
        LazyVerticalGrid(GridCells.Adaptive(96.dp), horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxSize()) {
            groups.forEach { (month, items) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "h-$month") {
                    Text(month.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 6.dp))
                }
                items(items, key = { it.value.id }) { (index, p) ->
                    Thumbnail(p, Modifier.clickable { onOpen(photos, index) })
                }
            }
        }
    }
}

@Composable
fun Thumbnail(p: LocalDb.Photo, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var file by remember(p.id) { mutableStateOf<File?>(null) }
    LaunchedEffect(p.id) { file = runCatching { Media.thumbnail(context, p) }.getOrNull() }
    Box(modifier.aspectRatio(1f).background(Color(0xFF1A2129))) {
        file?.let { AsyncImage(model = it, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (p.isVideo) Icon(Icons.Default.PlayCircle, "Video", tint = Color.White,
            modifier = Modifier.align(Alignment.Center).padding(4.dp))
        if (p.favourite) Icon(Icons.Default.Favorite, "Favourite", tint = Color.White,
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp))
    }
}
