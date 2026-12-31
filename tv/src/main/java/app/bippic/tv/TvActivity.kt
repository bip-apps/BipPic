package app.bippic.tv

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.Crossfade
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

// ---------------------------------------------------------------- look
// Designed for a sofa 3 m away: big type, one clear focus, the photos as the background.

private val Ground = Color(0xFF070B12)
private val Card = Color(0xFF121A23)
private val TextC = Color(0xFFE8EDF3)
private val Soft = Color(0xFFDDE5EC)
private val Muted = Color(0xFF9AA7B5)
private val Blue = Color(0xFF8AB4FF)
private val Amber = Color(0xFFF2B35B)

private fun manrope(w: Int) = Font(R.font.manrope, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private fun inter(w: Int) = Font(R.font.inter, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private val Display = FontFamily(manrope(600), manrope(700), manrope(800))
private val Body = FontFamily(inter(400), inter(500), inter(600))
private val TvType = Typography(
    displayLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight.ExtraBold, fontSize = 46.sp, lineHeight = 52.sp, letterSpacing = (-1).sp),
    displayMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.ExtraBold, fontSize = 40.sp, letterSpacing = (-0.8).sp),
    displaySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 32.sp, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 28.sp),
    titleLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 21.sp),
    bodyLarge = TextStyle(fontFamily = Body, fontSize = 18.sp, lineHeight = 26.sp),
    labelLarge = TextStyle(fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = 16.sp),
    labelMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, letterSpacing = 2.sp),
)


// ---------------------------------------------------------------- activity

class TvActivity : ComponentActivity() {
    /**
     * The server's install helper links the TV directly (adb on the home network): no QR code.
     * Only a well-formed token is accepted; the admin can unlink the TV from a phone at any time.
     */
    private fun takeLink(intent: android.content.Intent?) {
        val token = intent?.getStringExtra("link_token") ?: return
        if (!Regex("^[A-Za-z0-9_-]{32,64}$").matches(token)) return
        val store = TvStore(this)
        store.token = token
        store.frame = false                      // the install helper links a family TV, never a frame
        intent.getStringExtra("tv_name")?.takeIf { it.isNotBlank() }?.let { store.name = it.take(40) }
        intent.removeExtra("link_token")
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HomePin.init(this) // the pinned certificate of a "Home Wi-Fi only" server, before any call
        takeLink(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = Ground, onBackground = TextC, surface = Ground, onSurface = TextC,
                primary = Blue, onPrimary = Ground, secondary = Amber, onSecondary = Ground,
                surfaceVariant = Card, onSurfaceVariant = Muted,
            ), typography = TvType) {
                Box(Modifier.fillMaxSize().background(Ground)) { TvRoot() }
            }
        }
    }
}

private sealed interface Screen {
    data object Link : Screen
    data object Home : Screen
    data class Collection(val section: Section) : Screen {
        /** Where the remote was in its grid, while one of its photos is open. */
        val memory = CollectionMemory()
    }
    /** [title]: what is playing, for "Continue". [ordered]: resumed as it was (no new shuffle). */
    data class Viewer(val photos: List<Photo>, val index: Int, val slideshow: Boolean, val from: String? = null,
                      val title: String? = null, val ordered: Boolean = false) : Screen
    data object Settings : Screen
    /** Linked as a photo frame ("Grandparents mode"): only the frame, nothing else (TvFrame.kt). */
    data object Frame : Screen
}

@Composable
private fun TvRoot() {
    val context = LocalContext.current
    val store = remember { TvStore(context) }
    var stack by remember { mutableStateOf(listOf<Screen>(when {
        store.token == null -> Screen.Link
        store.frame -> Screen.Frame
        else -> Screen.Home
    })) }
    val pop: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
    val open: Opener = { list, i, show, title -> if (list.isNotEmpty()) stack = stack + Screen.Viewer(list, i, show, title = title) }
    val home = remember { HomeMemory() }
    BackHandler(enabled = stack.size > 1, onBack = pop)

    // "Show on TV" from a phone: opens what was sent, whatever screen is showing, and says who sent it.
    LaunchedEffect(store.token) {
        val token = store.token ?: return@LaunchedEffect
        if (store.frame) return@LaunchedEffect           // a photo frame: no "Show on TV"
        val api = TvApi(context, store.server, token)
        while (true) {
            delay(3000)
            val c = runCatching { withContext(Dispatchers.IO) { api.cast() } }.getOrNull() ?: continue
            val known = withContext(Dispatchers.IO) { api.cachedFeed().orEmpty().flatMap { it.photos }.associateBy { it.id } }
            val photos = c.ids.map { known[it] ?: Photo(it, 0, false, null) }
            TvBip.next = "cast" to c.from
            stack = stack.filter { it !is Screen.Viewer } + Screen.Viewer(photos, 0, c.slideshow || c.ids.size > 1, from = c.from)
        }
    }

    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
    when (val s = stack.last()) {
        Screen.Link -> {
            // Only a build without a built-in server ("open" flavor) starts with no address: ask once.
            var server by remember { mutableStateOf(store.server) }
            if (server.isBlank()) ServerScreen { store.server = it; server = it }
            else LinkScreen(store) { token, frame ->
                store.token = token; store.frame = frame
                stack = listOf(if (frame) Screen.Frame else Screen.Home)
            }
        }
        Screen.Home -> HomeScreen(store, home, onOpen = open, onCollection = { stack = stack + Screen.Collection(it) },
            onResume = { e -> stack = stack + Screen.Viewer(e.photos, e.index, e.slideshow, title = e.title, ordered = true) },
            onUnlinked = { store.token = null; stack = listOf(Screen.Link) }, onSettings = { stack = stack + Screen.Settings })
        Screen.Settings -> SettingsScreen()
        Screen.Frame -> FrameMode(store) { store.token = null; store.frame = false; stack = listOf(Screen.Link) }
        is Screen.Collection -> CollectionScreen(store, s.section, s.memory, onOpen = open)
        is Screen.Viewer -> ViewerScreen(store, s, onBack = pop)
    }
    // Bip pops in at the corner for a few seconds when he has news, then leaves.
    if (stack.last() != Screen.Frame) TvBipCorner(androidx.compose.ui.Modifier.align(Alignment.BottomEnd).padding(end = 36.dp, bottom = 28.dp))
    }
}

// ---------------------------------------------------------------- link (once, when installing)

