package app.bippic.tv

import android.content.Context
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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/**
 * This TV as a photo frame ("Grandparents mode"): linked from a family member's phone (Family > Photo frames) with
 * the usual link code, it gets a frame-only key and shows only the frame: the family's photos by themselves, newest
 * first with memories mixed in, the town and the date, night hours, and OK on the remote sends a heart ("Grandma's TV
 * loved this"). No menus. The server decides what it may show (only what the family TV may show).
 */
data class FramePhoto(val id: String, val taken: Long, val city: String?, val memory: Boolean, val loved: Boolean)

object FrameRules {
    /** Same rules as the phone app's FrameLogic (unit-tested there). */
    fun isNight(minute: Int, start: Int?, end: Int?): Boolean {
        if (start == null || end == null || start == end) return false
        val m = Math.floorMod(minute, 1440)
        return if (start < end) m in start until end else m >= start || m < end
    }

    fun order(recent: List<FramePhoto>, memories: List<FramePhoto>, every: Int = 3): List<FramePhoto> {
        val seen = HashSet<String>()
        val out = ArrayList<FramePhoto>()
        fun add(p: FramePhoto) { if (seen.add(p.id)) out += p }
        val mem = memories.iterator()
        recent.forEachIndexed { i, p -> add(p); if ((i + 1) % every == 0 && mem.hasNext()) add(mem.next()) }
        mem.forEachRemaining { add(it) }
        return out
    }
}

class FrameRemoved : Exception("This frame was removed by the family")

/** The family server, for a TV that is a photo frame: its frame key (encrypted by [TvStore]) and nothing else. */
class FrameApi(private val context: Context, private val internet: String, private val key: String) {
    data class Feed(val name: String, val nightFrom: Int?, val nightTo: Int?, val recent: List<FramePhoto>, val memories: List<FramePhoto>)

    private val server: String get() = TvApi.base(internet)
    private val dir get() = File(context.filesDir, "frame").apply { mkdirs() }
    private val prefs get() = context.getSharedPreferences("tv_frame", Context.MODE_PRIVATE)

    private fun call(path: String, post: Boolean = false): String {
        val b = Request.Builder().url(server + path).header("x-api-key", key)
        if (post) b.post("{}".toRequestBody("application/json".toMediaType()))
        return TvApi.client.newCall(b.build()).execute().use {
            if (it.code == 401) throw FrameRemoved()
            if (!it.isSuccessful) throw java.io.IOException("HTTP ${it.code}")
            it.body.string()
        }
    }

    private fun parse(t: String): Feed {
        val o = JSONObject(t)
        fun list(k: String) = (o.optJSONArray(k) ?: JSONArray()).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                FramePhoto(it.getString("id"), it.optLong("taken"), it.optString("city").takeIf { s -> s.isNotBlank() && s != "null" },
                    it.optBoolean("memory"), it.optBoolean("loved"))
            }
        }
        val n = o.optJSONObject("night")
        return Feed(o.optString("name"), n?.optInt("from_min"), n?.optInt("to_min"), list("recent"), list("memories"))
    }

    /** (feed, online): the last one kept when the server can't be reached. */
    fun feed(): Pair<Feed?, Boolean> {
        val f = File(dir, "feed.json")
        return try {
            val t = call("/family/frameapp/feed"); runCatching { f.writeText(t) }; parse(t) to true
        } catch (e: FrameRemoved) { throw e } catch (e: Exception) { runCatching { parse(f.readText()) }.getOrNull() to false }
    }

    fun photo(id: String): File? {
        val out = File(dir, "$id.jpg")
        if (out.length() > 0) return out
        return runCatching {
            TvApi.client.newCall(Request.Builder().url("$server/family/frameapp/photo/$id").header("x-api-key", key).build()).execute().use {
                if (it.code == 401) throw FrameRemoved()
                if (!it.isSuccessful) return null
                val tmp = File(out.path + ".part")
                tmp.outputStream().use { o -> it.body.byteStream().copyTo(o) }
                tmp.renameTo(out); out
            }
        }.getOrElse { if (it is FrameRemoved) throw it else null }
    }

    fun kept(): Set<String> = dir.listFiles()?.filter { it.name.endsWith(".jpg") && it.length() > 0 }?.map { it.name.removeSuffix(".jpg") }?.toSet().orEmpty()

    fun forgetExcept(keep: Set<String>) {
        dir.listFiles()?.filter { it.name.endsWith(".jpg") && it.name.removeSuffix(".jpg") !in keep }?.forEach { it.delete() }
    }

    /** OK on the remote: a heart for this photo (kept and sent later when offline). */
    fun heart(id: String) { prefs.edit().putStringSet("hearts", prefs.getStringSet("hearts", emptySet()).orEmpty() + id).apply(); sendHearts() }

    fun sendHearts() {
        for (id in prefs.getStringSet("hearts", emptySet()).orEmpty()) {
            val done = try { call("/family/frameapp/heart/$id", post = true); true }
                catch (e: FrameRemoved) { throw e } catch (e: java.io.IOException) { e.message == "HTTP 404" } catch (e: Exception) { false }
            if (done) prefs.edit().putStringSet("hearts", prefs.getStringSet("hearts", emptySet()).orEmpty() - id).apply()
        }
    }

    fun forgetAll() { dir.deleteRecursively(); prefs.edit().clear().apply() }
}

private const val FRAME_SECONDS = 12
private const val FRAME_KEEP = 150
private val Heart = Color(0xFFFF4D6D)

