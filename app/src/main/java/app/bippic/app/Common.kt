package app.bippic.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.bippic.library.Images
import app.bippic.library.Item
import app.bippic.library.Library
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// Colours from the screen designs: dark, photos first; soft blue for actions, warm amber for memories.
object Palette {
    val ground = Color(0xFF0B0F14)
    val card = Color(0xFF121A23)
    val chip = Color(0xFF161D26)
    val text = Color(0xFFE8EDF3)
    val muted = Color(0xFF9AA7B5)
    val blue = Color(0xFF8AB4FF)
    val amber = Color(0xFFF2B35B)
    val green = Color(0xFF7DD3A8)
    val tile = Color(0xFF1A2129)
    val outline = Color(0xFF78889B)
    val line = Color(0xFF344353)
    val error = Color(0xFFFF8A80)
}

val BipColors = darkColorScheme(
    primary = Palette.blue, onPrimary = Palette.ground,
    primaryContainer = Color(0xFF183856), onPrimaryContainer = Color(0xFFDCEAFF),
    secondary = Palette.amber, onSecondary = Palette.ground,
    secondaryContainer = Color(0xFF45321D), onSecondaryContainer = Color(0xFFFFE8C9),
    tertiary = Palette.blue, onTertiary = Palette.ground,
    tertiaryContainer = Color(0xFF183856), onTertiaryContainer = Color(0xFFDCEAFF),
    background = Palette.ground, onBackground = Palette.text,
    surface = Palette.ground, onSurface = Palette.text,
    surfaceVariant = Palette.card, onSurfaceVariant = Palette.muted,
    surfaceTint = Palette.blue,
    surfaceContainerLowest = Palette.ground, surfaceContainerLow = Palette.card,
    surfaceContainer = Palette.chip, surfaceContainerHigh = Palette.tile,
    surfaceContainerHighest = Color(0xFF253241),
    outline = Palette.outline, outlineVariant = Palette.line,
    inverseSurface = Palette.text, inverseOnSurface = Palette.ground, inversePrimary = Color(0xFF245679),
    error = Palette.error, onError = Palette.ground,
    errorContainer = Color(0xFF472624), onErrorContainer = Color(0xFFFFDAD6),
)

/** A server asset (Immich AssetResponseDto) as a timeline item. */
fun itemOf(a: JSONObject): Item {
    val id = a.getString("id")
    val taken = Library.parseTime(a.optString("fileCreatedAt").ifBlank { a.optString("localDateTime") })
    val city = a.optJSONObject("exifInfo")?.optString("city")?.takeIf { it.isNotBlank() && it != "null" }
    val w = a.optInt("width"); val h = a.optInt("height")
    return Item("r:$id", id, null, taken, a.optString("type") == "VIDEO", a.optLong("duration", 0L),
        a.optBoolean("isFavorite"), city, null, if (w > 0 && h > 0) w.toFloat() / h else 1f)
}

@Composable
fun Thumb(item: Item, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, square: Boolean = true, large: Boolean = false,
          onLongClick: (() -> Unit)? = null, selected: Boolean? = null) {
    val context = LocalContext.current
    var file by remember(item.key, large) { mutableStateOf<File?>(null) }
    if (item.localUri == null && item.assetId != null) {
        LaunchedEffect(item.key, large) {
            file = item.offlinePath?.let(::File) ?: Images.thumbnail(context, item.assetId)
            if (large && item.offlinePath == null) Images.preview(context, item)?.let { file = it }   // sharper for big tiles
        }
    }
    Box((if (square) modifier.aspectRatio(1f) else modifier).background(Palette.tile)
        .let { if (onClick != null) it.combinedClickable(onClick = onClick, onLongClick = onLongClick) else it }) {
        val model: Any? = item.localUri?.let(Uri::parse) ?: file
        val shrink = if (selected == true) 0.86f else 1f
        if (model != null) AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = shrink; scaleY = shrink }
                .let { if (selected == true) it.clip(Gold.small) else it })
        if (selected != null) Box(Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).clip(CircleShape)
            .background(if (selected) Palette.blue else Color(0x55000000))
            .border(2.dp, Color.White, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Default.Check, "Selected", tint = Palette.ground, modifier = Modifier.size(15.dp))
        }
        if (item.isVideo) Text(duration(item.durationMs), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.BottomStart).padding(5.dp))
        when (item.where) {
            Item.Where.PHONE_ONLY -> Icon(Icons.Default.FileUpload, "Only on this phone, waiting for backup", tint = Color.White,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp))
            Item.Where.SERVER_ONLY -> if (item.offlinePath == null) Icon(Icons.Default.CloudQueue, "On the server",
                tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp))
            Item.Where.BOTH -> Unit
        }
        if (item.favourite) Icon(Icons.Default.Favorite, "Favourite", tint = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
    }
}

fun duration(ms: Long): String {
    if (ms <= 0) return ""
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private val dayFmt = SimpleDateFormat("EEEE d MMMM", Locale.getDefault())
private val dayYearFmt = SimpleDateFormat("EEEE d MMMM yyyy", Locale.getDefault())

fun dayTitle(ms: Long): String {
    val c = Calendar.getInstance()
    val today = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    c.timeInMillis = ms
    val d = c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    val thisYear = Calendar.getInstance().get(Calendar.YEAR)
    return when {
        d == today -> "Today"
        d == today - 1 -> "Yesterday"
        c.get(Calendar.YEAR) == thisYear -> dayFmt.format(Date(ms))
        else -> dayYearFmt.format(Date(ms))
    }.replaceFirstChar { it.uppercase() }
}

/** Grid of items grouped by day, with the place of the day on the right. */
@Composable
fun DayGrid(items: List<Item>, onOpen: (Int) -> Unit, modifier: Modifier = Modifier, header: (LazyGridScope.() -> Unit)? = null) {
    val groups = remember(items) {
        items.withIndex().groupBy { dayTitle(it.value.taken) }.toList()
    }
    LazyVerticalGrid(GridCells.Adaptive(92.dp), modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        header?.invoke(this)
        groups.forEach { (day, entries) ->
            item(span = { GridItemSpan(maxLineSpan) }, key = "d-$day-${entries.first().index}") {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)) {
                    Text(day, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    entries.firstNotNullOfOrNull { it.value.city }?.let { Text(it, fontSize = 12.sp, color = Palette.muted) }
                }
            }
            items(entries, key = { it.value.key }) { (index, item) -> Thumb(item, onClick = { onOpen(index) }) }
        }
    }
}