@Composable
private fun LinkScreen(store: TvStore, onLinked: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    var code by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val api = TvApi(context, store.server, null)
        while (true) {
            val start = runCatching { withContext(Dispatchers.IO) { api.pairStart("TV · ${Build.MODEL}") } }
                .onFailure { error = "Can't reach the family server (${it.message}). Retrying…" }.getOrNull()
            if (start == null) { delay(5000); continue }
            error = null
            code = start.getString("code")
            val secret = start.getString("secret")
            val until = System.currentTimeMillis() + 14 * 60_000
            while (System.currentTimeMillis() < until) {
                delay(2500)
                val st = runCatching { withContext(Dispatchers.IO) { api.pairStatus(code!!, secret) } }.getOrNull() ?: continue
                if (st.optString("status") == "linked") {
                    store.name = st.optString("name", "TV")
                    // "kind": "frame": a phone linked this TV as a photo frame (Family > Photo frames).
                    onLinked(st.getString("token"), st.optString("kind") == "frame")
                    return@LaunchedEffect
                }
            }
        }
    }
    Row(Modifier.fillMaxSize().padding(72.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(64.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text("Family photos on this TV", style = MaterialTheme.typography.displayMedium, color = TextC)
            Step("1", "On a phone with BipPic, open Settings")
            Step("2", "Tap \"Link a TV\"")
            Step("3", "Scan this code. That's all, once.")
            Text("The TV shows the family's photos, except what each person chooses to keep off it.",
                style = MaterialTheme.typography.bodyLarge, color = Muted)
            Text("A photo frame for grandparents? On the phone: Family > Photo frames > Add a photo frame > A TV, then scan this code.",
                style = MaterialTheme.typography.bodyLarge, color = Muted)
            error?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Amber) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val c = code
            if (c != null) {
                val qr = remember(c) { qr("bippic-tv://link?server=${store.server}&code=$c", 560) }
                Box(Modifier.size(300.dp).clip(RoundedCornerShape(21.dp)).background(Color.White).padding(18.dp)) {
                    Image(qr.asImageBitmap(), "Link code", Modifier.fillMaxSize())
                }
                Text(c.chunked(4).joinToString(" "), style = MaterialTheme.typography.headlineMedium, color = TextC)
            } else Text("Preparing a code…", style = MaterialTheme.typography.bodyLarge, color = Muted)
        }
    }
}

/** First launch of a build without a built-in server: type the family server's address once. */
@Composable
private fun ServerScreen(onSaved: (String) -> Unit) {
    var address by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun check() {
        if (busy || !address.contains(".")) return
        // "Home Wi-Fi only" server: the address comes with its certificate's fingerprint (…#fp=<sha256>).
        val typed = HomePin.parseTyped(address)
        if (typed == null) { error = "The fingerprint after #fp= must be 64 letters and digits (0-9, a-f)."; return }
        val (url, fingerprint) = typed
        busy = true; error = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                // Pinned first, so this check already trusts only that certificate; undone if no server answers.
                if (fingerprint != null) HomePin.set(HomePin.hostOf(url), fingerprint)
                runCatching {
                    TvApi.client.newCall(okhttp3.Request.Builder().url("$url/api/server/ping").build()).execute().use { it.isSuccessful }
                }.getOrDefault(false).also { if (!it && fingerprint != null) HomePin.forget() }
            }
            busy = false
            if (ok) onSaved(url) else error = "No server answers at $url" +
                (if (fingerprint != null) " with that certificate" else "") + ". Check the address."
        }
    }
    Column(Modifier.fillMaxSize().padding(72.dp), verticalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterVertically)) {
        Text("Family photos on this TV", style = MaterialTheme.typography.displayMedium, color = TextC)
        app.bipconnect.NearbyHomes(enabled = !busy)
        Text("Type your family server's address. Your family's admin can find it in BipPic, under Settings.",
            style = MaterialTheme.typography.bodyLarge, color = Muted)
        Text("Home Wi-Fi only server (no domain): type it with its certificate's fingerprint, as the installer shows it, " +
            "e.g. 192.168.1.20:8443#fp=… (this TV then trusts only that certificate).",
            style = MaterialTheme.typography.bodyLarge, color = Muted)
        androidx.compose.material3.OutlinedTextField(address, { address = it.trim() }, singleLine = true,
            label = { Text("Server address") }, placeholder = { Text("photos.example.org") },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri, imeAction = androidx.compose.ui.text.input.ImeAction.Go),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { check() }),
            textStyle = MaterialTheme.typography.titleLarge.copy(color = TextC),
            modifier = Modifier.fillMaxWidth(0.6f).focusRequester(focus))
        androidx.compose.material3.Button(onClick = { check() }, enabled = !busy && address.contains(".")) {
            Text(if (busy) "Checking…" else "Continue", style = MaterialTheme.typography.titleLarge)
        }
        error?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Amber) }
    }
}

@Composable
private fun Step(n: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Blue), contentAlignment = Alignment.Center) {
            Text(n, style = MaterialTheme.typography.titleLarge, color = Ground)
        }
        Text(text, style = MaterialTheme.typography.titleLarge, color = TextC, modifier = Modifier.padding(start = 18.dp))
    }
}

private fun qr(text: String, px: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px)
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565)
    for (x in 0 until px) for (y in 0 until px) bmp.setPixel(x, y, if (m[x, y]) AColor.BLACK else AColor.WHITE)
    return bmp
}

// ---------------------------------------------------------------- building blocks

/**
 * A remote-friendly tile: when the remote is on it, it grows, lifts and gets a thick bright ring
 * with a dark gap (a white outline vanished on bright photos: owner, 2026-11-30), so it is obvious
 * from the sofa where you are. Same ring as BipPlay on the TV. OK opens it.
 */
private val FocusRing = Color(0xFFFFD54F)

@Composable
private fun Focusable(onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(13.dp),
                      grow: Float = 1.12f, onFocus: () -> Unit = {}, content: @Composable (Boolean) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) grow else 1f, tween(160), label = "focus")
    Box(modifier
        .zIndex(if (focused) 1f else 0f)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .shadow(if (focused) 24.dp else 0.dp, shape)
        .background(Ground, shape)
        .border(4.dp, if (focused) FocusRing else Color.Transparent, shape)
        .padding(4.dp)
        .clip(shape)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
        .clickable(onClick = onClick)) { content(focused) }
}

@Composable
private fun Pill(text: String, modifier: Modifier = Modifier, primary: Boolean = false, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    Focusable(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(50), grow = 1.06f, onFocus = onFocus) { focused ->
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = if (focused || primary) Ground else TextC,
            modifier = Modifier.background(if (focused || primary) Blue else Card)
                .padding(horizontal = 26.dp, vertical = 12.dp))
    }
}

