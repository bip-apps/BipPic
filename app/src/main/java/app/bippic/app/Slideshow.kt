package app.bippic.app

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import coil3.compose.AsyncImage
import app.bippic.library.Images
import app.bippic.library.Item
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/**
 * Full-screen slideshow: each photo slowly zooms and drifts ("Ken Burns"), then crossfades into
 * the next. Photos only (videos are skipped). The screen stays on while it plays.
 */
@Composable
fun Slideshow(all: List<Item>, start: Int, onClose: () -> Unit) {
    val items = remember(all) { all.filter { !it.isVideo } }
    if (items.isEmpty()) { LaunchedEffect(Unit) { onClose() }; return }
    BackHandler(onBack = onClose)
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }

    val first = remember(all, start) { items.indexOf(all.getOrNull(start)).coerceAtLeast(0) }
    var index by remember { mutableIntStateOf(first) }
    var playing by remember { mutableStateOf(true) }
    var controls by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(6) }

    LaunchedEffect(index, playing, seconds) {
        if (!playing) return@LaunchedEffect
        delay(seconds * 1000L)
        index = (index + 1) % items.size
    }

    Box(Modifier.fillMaxSize().background(Color.Black)
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controls = !controls }) {
        Crossfade(targetState = index, animationSpec = tween(1400), label = "slide") { i -> KenBurns(items[i], i, seconds) }

        // Place and date, quietly, like a caption.
        val cur = items[index]
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000))))
            .navigationBarsPadding().padding(Gold.s5)) {
            cur.city?.let { Text(it, color = Color.White, style = MaterialTheme.typography.headlineSmall) }
            Text(DateFormat.getDateInstance(DateFormat.LONG).format(Date(cur.taken)), color = Color(0xFFDDE5EC),
                style = MaterialTheme.typography.bodyMedium)
        }

        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent)))
                .statusBarsPadding().padding(Gold.s3), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Gold.s3)) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                Text("${index + 1} / ${items.size}", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f))
                listOf(3, 6, 10).forEach { s ->
                    Text("${s}s", color = if (s == seconds) Palette.ground else Color.White, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clip(Gold.pill).background(if (s == seconds) Color.White else Color(0x33FFFFFF))
                            .clickable { seconds = s }.padding(horizontal = Gold.s4, vertical = Gold.s2))
                }
                IconButton(onClick = { playing = !playing }) {
                    Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", tint = Color.White)
                }
            }
        }
    }
}

/** One photo, slowly zooming from 1.0 to φ^0.25 (~1.13) and drifting, alternating direction. */
@Composable
private fun KenBurns(item: Item, i: Int, seconds: Int) {
    val context = LocalContext.current
    val model by produceState<Any?>(item.localUri?.let(Uri::parse), item.key) {
        if (value == null) value = Images.preview(context, item) ?: item.assetId?.let { Images.thumbnail(context, it) }
    }
    val t = remember(item.key) { Animatable(0f) }
    LaunchedEffect(item.key) { t.animateTo(1f, tween((seconds + 2) * 1000, easing = LinearEasing)) }
    val dir = if (i % 2 == 0) 1f else -1f
    Box(Modifier.fillMaxSize()) {
        if (model != null) AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val z = 1f + 0.13f * t.value
                scaleX = z; scaleY = z
                translationX = dir * 28f * t.value
                translationY = -dir * 18f * t.value
            })
    }
}
