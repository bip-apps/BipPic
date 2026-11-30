package app.bippic.tv

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * Bip, the family's little robot, as the host of the photo TV (owner, 2026-11-25): he pops in for a
 * few seconds to announce new family photos, "on this day" memories, or what a slideshow is about,
 * then leaves the photos alone. Same Bip as in BipPlay: the family's own 3D model recorded as short
 * animations (assets/bip/bip_<move>.webp), his own voice (assets/bip/voice, recorded once from the
 * home server's Bip voice by tools/bip_voice.py), his words in assets/bip/lines.json.
 */
object TvBip {
    enum class Move(val file: String) { WAVE("wave"), HAPPY("celebrate"), NOD("nod"), HMM("hmm") }

    class Moment(val move: Move, val text: String, val voice: String?)

    val now = MutableStateFlow<Moment?>(null)
    /** What the next slideshow is (set just before it opens): moment name + an extra line. */
    var next: Pair<String, String?>? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var player: android.media.MediaPlayer? = null
    private var lines: Map<String, List<List<String>>> = emptyMap()
    private var voiced: Set<String> = emptySet()
    private val last = HashMap<String, Int>()

    private fun lang(): Int = when (java.util.Locale.getDefault().language) { "fr" -> 1; "ar" -> 2; else -> 0 }

    private fun load(ctx: Context) {
        if (lines.isNotEmpty()) return
        runCatching {
            val o = org.json.JSONObject(ctx.assets.open("bip/lines.json").bufferedReader().use { it.readText() })
            val v = HashSet<String>()
            lines = o.keys().asSequence().filter { !it.startsWith("_") }.associateWith { k ->
                val m = o.getJSONObject(k)
                if (m.optBoolean("voice")) v += k
                val arr = m.getJSONArray("lines")
                (0 until arr.length()).map { i -> val l = arr.getJSONArray(i); (0 until l.length()).map { l.getString(it) } }
            }
            voiced = v
        }
    }

    /** Bip says [moment] (a different line than last time), with [extra] as a second line. */
    fun say(ctx: Context, moment: String, move: Move, extra: String? = null) {
        val s = TvSettings(ctx)
        if (!s.bip) return
        load(ctx)
        val options = lines[moment] ?: return
        var n = options.indices.random()
        if (options.size > 1 && n == last[moment]) n = (n + 1) % options.size
        last[moment] = n
        val l = lang()
        val text = (options[n].getOrNull(l) ?: options[n][0]) + (extra?.let { "\n$it" } ?: "")
        job?.cancel()
        job = scope.launch {
            now.value = Moment(move, text, null)
            if (s.bipTalks && moment in voiced) speak(ctx, "${listOf("en", "fr", "ar")[l]}_$moment${n + 1}")
            delay(6_500)
            now.value = null
        }
    }

    /** The slideshow just started: Bip says what it is (set in [next]), then leaves. */
    fun slideshowStarts(ctx: Context) {
        val (moment, extra) = next ?: ("slideshow" to null)
        next = null
        say(ctx, moment, if (moment == "onthisday") Move.HMM else Move.WAVE, extra)
    }

    /** Home screen: new photos since last time, else today's memories, else hello (once a day). */
    fun home(ctx: Context, recent: List<Photo>, memory: List<Photo>?, yearsAgo: String?) {
        val p = ctx.getSharedPreferences("tv_bip", Context.MODE_PRIVATE)
        val seen = p.getStringSet("seen", null)
        val ids = recent.take(120).map { it.id }.toSet()
        p.edit().putStringSet("seen", ids).apply()
        val fresh = if (seen == null) emptyList() else recent.take(120).filter { it.id !in seen }
        val today = LocalDate.now().toString()
        if (fresh.isNotEmpty()) {
            val who = fresh.mapNotNull { it.by }.distinct().take(2)
            val n = if (fresh.size == 1) "1 new photo" else "${fresh.size} new photos"
            say(ctx, "newphotos", Move.HAPPY, n + (if (who.isNotEmpty()) " · " + who.joinToString(" & ") else ""))
        } else if (p.getString("greeted", "") != today) {
            p.edit().putString("greeted", today).apply()
            if (!memory.isNullOrEmpty()) say(ctx, "onthisday", Move.HMM, yearsAgo)
            else say(ctx, "hello", Move.WAVE)
        }
    }

    private fun speak(ctx: Context, key: String) {
        runCatching {
            player?.release()
            player = android.media.MediaPlayer().apply {
                ctx.assets.openFd("bip/voice/$key.ogg").use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                setOnCompletionListener { it.release(); if (player === it) player = null }
                prepare(); start()
            }
        }
    }
}

/** Bip slides in at the corner while he has something to say. Never focusable (the remote stays on the photos). */
@Composable
fun TvBipCorner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val m by TvBip.now.collectAsState()
    AnimatedVisibility(m != null, modifier, enter = slideInHorizontally { it } + fadeIn(),
        exit = slideOutHorizontally { it } + fadeOut()) {
        val moment = remember { mutableStateOf(m) }
        if (m != null) moment.value = m
        val cur = moment.value ?: return@AnimatedVisibility
        val drawable = remember { mutableStateOf<Drawable?>(null) }
        LaunchedEffect(cur) {
            val d = withContext(Dispatchers.IO) {
                runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.assets, "bip/bip_${cur.move.file}.webp")) }.getOrNull()
            }
            (d as? AnimatedImageDrawable)?.apply { repeatCount = 1; start() }
            drawable.value = d
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(true, enter = fadeIn() + scaleIn(initialScale = .85f), exit = fadeOut() + scaleOut()) {
                Text(cur.text, color = Color(0xFF0B1220), fontSize = 20.sp, lineHeight = 26.sp,
                    modifier = Modifier.widthIn(max = 460.dp).shadow(8.dp, RoundedCornerShape(20.dp))
                        .background(Color(0xFFEFF6FF), RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp))
                        .padding(horizontal = 18.dp, vertical = 12.dp))
            }
            AndroidView(
                factory = { ImageView(it).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = "Bip" } },
                update = { it.setImageDrawable(drawable.value) },
                modifier = Modifier.size(140.dp),
            )
        }
    }
}