/** A photo from the family server; fades in when it arrives. */
@Composable
private fun Picture(api: TvApi, ph: Photo, modifier: Modifier, large: Boolean = false, placeholder: Color = Card) {
    val file by produceState<File?>(null, ph.id, large) {
        value = withContext(Dispatchers.IO) { if (large) api.preview(ph.id) ?: api.thumb(ph.id) else api.thumb(ph.id) }
    }
    val alpha by animateFloatAsState(if (file != null) 1f else 0f, tween(450), label = "fade")
    Box(modifier.background(placeholder)) {
        file?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }) }
    }
}

@Composable
private fun PlayBadge(modifier: Modifier) {
    Box(modifier.size(40.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
        Text("▶", color = Color.White, fontSize = 18.sp)
    }
}

/** The whole screen behind the menus: the photo under the remote, softly darkened so text stays readable. */
@Composable
private fun Backdrop(api: TvApi, photo: Photo?) {
    var shown by remember { mutableStateOf(photo) }
    LaunchedEffect(photo) { delay(350); shown = photo }       // moving fast along a row doesn't load every photo
    Box(Modifier.fillMaxSize().background(Ground)) {
        Crossfade(targetState = shown, animationSpec = tween(900), label = "backdrop") { p ->
            if (p != null) Picture(api, p, Modifier.fillMaxSize(), large = true, placeholder = Color.Transparent)
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
            0f to Ground.copy(alpha = 0.96f), 0.5f to Ground.copy(alpha = 0.6f), 1f to Ground.copy(alpha = 0.2f))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Ground.copy(alpha = 0.35f), 0.4f to Color.Transparent, 0.62f to Ground.copy(alpha = 0.7f), 1f to Ground)))
    }
}

@Composable
private fun Clock(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val time by produceState(android.text.format.DateFormat.getTimeFormat(context).format(Date())) {
        while (true) { value = android.text.format.DateFormat.getTimeFormat(context).format(Date()); delay(10_000) }
    }
    Text(time, style = MaterialTheme.typography.titleLarge, color = TextC, modifier = modifier)
}

private fun dateOf(ms: Long): String = if (ms > 0) DateFormat.getDateInstance(DateFormat.LONG).format(Date(ms)) else ""
private fun count(n: Int) = if (n == 1) "1 photo" else "$n photos"
private fun yearOf(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.YEAR)
private fun yearsAgo(ms: Long): String {
    val y = Calendar.getInstance().get(Calendar.YEAR) - yearOf(ms)
    return if (y <= 1) "A year ago, around today" else "$y years ago, around today"
}
private fun detailsOf(p: Photo): String =
    listOfNotNull(if (p.city != null) dateOf(p.taken).ifBlank { null } else null, p.by?.let { "by $it" }, if (p.isVideo) "Video" else null)
        .joinToString("  ·  ")
/** What Bip says when this collection's slideshow starts. */
private fun bipFor(s: Section): Pair<String, String?> = when (s.kind) {
    "memory" -> "onthisday" to yearsAgo(s.photos.first().taken)
    "place" -> "place" to s.title
    "trip" -> "trip" to s.title
    else -> "slideshow" to s.title
}

private fun cover(s: Section) = s.photos.firstOrNull { !it.isVideo } ?: s.photos.first()

/** What the big text at the top describes: the thing under the remote. */
private data class Spot(val label: String, val title: String, val sub: String, val photo: Photo?)

private fun spotOf(label: String, p: Photo) = Spot(label.uppercase(), p.city ?: dateOf(p.taken).ifBlank { label }, detailsOf(p), p)
private fun spotOf(s: Section) = when (s.kind) {
    "trip" -> Spot("TRIP", s.title.substringBefore(" · "), s.title.substringAfter(" · ", "") + "  ·  " + count(s.photos.size), cover(s))
    "year" -> Spot("YEAR", s.title, "The best of ${s.title}  ·  " + count(s.photos.size), cover(s))
    "person" -> Spot("PEOPLE", s.title, count(s.photos.size) + "  ·  Press OK to see them all", cover(s))
    else -> Spot(s.title.uppercase(), s.title, count(s.photos.size), cover(s))
}

@Composable
private fun RowTitle(title: String, sub: String, active: Boolean = false) {
    // The row the remote is in: bright title and a small yellow mark (the colour of the focus ring).
    Row(Modifier.padding(start = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(20.dp).clip(RoundedCornerShape(2.dp)).background(if (active) FocusRing else Color.Transparent))
        Text(title, style = MaterialTheme.typography.titleLarge, color = if (active) TextC else Soft.copy(alpha = 0.72f),
            modifier = Modifier.padding(start = 10.dp))
        Text(sub, style = MaterialTheme.typography.labelLarge, color = if (active) Soft else Muted, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 13.dp))
    }
}

// ---------------------------------------------------------------- home

/**
 * Where the remote was on the home screen (owner, 2026-11-30): kept by [TvRoot] while a slideshow, a
 * photo or a collection is open, so coming back lands on the same tile, rows scrolled as they were.
 * Plain fields, not Compose state: remembering a move redraws nothing.
 */
private class HomeMemory {
    val column = LazyListState()
    private val rows = HashMap<String, LazyListState>()
    fun row(key: String): LazyListState = rows.getOrPut(key) { LazyListState() }
    var focusRow: String? = null
    var focusIndex = 0
    val restore = FocusRequester()
    var sections: List<Section>? = null
    var shuffle: List<Photo> = emptyList()
    var fetchedAt = 0L
    fun seen(row: String, i: Int) { focusRow = row; focusIndex = i }
}

/** The same for a collection's grid, kept with that collection while one of its photos is open. */
private class CollectionMemory {
    val grid = LazyGridState()
    var focus = -1
    val restore = FocusRequester()
}

/** Marks the tile the remote was on when leaving home, so focus can come back to it. */
private fun Modifier.comeBack(mem: HomeMemory, row: String, i: Int): Modifier =
    if (mem.focusRow == row && mem.focusIndex == i) focusRequester(mem.restore) else this

/** Opens photos: the list, where to start, as a slideshow or not, and its name (for "Continue"). */
private typealias Opener = (List<Photo>, Int, Boolean, String?) -> Unit

