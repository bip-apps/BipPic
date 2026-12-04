package app.bippic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.bippic.immich.Digest
import app.bippic.library.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** A digest picture, fetched through the family server (only those in this person's digest). */
@Composable
private fun DigestPicture(id: String, modifier: Modifier, size: String = "thumbnail") {
    val context = LocalContext.current
    val file by produceState<File?>(null, id, size) { value = withContext(Dispatchers.IO) { Digest.picture(context, id, size) } }
    Box(modifier.background(Palette.tile)) {
        file?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/**
 * "This week in our family", at the top of the Family tab: one warm line and a few photos. Hidden when the
 * family server has no digest (an older server) or can't be reached.
 */
@Composable
fun DigestCard(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val d by produceState(Digest.last) {
        runCatching { withContext(Dispatchers.IO) { Digest.week(context) } }.onSuccess { value = it }
    }
    val digest = d ?: return
    Column(modifier.fillMaxWidth().clip(Gold.medium).background(Palette.card).clickable(onClick = onOpen).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoAwesome, null, tint = Palette.amber, modifier = Modifier.size(20.dp))
            Text(DigestWords.TITLE, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp).weight(1f))
            Icon(Icons.Default.ChevronRight, null, tint = Palette.muted)
        }
        Text(DigestWords.headline(digest), fontSize = 13.sp, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp))
        val strip = (digest.highlights.ifEmpty { digest.memories }).take(4)
        if (strip.isNotEmpty()) Row(Modifier.padding(top = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            strip.forEach { DigestPicture(it.id, Modifier.weight(1f).aspectRatio(1f).clip(Gold.small)) }
            repeat(4 - strip.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

private fun range(from: Long, to: Long): String {
    val f = DateFormat.getDateInstance(DateFormat.MEDIUM)
    return f.format(Date(from)) + " – " + f.format(Date(to - 1))
}

/** The full digest, swiped through: the best photos, the numbers, memories. Photos open as a slideshow. */
@Composable
fun DigestScreen(onBack: () -> Unit, onSlideshow: (List<Item>, Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var digest by remember { mutableStateOf(Digest.last) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val loaded by produceState(digest != null) {
        runCatching { withContext(Dispatchers.IO) { Digest.week(context) } }
            .onSuccess { if (digest?.kind != "now") digest = it }.onFailure { error = "Couldn't reach your family server just now." }
        value = true
    }
    fun play(photos: List<DigestWords.Photo>, start: Int) {
        if (busy) return
        busy = true
        scope.launch {
            val items = withContext(Dispatchers.IO) { Digest.items(context, photos) }
            busy = false
            if (items.isNotEmpty()) onSlideshow(items, start.coerceIn(0, items.size - 1))
        }
    }

    Column(Modifier.fillMaxSize().background(Palette.ground)) {
        val d = digest
        PageHeader(DigestWords.TITLE, onBack, sub = d?.let {
            if (it.kind == "now") "The last 7 days" else range(it.from, it.to)
        } ?: "Made on your own family server") {
            IconButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Digest.upToNow(context) } }
                        .onSuccess { if (it != null) digest = it; error = null }
                        .onFailure { error = it.message ?: "Couldn't reach your family server just now." }
                    busy = false
                }
            }) { Icon(Icons.Default.Refresh, "Up to today") }
        }
        error?.let { Text(it, color = Palette.amber, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 18.dp)) }
        if (d == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!loaded) CircularProgressIndicator()
                else Text("No digest from your family server yet.", color = Palette.muted)
            }
            return@Column
        }
        val pages = DigestWords.pages(d)
        val pager = rememberPagerState { pages.size }
        // Dots: where you are in the swipe.
        if (pages.size > 1) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
            pages.indices.forEach { i ->
                Box(Modifier.padding(horizontal = 4.dp).size(if (i == pager.currentPage) 9.dp else 7.dp).clip(CircleShape)
                    .background(if (i == pager.currentPage) Palette.blue else Palette.chip))
            }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp).navigationBarsPadding()) {
                when (pages[i]) {
                    DigestWords.Page.HIGHLIGHTS -> Highlights(d, busy, ::play)
                    DigestWords.Page.NUMBERS -> Numbers(d)
                    DigestWords.Page.MEMORIES -> Memories(d, busy, ::play)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        Text("Made on your own family server, from what the family TV may show. Swipe for more.",
            style = MaterialTheme.typography.labelMedium, color = Palette.muted,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 8.dp))
    }
}

@Composable
private fun Big(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 10.dp, bottom = 12.dp))
}

@Composable
private fun Highlights(d: DigestWords.Digest, busy: Boolean, play: (List<DigestWords.Photo>, Int) -> Unit) {
    Big(DigestWords.headline(d))
    if (d.highlights.isEmpty()) return
    Button(onClick = { play(d.highlights, 0) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp)); Text(if (busy) "  Getting the photos…" else "  Play as a slideshow")
    }
    Spacer(Modifier.height(12.dp))
    d.highlights.chunked(2).forEachIndexed { row, pair ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEachIndexed { k, p ->
                Column(Modifier.weight(1f).clickable { play(d.highlights, row * 2 + k) }) {
                    DigestPicture(p.id, Modifier.fillMaxWidth().aspectRatio(1f).clip(Gold.small))
                    val caption = listOfNotNull(p.by, p.city).joinToString(" · ")
                    if (caption.isNotEmpty()) Text(caption, fontSize = 12.sp, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DigestWords.whyLine(p.why)?.let { Text(it, fontSize = 11.sp, color = Palette.amber, maxLines = 1) }
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Numbers(d: DigestWords.Digest) {
    Big(if (d.kid) "New in the family" else "The week in numbers")
    if (!d.kid && !d.empty) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOfNotNull(
            (d.photos ?: 0).let { it.toString() to if (it == 1) "photo" else "photos" },
            (d.videos ?: 0).takeIf { it > 0 }?.let { it.toString() to if (it == 1) "video" else "videos" },
            (d.people ?: 0).toString() to "of you added some",
        ).forEach { (n, label) ->
            Column(Modifier.weight(1f).clip(Gold.medium).background(Palette.card).padding(12.dp)) {
                Text(n, style = MaterialTheme.typography.headlineMedium, color = Palette.blue)
                Text(label, fontSize = 12.sp, color = Palette.muted)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    DigestWords.whoLines(d).forEach { Text(it, modifier = Modifier.padding(vertical = 4.dp)) }
    DigestWords.heartsLine(d.hearts)?.let {
        Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF4D6D), modifier = Modifier.size(18.dp))
            Text(it, modifier = Modifier.padding(start = 8.dp))
        }
    }
    DigestWords.joinedLines(d).forEach { Text(it, modifier = Modifier.padding(vertical = 4.dp)) }
}

@Composable
private fun Memories(d: DigestWords.Digest, busy: Boolean, play: (List<DigestWords.Photo>, Int) -> Unit) {
    Big("On this day, in past years")
    d.memories.forEachIndexed { i, p ->
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).clickable(enabled = !busy) { play(d.memories, i) }) {
            DigestPicture(p.id, Modifier.fillMaxWidth().aspectRatio(p.ratio.coerceIn(0.6f, 1.8f)).clip(Gold.medium), size = "preview")
            Text(DigestWords.memoryLabel(p), fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
