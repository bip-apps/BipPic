package app.bippic.app

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.compose.AsyncImage
import app.bippic.immich.Frames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

private const val SECONDS = 12            // each photo, calmly
private const val KEEP = 150              // photos kept on the tablet for when the Wi-Fi is down
private const val REFRESH_MS = 15 * 60_000L
private val HeartRed = Color(0xFFFF4D6D)

private fun minuteNow(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

/**
 * The tablet as a photo frame ("Grandparents mode"): nothing to learn. New family photos appear by themselves, the
 * newest first with memories mixed in; the town and the date under each; a tap anywhere shows a big heart, a tap
 * on it tells the family "Grandma loved this". No menus, no settings: those are on the family member's phone
 * (what it shows, night hours, remove). At night it goes dark and lets the tablet sleep. Without Wi-Fi it keeps
 * showing the photos it kept. Leaving frame mode is hidden behind a 4-second press (for the family member).
 */
@Composable
fun FrameHome(onLeave: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<Frames.Feed?>(null) }
    var online by remember { mutableStateOf(true) }
    var removed by remember { mutableStateOf(false) }
    var kept by remember { mutableStateOf(Frames.kept(context)) }
    var loaded by remember { mutableStateOf(false) }
    var minute by remember { mutableIntStateOf(minuteNow()) }
    var index by remember { mutableIntStateOf(0) }
    var showHeart by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var loved by remember { mutableStateOf(setOf<String>()) }
    var leaving by remember { mutableStateOf(false) }
    BackHandler { }                                              // Back does nothing: it stays a frame

    // Full screen: no status or navigation bars (a swipe shows them for a moment).
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        val ctl = window?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }

    // New photos by themselves: the feed every 15 minutes; the next photos kept for offline; hearts sent later.
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val (f, ok) = withContext(Dispatchers.IO) { Frames.feed(context) }
                if (f != null) { feed = f; loved = loved + (f.recent + f.memories).filter { it.loved }.map { it.id } }
                online = ok
                loaded = true
                withContext(Dispatchers.IO) {
                    Frames.sendHearts(context)
                    if (ok && f != null) {
                        val keep = FrameLogic.keep(FrameLogic.order(f.recent, f.memories), KEEP)
                        keep.forEach { Frames.photo(context, it) }
                        Frames.forgetExcept(context, keep)
                    }
                }
                kept = withContext(Dispatchers.IO) { Frames.kept(context) }
            } catch (e: Frames.Removed) {
                removed = true
                return@LaunchedEffect
            }
            delay(REFRESH_MS)
        }
    }
    LaunchedEffect(Unit) { while (true) { minute = minuteNow(); delay(30_000) } }

    val f = feed
    val night = FrameLogic.isNight(minute, f?.nightFrom, f?.nightTo)
    // Day: the screen stays on. Night: dark, and the tablet may sleep (its own screen timeout).
    LaunchedEffect(night) {
        view.keepScreenOn = !night
        (context as? Activity)?.window?.let { w ->
            w.attributes = w.attributes.apply {
                screenBrightness = if (night) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }
    val order = remember(f, online, kept) {
        f?.let { FrameLogic.playable(FrameLogic.order(it.recent, it.memories), kept, online) }.orEmpty()
    }
    LaunchedEffect(index, order.size, night) {
        if (night || order.size < 2) return@LaunchedEffect
        delay(SECONDS * 1000L)
        index = (index + 1) % order.size
    }
    LaunchedEffect(showHeart, sent) { if (showHeart) { delay(if (sent) 3000 else 6000); showHeart = false; sent = false } }

    // The family member's way out: a long, deliberate press (4 s), then a question with "Keep showing photos" first.
    val base = LocalViewConfiguration.current
    val slowPress = remember(base) { object : ViewConfiguration by base { override val longPressTimeoutMillis: Long get() = 4000L } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        CompositionLocalProvider(LocalViewConfiguration provides slowPress) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures(onTap = { if (!removed) { showHeart = true; sent = false } }, onLongPress = { leaving = true })
            }) {
                when {
                    removed -> Message("This frame was removed by the family.", "Ask them to set it up again from their phone.",
                        action = "Set up again" to { Frames.leave(context); onLeave() })
                    night -> NightClock(minute)
                    order.isEmpty() -> Message(if (loaded) "Photos will appear here by themselves." else "Getting the photos…",
                        if (loaded && !online) "Waiting for the Wi-Fi." else f?.name?.takeIf { it.isNotBlank() }.orEmpty())
                    else -> {
                        val i = index % order.size
                        Crossfade(targetState = order[i], animationSpec = tween(1800), label = "frame") { p -> FrameSlide(p, i) }
                        Caption(order[i], order[i].id in loved, Modifier.align(Alignment.BottomStart))
                    }
                }
            }
        }

        // The big heart: a tap anywhere shows it, a tap on it tells the family.
        val current = order.getOrNull(index % order.size.coerceAtLeast(1))
        AnimatedVisibility(showHeart && !night && !removed && current != null, enter = fadeIn() + scaleIn(initialScale = 0.6f),
            exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(168.dp).clip(CircleShape).background(if (sent) HeartRed else Color(0xCC000000))
                    .pointerInput(current?.id) {
                        detectTapGestures(onTap = {
                            val id = current?.id ?: return@detectTapGestures
                            sent = true; loved = loved + id
                            scope.launch { withContext(Dispatchers.IO) { runCatching { Frames.heart(context, id) } } }
                        })
                    }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Favorite, "Love this photo", tint = if (sent) Color.White else HeartRed, modifier = Modifier.size(96.dp))
                }
                Text(if (sent) "Sent to the family" else "Love this photo?", color = Color.White, fontSize = 28.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(CircleShape).background(Color(0x99000000))
                        .padding(horizontal = 22.dp, vertical = 8.dp))
            }
        }
    }

    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Stop the photo frame?") },
        text = { Text("For the family member who set it up: this tablet stops showing the family's photos and forgets them. " +
            "It can be set up again with a new code from a phone.") },
        confirmButton = { Button(onClick = { leaving = false }) { Text("Keep showing photos") } },
        dismissButton = { TextButton(onClick = { leaving = false; Frames.leave(context); onLeave() }) { Text("Stop", color = HeartRed) } },
    )
    if (removed) LaunchedEffect(Unit) { view.keepScreenOn = false }
}