@Composable
private fun HomeScreen(store: TvStore, mem: HomeMemory, onOpen: Opener, onCollection: (Section) -> Unit,
                       onResume: (TvContinue.Entry) -> Unit, onUnlinked: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val api = remember { TvApi(context, store.server, store.token) }
    var error by remember { mutableStateOf<String?>(null) }
    val sections by produceState(mem.sections) {
        if (value == null) value = withContext(Dispatchers.IO) { api.cachedFeed() }.also { mem.sections = it }   // last time's photos, at once
        while (true) {
            // Coming back from a slideshow doesn't reload: the family's new photos come every 15 minutes.
            val wait = mem.fetchedAt + 15 * 60_000 - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            mem.fetchedAt = System.currentTimeMillis()
            runCatching { withContext(Dispatchers.IO) { api.feed() } }
                .onSuccess { value = it; mem.sections = it; error = null }
                .onFailure { if (it is NotLinked) onUnlinked() else if (value == null) error = "Can't reach the family server. Retrying…" }
        }
    }
    val shuffle by produceState(mem.shuffle) {
        if (value.isEmpty()) value = runCatching { withContext(Dispatchers.IO) { api.screensaver() } }.getOrDefault(emptyList()).also { mem.shuffle = it }
    }
    // The last slideshow or collection watched here (read again each time home shows).
    val resume = remember { TvContinue(context).get() }
    val list = sections.orEmpty()
    val memory = list.firstOrNull { it.kind == "memory" }
    val recent = list.firstOrNull { it.kind == "row" }
    val favorites = list.firstOrNull { it.kind == "favorites" }
    val week = list.firstOrNull { it.kind == "week" }        // the weekly digest's best photos (family server)
    LaunchedEffect(recent?.photos?.firstOrNull()?.id) {
        val r = recent ?: return@LaunchedEffect
        delay(1_500)
        TvBip.home(context, r.photos, memory?.photos, memory?.photos?.firstOrNull()?.let { yearsAgo(it.taken) })
    }
    val people = list.filter { it.kind == "person" }
    val trips = list.filter { it.kind == "trip" }
    val years = list.filter { it.kind == "year" }
    val places = list.filter { it.kind == "place" }
    val hero = memory ?: recent

    val heroSpot = when {
        memory != null -> Spot("ON THIS DAY", yearsAgo(memory.photos.first().taken),
            "${count(memory.photos.size)} from this week in past years. Press OK to play them.", null)
        recent != null -> Spot("FAMILY PHOTOS", "Your family's photos",
            "The newest first, then trips and years. Press OK to play a slideshow.", null)
        else -> Spot("FAMILY PHOTOS", "BipPic", "", null)
    }
    var spot by remember { mutableStateOf<Spot?>(null) }
    val shown = spot ?: heroSpot
    // On the buttons, the background slowly cycles through the featured photos.
    var cycle by remember { mutableIntStateOf(0) }
    LaunchedEffect(spot == null, hero) { if (spot == null) while (true) { delay(8000); cycle++ } }
    val heroPhotos = hero?.photos?.filter { !it.isVideo }.orEmpty()
    val backdrop = shown.photo ?: heroPhotos.getOrNull(if (heroPhotos.isEmpty()) 0 else cycle % heroPhotos.size)

    // First time: the Play button. Coming back: the tile the remote was on (else Play).
    val play = remember { FocusRequester() }
    LaunchedEffect(hero != null) {
        if (hero == null) return@LaunchedEffect
        delay(200)
        val back = mem.focusRow != null && runCatching { mem.restore.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
        if (!back) runCatching { play.requestFocus() }
    }
    val top: (Int) -> Unit = { i -> spot = null; mem.seen("top", i) }

    Box(Modifier.fillMaxSize()) {
        Backdrop(api, backdrop)
        Column(Modifier.fillMaxSize()) {
            // A quiet top line: where you are, how the TV is connected, the time.
            Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 56.dp, top = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("BipPic", style = MaterialTheme.typography.titleLarge, color = TextC)
                Text(store.name, style = MaterialTheme.typography.labelLarge, color = Muted, modifier = Modifier.padding(start = 13.dp))
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (TvApi.direct) Blue else Amber))
                Text(if (TvApi.direct) "Home Wi-Fi" else "Internet", style = MaterialTheme.typography.labelLarge, color = Muted,
                    modifier = Modifier.padding(start = 8.dp, end = 21.dp))
                Clock()
            }
            // The spotlight: what is under the remote, big.
            Column(Modifier.fillMaxWidth(0.62f).height(212.dp).padding(start = 56.dp, top = 21.dp)) {
                Text(shown.label, style = MaterialTheme.typography.labelMedium, color = Amber, maxLines = 1)
                Text(shown.title, style = MaterialTheme.typography.displayLarge, color = TextC, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp))
                Text(shown.sub, style = MaterialTheme.typography.bodyLarge, color = Soft, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 5.dp))
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    Pill("▶  Play", Modifier.focusRequester(play).comeBack(mem, "top", 0), primary = true, onFocus = { top(0) }) {
                        hero?.let {
                            if (it.kind == "memory") TvBip.next = "onthisday" to yearsAgo(it.photos.first().taken)
                            onOpen(it.photos, 0, true, if (it.kind == "memory") "On this day" else "Recent")
                        }
                    }
                    if (shuffle.isNotEmpty()) Pill("Shuffle everything", Modifier.comeBack(mem, "top", 1), onFocus = { top(1) }) {
                        onOpen(shuffle.shuffled(), 0, true, "Shuffle everything")
                    }
                    Pill("⚙  Settings", Modifier.comeBack(mem, "top", 2), onFocus = { top(2) }, onClick = onSettings)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = mem.column, contentPadding = PaddingValues(top = 21.dp, bottom = 55.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)) {
                error?.let { item(key = "error") { Text(it, style = MaterialTheme.typography.bodyLarge, color = Amber, modifier = Modifier.padding(start = 56.dp)) } }
                if (sections == null && error == null) item(key = "loading") { LoadingRow() }
                if (sections != null && list.isEmpty()) item(key = "empty") {
                    Text("No photos on the TV yet. They appear once family members have BipPic on their phones.",
                        style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.padding(start = 56.dp))
                }
                // Continue: near the top, when something was being watched.
                resume?.let { e -> item(key = "continue") {
                    ContinueRow(api, e, mem, onFocus = {
                        spot = Spot("CONTINUE", e.title, "Photo ${e.index + 1} of ${e.photos.size}. Press OK to pick up where you stopped.",
                            e.photos[e.index])
                    }, onResume = { onResume(e) })
                } }
                memory?.let { m -> item(key = "memory") {
                    PhotoRow(api, "On this day", "memory", m, mem, onFocus = { spot = spotOf("On this day", it) }, onOpen = onOpen, onMore = { onCollection(m) })
                } }
                recent?.let { r -> item(key = "recent") {
                    PhotoRow(api, "Recent", "recent", r, mem, onFocus = { spot = spotOf("Recent", it) }, onOpen = onOpen, onMore = { onCollection(r) })
                } }
                week?.let { w -> item(key = "week") {
                    PhotoRow(api, "This week", "week", w, mem, onFocus = { spot = spotOf("This week", it) }, onOpen = onOpen, onMore = { onCollection(w) })
                } }
                favorites?.let { f -> item(key = "favorites") {
                    PhotoRow(api, "Favorites", "favorites", f, mem, onFocus = { spot = spotOf("Favorites", it) }, onOpen = onOpen, onMore = { onCollection(f) })
                } }
                if (people.isNotEmpty()) item(key = "people") {
                    PeopleRow(api, people, mem, onFocus = { spot = spotOf(it) }, onOpen = onCollection)
                }
                if (trips.isNotEmpty()) item(key = "trips") {
                    CardRow(api, "Trips", if (trips.size == 1) "1 trip" else "${trips.size} trips", "trips", trips, mem, years = false,
                        onFocus = { spot = spotOf(it) }, onOpen = onCollection)
                }
                if (places.isNotEmpty()) item(key = "places") {
                    PlaceRow(api, places, mem, onFocus = { spot = spotOf(it) }, onOpen = onCollection)
                }
                if (years.isNotEmpty()) item(key = "years") {
                    CardRow(api, "Years", "${years.last().title} to ${years.first().title}", "years", years, mem, years = true,
                        onFocus = { spot = spotOf(it) }, onOpen = onCollection)
                }
            }
        }
    }
}