@Composable
fun FrameMode(store: TvStore, onRemoved: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val api = remember { FrameApi(context, store.server, store.token.orEmpty()) }
    var feed by remember { mutableStateOf<FrameApi.Feed?>(null) }
    var online by remember { mutableStateOf(true) }
    var removed by remember { mutableStateOf(false) }
    var kept by remember { mutableStateOf(api.kept()) }
    var loaded by remember { mutableStateOf(false) }
    var minute by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(0) }
    var hearted by remember { mutableStateOf(false) }
    var loved by remember { mutableStateOf(setOf<String>()) }
    val focus = remember { FocusRequester() }
    BackHandler { }                                  // stays a frame

    LaunchedEffect(Unit) {
        while (true) {
            try {
                val (f, ok) = withContext(Dispatchers.IO) { api.feed() }
                if (f != null) { feed = f; loved = loved + (f.recent + f.memories).filter { it.loved }.map { it.id } }
                online = ok; loaded = true
                withContext(Dispatchers.IO) {
                    api.sendHearts()
                    if (ok && f != null) {
                        val keep = FrameRules.order(f.recent, f.memories).take(FRAME_KEEP).map { it.id }.toSet()
                        keep.forEach { api.photo(it) }
                        api.forgetExcept(keep)
                    }
                }
                kept = withContext(Dispatchers.IO) { api.kept() }
            } catch (e: FrameRemoved) { removed = true; return@LaunchedEffect }
            delay(15 * 60_000L)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            minute = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
            delay(30_000)
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val f = feed
    val night = FrameRules.isNight(minute, f?.nightFrom, f?.nightTo)
    LaunchedEffect(night, removed) { view.keepScreenOn = !night && !removed }   // night: the TV may go to sleep
    val order = remember(f, online, kept) {
        f?.let { x -> FrameRules.order(x.recent, x.memories).let { if (online) it else it.filter { p -> p.id in kept } } }.orEmpty()
    }
    LaunchedEffect(index, order.size, night) {
        if (night || order.size < 2) return@LaunchedEffect
        delay(FRAME_SECONDS * 1000L)
        index = (index + 1) % order.size
    }
    LaunchedEffect(hearted) { if (hearted) { delay(3000); hearted = false } }
    val current = order.getOrNull(index % order.size.coerceAtLeast(1))

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                if (removed) { api.forgetAll(); onRemoved() }
                else if (!night && current != null) {
                    hearted = true; loved = loved + current.id
                    scope.launch { withContext(Dispatchers.IO) { runCatching { api.heart(current.id) } } }
                }
                true
            }
            Key.Back -> true
            else -> false
        }
    }) {
        when {
            removed -> FrameMessage("This frame was removed by the family.", "Press OK to set it up again.")
            night -> Text("%02d:%02d".format(minute / 60, minute % 60), color = Color(0xFF2A2F36), fontSize = 64.sp,
                modifier = Modifier.align(Alignment.Center))
            current == null -> FrameMessage(if (loaded) "Photos will appear here by themselves." else "Getting the photos…",
                if (loaded && !online) "Waiting for the internet." else f?.name.orEmpty())
            else -> {
                Crossfade(targetState = current, animationSpec = tween(1800), label = "frame") { p -> FrameSlide(api, p, index) }
                val date = if (current.taken > 0) DateFormat.getDateInstance(DateFormat.LONG).format(Date(current.taken)) else ""
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))).padding(horizontal = 56.dp, vertical = 36.dp)) {
                    if (current.memory && current.taken > 0) {
                        val years = Calendar.getInstance().get(Calendar.YEAR) - Calendar.getInstance().apply { timeInMillis = current.taken }.get(Calendar.YEAR)
                        if (years >= 1) Text(if (years == 1) "A year ago" else "$years years ago", color = Color(0xFFFFD54F), fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold)
                    }
                    Text(listOfNotNull(current.city, date.takeIf { it.isNotBlank() }).joinToString(" · ") +
                        if (current.id in loved) "  ♥" else "", color = Color.White, fontSize = 30.sp)
                    Text("Press OK to send a heart", color = Color(0x99FFFFFF), fontSize = 16.sp)
                }
            }
        }
        AnimatedVisibility(hearted, enter = fadeIn() + scaleIn(initialScale = 0.5f), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(180.dp).clip(CircleShape).background(Heart), contentAlignment = Alignment.Center) {
                    Text("♥", color = Color.White, fontSize = 110.sp)
                }
                Text("Sent to the family", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun FrameSlide(api: FrameApi, p: FramePhoto, i: Int) {
    val file by produceState<File?>(null, p.id) { value = withContext(Dispatchers.IO) { runCatching { api.photo(p.id) }.getOrNull() } }
    val t = remember(p.id) { Animatable(0f) }
    LaunchedEffect(p.id) { t.animateTo(1f, tween((FRAME_SECONDS + 3) * 1000, easing = LinearEasing)) }
    val dir = if (i % 2 == 0) 1f else -1f
    Box(Modifier.fillMaxSize()) {
        file?.let {
            AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.28f })
            AsyncImage(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().graphicsLayer {
                val z = 1f + 0.06f * t.value
                scaleX = z; scaleY = z; translationX = dir * 28f * t.value; translationY = -dir * 16f * t.value
            })
        }
    }
}

@Composable
private fun FrameMessage(title: String, sub: String) {
    Column(Modifier.fillMaxSize().padding(72.dp), verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (sub.isNotBlank()) Text(sub, color = Color(0xFFB8C2CC), fontSize = 24.sp, textAlign = TextAlign.Center)
    }
}