/** One photo: a soft fill behind, the whole photo on top (portraits aren't cropped), slowly zooming and drifting. */
@Composable
private fun FrameSlide(p: FrameLogic.Photo, i: Int) {
    val context = LocalContext.current
    val file by produceState<File?>(null, p.id) {
        value = withContext(Dispatchers.IO) { runCatching { Frames.photo(context, p.id) }.getOrNull() }
    }
    val t = remember(p.id) { Animatable(0f) }
    LaunchedEffect(p.id) { t.animateTo(1f, tween((SECONDS + 3) * 1000, easing = LinearEasing)) }
    val dir = if (i % 2 == 0) 1f else -1f
    Box(Modifier.fillMaxSize()) {
        file?.let {
            AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.28f })
            AsyncImage(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer {
                val z = 1f + 0.06f * t.value
                scaleX = z; scaleY = z; translationX = dir * 24f * t.value; translationY = -dir * 14f * t.value
            })
        }
    }
}

/** The town and the date, big and quiet; a memory says how long ago; a small heart once it was loved. */
@Composable
private fun Caption(p: FrameLogic.Photo, loved: Boolean, modifier: Modifier) {
    val date = if (p.taken > 0) DateFormat.getDateInstance(DateFormat.LONG).format(Date(p.taken)) else ""
    Column(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
        .padding(horizontal = 36.dp, vertical = 28.dp)) {
        if (p.memory && p.taken > 0) {
            val years = Calendar.getInstance().get(Calendar.YEAR) - Calendar.getInstance().apply { timeInMillis = p.taken }.get(Calendar.YEAR)
            if (years >= 1) Text(if (years == 1) "A year ago" else "$years years ago", color = Color(0xFFFFD54F), fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold)
        }
        Text(FrameLogic.caption(p.city, date) + if (loved) "  ♥" else "", color = Color.White, fontSize = 30.sp,
            fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun NightClock(minute: Int) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(FrameLogic.hhmm(minute), color = Color(0xFF2A2F36), fontSize = 64.sp, fontWeight = FontWeight.Light)
    }
}

@Composable
private fun Message(title: String, sub: String, action: Pair<String, () -> Unit>? = null) {
    Column(Modifier.fillMaxSize().padding(48.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (sub.isNotBlank()) Text(sub, color = Color(0xFFB8C2CC), fontSize = 22.sp, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge)
        action?.let { (label, go) -> TextButton(onClick = go) { Text(label, color = Color(0xFFB8C2CC), fontSize = 18.sp) } }
    }
}