@Composable
private fun LoadingRow() {
    val pulse by rememberInfiniteTransition(label = "loading").animateFloat(0.35f, 0.8f,
        infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse")
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        RowTitle("Loading the family's photos…", "")
        Row(Modifier.padding(start = 56.dp, top = 13.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(5) { Box(Modifier.width(200.dp).aspectRatio(1.6f).clip(RoundedCornerShape(13.dp)).background(Card.copy(alpha = pulse))) }
        }
    }
}

/**
 * A home row: its title stands out while the remote is inside it (only this row redraws when that
 * changes), and its scroll position is kept in [mem] across slideshows.
 */
@Composable
private fun HomeRow(title: String, sub: String, key: String, mem: HomeMemory, content: @Composable (LazyListState) -> Unit) {
    var active by remember { mutableStateOf(false) }
    Column(Modifier.onFocusChanged { active = it.hasFocus }) {
        RowTitle(title, sub, active)
        content(mem.row(key))
    }
}

/** "Continue": the last slideshow or collection, from the photo where it stopped. */
@Composable
private fun ContinueRow(api: TvApi, e: TvContinue.Entry, mem: HomeMemory, onFocus: () -> Unit, onResume: () -> Unit) {
    val ph = e.photos[e.index]
    HomeRow("Continue", e.title, "continue", mem) { state ->
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp)) {
            item(key = "continue") {
                Focusable(onClick = onResume, modifier = Modifier.comeBack(mem, "continue", 0),
                    onFocus = { mem.seen("continue", 0); onFocus() }) { _ ->
                    Box(Modifier.width(360.dp).aspectRatio(2f).background(Card)) {
                        Picture(api, ph, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.3f to Color.Transparent, 1f to Color(0xE0000000))))
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(13.dp)) {
                            Text("▶  " + e.title, style = MaterialTheme.typography.titleLarge, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text((if (e.slideshow) "Slideshow" else "Photos") + "  ·  ${e.index + 1} of ${e.photos.size}",
                                style = MaterialTheme.typography.labelLarge, color = Soft, maxLines = 1)
                            // How far it got, as a thin line.
                            Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33FFFFFF))) {
                                Box(Modifier.fillMaxWidth((e.index + 1f) / e.photos.size).fillMaxHeight().background(FocusRing))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A row of photos; the last tile opens all of them. */
@Composable
private fun PhotoRow(api: TvApi, title: String, key: String, section: Section, mem: HomeMemory, onFocus: (Photo) -> Unit,
                     onOpen: Opener, onMore: () -> Unit) {
    val shown = section.photos.take(40)
    HomeRow(title, count(section.photos.size), key, mem) { state ->
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            itemsIndexed(shown, key = { i, p -> "$i:${p.id}" }) { i, p ->
                Focusable(onClick = { onOpen(section.photos, i, false, title) }, modifier = Modifier.comeBack(mem, key, i),
                    onFocus = { mem.seen(key, i); onFocus(p) }) { _ ->
                    Box(Modifier.width(200.dp).aspectRatio(1.6f)) {
                        Picture(api, p, Modifier.fillMaxSize())
                        if (p.isVideo) PlayBadge(Modifier.align(Alignment.Center))
                    }
                }
            }
            if (section.photos.size > shown.size) item(key = "more") {
                Focusable(onClick = onMore, modifier = Modifier.comeBack(mem, key, shown.size), onFocus = { mem.seen(key, shown.size) }) { focused ->
                    Box(Modifier.width(200.dp).aspectRatio(1.6f).background(if (focused) Color.White else Color(0x22FFFFFF)),
                        contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("See all", style = MaterialTheme.typography.titleLarge, color = if (focused) Ground else TextC)
                            Text(count(section.photos.size), style = MaterialTheme.typography.labelLarge, color = if (focused) Ground else Muted)
                        }
                    }
                }
            }
        }
    }
}

/** People: the family's named faces (from Immich), round; OK opens that person's photos. */
@Composable
private fun PeopleRow(api: TvApi, people: List<Section>, mem: HomeMemory, onFocus: (Section) -> Unit, onOpen: (Section) -> Unit) {
    HomeRow("People", if (people.size == 1) "1 person" else "${people.size} people", "people", mem) { state ->
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
            items(people.size, key = { "$it:person" + (people[it].person ?: people[it].title) }) { idx -> val s = people[idx]
                var focused by remember { mutableStateOf(false) }
                Column(Modifier.width(150.dp).onFocusChanged { focused = it.hasFocus }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Focusable(onClick = { onOpen(s) }, modifier = Modifier.comeBack(mem, "people", idx), shape = CircleShape,
                        onFocus = { mem.seen("people", idx); onFocus(s) }) { _ ->
                        Face(api, s, Modifier.size(134.dp))
                    }
                    Text(s.title, style = MaterialTheme.typography.titleLarge, color = if (focused) TextC else Soft,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
    }
}

/** A person's face from the family server; their newest photo until it arrives (or if there is none). */
@Composable
private fun Face(api: TvApi, s: Section, modifier: Modifier) {
    val file by produceState<File?>(null, s.person) { value = s.person?.let { id -> withContext(Dispatchers.IO) { api.face(id) } } }
    Box(modifier.clip(CircleShape).background(Card)) {
        val f = file
        if (f != null) AsyncImage(f, s.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Picture(api, cover(s), Modifier.fillMaxSize())
    }
}

/** Trips and years: cards with a cover photo and a title; OK opens the collection. */
@Composable
private fun CardRow(api: TvApi, title: String, sub: String, key: String, sections: List<Section>, mem: HomeMemory, years: Boolean,
                    onFocus: (Section) -> Unit, onOpen: (Section) -> Unit) {
    HomeRow(title, sub, key, mem) { state ->
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(sections.size, key = { "$it:" + sections[it].kind + sections[it].title }) { idx -> val s = sections[idx]
                Focusable(onClick = { onOpen(s) }, modifier = Modifier.comeBack(mem, key, idx), onFocus = { mem.seen(key, idx); onFocus(s) }) { _ ->
                    Box(Modifier.width(if (years) 170.dp else 250.dp).aspectRatio(if (years) 1.15f else 1.6f)) {
                        Picture(api, cover(s), Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xD9000000))))
                        if (years) Text(s.title, style = MaterialTheme.typography.displaySmall, color = Color.White,
                            modifier = Modifier.align(Alignment.BottomStart).padding(13.dp))
                        else Column(Modifier.align(Alignment.BottomStart).padding(13.dp)) {
                            Text(s.title.substringBefore(" · "), style = MaterialTheme.typography.titleLarge, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(s.title.substringAfter(" · ", ""), style = MaterialTheme.typography.labelLarge, color = Soft, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- a trip, a year, all recent photos

@Composable
private fun CollectionScreen(store: TvStore, section: Section, mem: CollectionMemory, onOpen: Opener) {
    val context = LocalContext.current
    val api = remember { TvApi(context, store.server, store.token) }
    var spot by remember { mutableStateOf<Photo?>(null) }
    val play = remember { FocusRequester() }
    // Back from a photo: the tile it was opened from. Else the Play button.
    LaunchedEffect(Unit) {
        delay(150)
        val back = mem.focus >= 0 && runCatching { mem.restore.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
        if (!back) runCatching { play.requestFocus() }
    }
    val label = when (section.kind) {
        "trip" -> "TRIP"; "year" -> "THE BEST OF THE YEAR"; "memory" -> "ON THIS DAY"; "place" -> "PLACE"
        "person" -> "PEOPLE"; "favorites" -> "FAVORITES"; "week" -> "THIS WEEK IN OUR FAMILY"; else -> "RECENT"
    }
    Box(Modifier.fillMaxSize()) {
        Backdrop(api, spot ?: cover(section))
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 56.dp, end = 56.dp, top = 34.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = Amber)
                    Text(section.title, style = MaterialTheme.typography.displayMedium, color = TextC, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(spot?.let { p -> listOf(p.city ?: "", dateOf(p.taken), p.by?.let { "by $it" } ?: "").filter { it.isNotBlank() }.joinToString("  ·  ") }
                        ?: count(section.photos.size), style = MaterialTheme.typography.bodyLarge, color = Soft, maxLines = 1)
                }
                section.place?.let { city ->
                    MapPicture(Modifier.padding(end = 21.dp).width(300.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(13.dp))) {
                        api.placeMap(city, 600, 338)
                    }
                }
                Pill("▶  Play", Modifier.focusRequester(play), primary = true, onFocus = { spot = null; mem.focus = -1 }) {
                    TvBip.next = bipFor(section); onOpen(section.photos, 0, true, section.title)
                }
                Spacer(Modifier.width(13.dp))
                Pill("Shuffle", onFocus = { spot = null; mem.focus = -1 }) {
                    TvBip.next = bipFor(section); onOpen(section.photos.shuffled(), 0, true, section.title)
                }
            }
            LazyVerticalGrid(GridCells.Fixed(5), Modifier.fillMaxWidth().weight(1f), state = mem.grid,
                contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 34.dp, bottom = 55.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(section.photos.size, key = { "$it:" + section.photos[it].id }) { i ->
                    val p = section.photos[i]
                    Focusable(onClick = { onOpen(section.photos, i, false, section.title) },
                        modifier = if (mem.focus == i) Modifier.focusRequester(mem.restore) else Modifier,
                        onFocus = { spot = p; mem.focus = i }) { _ ->
                        Box(Modifier.fillMaxWidth().aspectRatio(1.6f)) {
                            Picture(api, p, Modifier.fillMaxSize())
                            if (p.isVideo) PlayBadge(Modifier.align(Alignment.Center))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- viewer and slideshow

@Composable
private fun ViewerScreen(store: TvStore, s: Screen.Viewer, onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { if (s.slideshow) { delay(1_200); TvBip.slideshowStarts(context) } else TvBip.next = null }
    val api = remember { TvApi(context, store.server, store.token) }
    val settings = remember { TvSettings(context) }
    val slideMs = settings.seconds * 1000
    // A slideshow follows the TV's settings (shuffle, videos or not); browsing keeps the order.
    val photos = remember(s.photos) {
        if (!s.slideshow || s.from != null || s.ordered) s.photos
        else s.photos.filter { settings.videos || !it.isVideo }.ifEmpty { s.photos }.let { if (settings.shuffle) it.shuffled() else it }
    }
    var index by remember(photos) { mutableIntStateOf(s.index.coerceIn(0, (photos.size - 1).coerceAtLeast(0))) }
    var playing by remember(photos) { mutableStateOf(s.slideshow) }
    var videoPaused by remember { mutableStateOf(false) }
    var info by remember(photos) { mutableStateOf(settings.captions || !s.slideshow) }
    var forward by remember { mutableStateOf(true) }
    var strip by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf<String?>(null) }
    var from by remember(photos) { mutableStateOf(s.from) }
    val focus = remember { FocusRequester() }
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(photos) { runCatching { focus.requestFocus() } }
    // "Continue" on the home screen: what is playing (not a photo sent from a phone) and where it is.
    val resume = remember { TvContinue(context) }
    val keep = s.title != null && s.from == null && photos.isNotEmpty()
    LaunchedEffect(photos) { if (keep) withContext(Dispatchers.IO) { resume.start(s.title!!, photos, index, s.slideshow) } }
    LaunchedEffect(index) { if (keep) resume.at(index) }
    val cur = photos.getOrNull(index) ?: return

    // The next and previous photos load while this one is on screen: no black gap between them.
    LaunchedEffect(index) {
        withContext(Dispatchers.IO) {
            listOf(1, -1, 2).forEach { d -> photos.getOrNull((index + d + photos.size) % photos.size)?.takeIf { !it.isVideo }?.let { api.preview(it.id) } }
        }
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(index, playing) {
        progress.snapTo(0f)
        // Photos stay as long as the settings say; videos play to the end.
        if (playing && !cur.isVideo && photos.size > 1) {
            progress.animateTo(1f, tween(slideMs, easing = LinearEasing))
            forward = true
            index = (index + 1) % photos.size
            if (settings.captions) info = true
        }
    }
    LaunchedEffect(info, strip, index) { if (info && !strip) { delay(5000); info = false } }
    LaunchedEffect(flash) { if (flash != null) { delay(900); flash = null } }
    LaunchedEffect(from) { if (from != null) { delay(8000); from = null } }
    fun go(d: Int) { forward = d > 0; index = (index + d + photos.size) % photos.size; videoPaused = false; info = true }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionRight, Key.MediaFastForward, Key.MediaNext -> { go(1); true }
            Key.DirectionLeft, Key.MediaRewind, Key.MediaPrevious -> { go(-1); true }
            Key.DirectionDown -> { strip = true; info = true; true }
            Key.DirectionUp -> { if (strip) strip = false else info = !info; true }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause, Key.Spacebar -> {
                if (cur.isVideo) { videoPaused = !videoPaused; flash = if (videoPaused) "❚❚" else "▶" }
                else { playing = !playing; flash = if (playing) "▶" else "❚❚" }
                info = true; true
            }
            Key.Back -> { if (strip) { strip = false; info = false } else onBack(); true }
            else -> false
        }
    }) {
        if (cur.isVideo) VideoSlide(api, cur, paused = videoPaused, onEnd = { if (playing || photos.size > 1) index = (index + 1) % photos.size })
        else AnimatedContent(targetState = index, transitionSpec = { slideTransition(settings.transition, targetState, forward) },
            label = "photo") { i ->
            photos.getOrNull(i)?.let { Slide(api, it, i, moving = playing && styleOf(settings.transition, i) == "kenburns", slideMs) }
        }

        // Where it was taken: a small map, with the caption.
        AnimatedVisibility((info || strip) && settings.map && cur.geo, enter = fadeIn(tween(400)), exit = fadeOut(tween(600)),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = 56.dp)) {
            MapPicture(Modifier.width(320.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp))
                .border(2.dp, Color(0x55FFFFFF), RoundedCornerShape(16.dp))) { api.assetMap(cur.id, 640, 360) }
        }

        // Who sent it, when it came from a phone ("Show on TV").
        AnimatedVisibility(from != null, enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart).padding(start = 56.dp, top = 34.dp)) {
            Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0xB3000000)).padding(horizontal = 21.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(Blue))
                Text("Sent by ${from ?: ""}", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.padding(start = 13.dp))
            }
        }

        flash?.let {
            Box(Modifier.align(Alignment.Center).size(110.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Text(it, color = Color.White, fontSize = 40.sp)
            }
        }

        AnimatedVisibility(info || strip, enter = fadeIn(tween(250)), exit = fadeOut(tween(600)),
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color(0x99000000), 1f to Color(0xE6000000)))
                .padding(top = 89.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 56.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(cur.city?.let { c -> c + (cur.country?.let { ", $it" } ?: "") } ?: dateOf(cur.taken).ifBlank { "Family photo" },
                            style = MaterialTheme.typography.displaySmall, color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val d = detailsOf(cur)
                        if (d.isNotBlank()) Text(d, style = MaterialTheme.typography.bodyLarge, color = Soft)
                    }
                    Text("${index + 1} / ${photos.size}", style = MaterialTheme.typography.titleLarge, color = Soft)
                }
                if (strip) Filmstrip(api, photos, index)
                val okHint = if (cur.isVideo) (if (videoPaused) "OK play" else "OK pause") else (if (playing) "OK pause" else "OK slideshow")
                Text("◀ ▶  browse      $okHint      ${if (strip) "▲ hide photos" else "▼ all photos"}      BACK  return",
                    style = MaterialTheme.typography.labelLarge, color = Muted,
                    modifier = Modifier.padding(start = 56.dp, end = 56.dp, top = 13.dp, bottom = 28.dp))
            }
        }

        // No timer line along the bottom (owner, 2026-11-30): the photos alone, full screen.
    }
}

/** The photos around the current one, so you know where you are in a long trip. */
@Composable
private fun Filmstrip(api: TvApi, photos: List<Photo>, index: Int) {
    val state = rememberLazyListState()
    LaunchedEffect(index) { runCatching { state.animateScrollToItem((index - 3).coerceAtLeast(0)) } }
    LazyRow(state = state, userScrollEnabled = false, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(photos.size) { i ->
            val here = i == index
            Box(Modifier.width(if (here) 130.dp else 104.dp).aspectRatio(1.5f).clip(RoundedCornerShape(8.dp))
                .border(if (here) 3.dp else 0.dp, if (here) Color.White else Color.Transparent, RoundedCornerShape(8.dp))) {
                Picture(api, photos[i], Modifier.fillMaxSize())
                if (!here) Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            }
        }
    }
}

/** One photo full screen; while the slideshow plays it slowly zooms and drifts (Ken Burns). */
@Composable
private fun Slide(api: TvApi, ph: Photo, i: Int, moving: Boolean, slideMs: Int) {
    val file by produceState<File?>(null, ph.id) { value = withContext(Dispatchers.IO) { api.preview(ph.id) ?: api.thumb(ph.id) } }
    val t = remember(ph.id) { Animatable(0f) }
    LaunchedEffect(ph.id, moving) { if (moving) t.animateTo(1f, tween(slideMs + 2500, easing = LinearEasing)) }
    val dir = if (i % 2 == 0) 1f else -1f
    Box(Modifier.fillMaxSize()) {
        file?.let {
            // Soft fill behind, the full photo on top (portraits aren't cropped on a wide TV).
            AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.3f })
            AsyncImage(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer {
                val z = 1f + 0.07f * t.value
                scaleX = z; scaleY = z; translationX = dir * 30f * t.value; translationY = -dir * 16f * t.value
            })
        } ?: Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = Muted, modifier = Modifier.align(Alignment.Center))
    }
}

/** A video, streamed through the family server (which checks it may be shown). */
@Composable
private fun VideoSlide(api: TvApi, ph: Photo, paused: Boolean, onEnd: () -> Unit) {
    val context = LocalContext.current
    val player = remember(ph.id) {
        val source = OkHttpDataSource.Factory(TvApi.client).setDefaultRequestProperties(api.headers)
        ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(source)).build().apply {
            setMediaItem(MediaItem.fromUri(api.videoUrl(ph.id)))
            prepare(); playWhenReady = true
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == androidx.media3.common.Player.STATE_ENDED) onEnd() }
            })
        }
    }
    LaunchedEffect(player, paused) { player.playWhenReady = !paused }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = false } }, modifier = Modifier.fillMaxSize())
}


// ---------------------------------------------------------------- transitions, maps, places, settings

/** The style for photo [i]: "random" mixes the others, the same one for a given photo. */
private fun styleOf(transition: String, i: Int): String =
    if (transition != "random") transition else listOf("kenburns", "fade", "slide", "zoom")[Math.floorMod(i * 7 + 3, 4)]

private fun slideTransition(transition: String, i: Int, forward: Boolean): ContentTransform {
    val d = if (forward) 1 else -1
    return when (styleOf(transition, i)) {
        "slide" -> (slideInHorizontally(tween(900)) { it * d } + fadeIn(tween(900))) togetherWith
            (slideOutHorizontally(tween(900)) { -it * d } + fadeOut(tween(900)))
        "zoom" -> (scaleIn(tween(1000), initialScale = 1.18f) + fadeIn(tween(1000))) togetherWith
            (scaleOut(tween(1000), targetScale = 0.94f) + fadeOut(tween(800)))
        else -> fadeIn(tween(1100)) togetherWith fadeOut(tween(1100))
    }
}

/** A map image drawn by the family server; nothing at all when there is no map. */
@Composable
private fun MapPicture(modifier: Modifier, load: () -> File?) {
    val file by produceState<File?>(null, load) { value = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() } }
    val alpha by animateFloatAsState(if (file != null) 1f else 0f, tween(450), label = "map")
    file?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = modifier.graphicsLayer { this.alpha = alpha }) }
}

/** Places: the towns with the most photos, each as its map. */
@Composable
private fun PlaceRow(api: TvApi, places: List<Section>, mem: HomeMemory, onFocus: (Section) -> Unit, onOpen: (Section) -> Unit) {
    HomeRow("Places", if (places.size == 1) "1 place" else "${places.size} places", "places", mem) { state ->
        LazyRow(state = state, contentPadding = PaddingValues(horizontal = 56.dp, vertical = 18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            items(places.size, key = { "$it:place" + places[it].title }) { idx -> val s = places[idx]
                Focusable(onClick = { onOpen(s) }, modifier = Modifier.comeBack(mem, "places", idx),
                    onFocus = { mem.seen("places", idx); onFocus(s) }) { _ ->
                    Box(Modifier.width(250.dp).aspectRatio(1.6f).background(Card)) {
                        Picture(api, cover(s), Modifier.fillMaxSize())
                        s.place?.let { city -> MapPicture(Modifier.fillMaxSize()) { api.placeMap(city, 500, 312) } }
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xD9000000))))
                        Column(Modifier.align(Alignment.BottomStart).padding(13.dp)) {
                            Text(s.title.substringBefore(", "), style = MaterialTheme.typography.titleLarge, color = Color.White,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(count(s.photos.size), style = MaterialTheme.typography.labelLarge, color = Soft, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

private class SettingRow(val title: String, val value: String, val hint: String, val change: (Int) -> Unit)

/** This TV's settings: how slideshows and the screensaver look. OK or ◀ ▶ change a value. */
@Composable
private fun SettingsScreen() {
    val context = LocalContext.current
    val s = remember { TvSettings(context) }
    var version by remember { mutableIntStateOf(0) }     // redraws after a change
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(150); runCatching { first.requestFocus() } }

    fun <T> next(list: List<T>, cur: T, d: Int): T = list[Math.floorMod(list.indexOf(cur).coerceAtLeast(0) + d, list.size)]
    var forgetArmed by remember { mutableStateOf(false) }
    val rows = remember(version) { listOf(
        SettingRow("Transition", TvSettings.label(s.transition), "How one photo becomes the next") { d -> s.transition = next(TvSettings.TRANSITIONS, s.transition, d) },
        SettingRow("Time per photo", "${s.seconds} seconds", "Slideshows and the screensaver") { d -> s.seconds = next(TvSettings.SECONDS, s.seconds, d) },
        SettingRow("Order", if (s.shuffle) "Shuffle" else "In order", "For slideshows") { _ -> s.shuffle = !s.shuffle },
        SettingRow("Captions", if (s.captions) "On" else "Off", "Place, date and whose photo") { _ -> s.captions = !s.captions },
        SettingRow("Map", if (s.map) "On" else "Off", "A small map of where the photo was taken") { _ -> s.map = !s.map },
        SettingRow("Videos in slideshows", if (s.videos) "Play them" else "Photos only", "") { _ -> s.videos = !s.videos },
        SettingRow("Clock on the screensaver", if (s.clock) "On" else "Off", "") { _ -> s.clock = !s.clock },
        SettingRow("Bip", if (s.bip) "On" else "Off", "The little robot announces new photos and memories") { _ -> s.bip = !s.bip },
        SettingRow("Bip's voice", if (s.bipTalks) "On" else "Bubble only", "") { _ -> s.bipTalks = !s.bipTalks },
    ) + listOfNotNull(HomePin.pinForUrl(TvStore(context).server)?.let { fp ->
        // "Home Wi-Fi only" server: say how this TV trusts it; OK twice forgets it (then the address is typed again).
        SettingRow("Connection", if (forgetArmed) "Press OK again to forget" else "Home (pinned certificate)",
            "Only this server's own certificate is trusted (${fp.take(16)}…). OK twice: forget it and type the address again") { _ ->
            if (!forgetArmed) forgetArmed = true else {
                HomePin.forget()
                TvStore(context).apply { token = null; server = TvStore.DEFAULT_SERVER }
                (context as? android.app.Activity)?.recreate()
            }
        }
    }) }
    Column(Modifier.fillMaxSize().padding(horizontal = 112.dp, vertical = 48.dp)) {
        Text("SETTINGS", style = MaterialTheme.typography.labelMedium, color = Amber)
        Text("Slideshows and screensaver", style = MaterialTheme.typography.displayMedium, color = TextC)
        Text("For this TV. OK or ◀ ▶ to change.", style = MaterialTheme.typography.bodyLarge, color = Muted,
            modifier = Modifier.padding(top = 5.dp, bottom = 21.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
            items(rows.size) { i ->
                val r = rows[i]
                Focusable(onClick = { r.change(1); version++ }, grow = 1.02f,
                    modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().onKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (e.key) {
                            Key.DirectionRight -> { r.change(1); version++; true }
                            Key.DirectionLeft -> { r.change(-1); version++; true }
                            else -> false
                        }
                    }) { focused ->
                    Row(Modifier.fillMaxWidth().background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                        .padding(horizontal = 26.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = MaterialTheme.typography.titleLarge, color = TextC)
                            if (r.hint.isNotBlank()) Text(r.hint, style = MaterialTheme.typography.labelLarge, color = Muted)
                        }
                        Text((if (focused) "◀  " else "") + r.value + (if (focused) "  ▶" else ""),
                            style = MaterialTheme.typography.titleLarge, color = if (focused) Blue else Soft)
                    }
                }
            }
        }
    }
}
