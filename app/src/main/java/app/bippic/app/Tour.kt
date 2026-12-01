package app.bippic.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * The first-use tour (owner, 2026-12-01: "is it easy to use the app?"): three short pages on the very
 * first start, then never again. Settings > Help > "Show the tour again" brings it back.
 */
object FirstRun {
    private const val PREFS = "look"          // the app's display preferences (layout, columns, tour)
    private const val KEY = "tour_seen"

    /**
     * Show the tour now? Only on a fresh start: not after it was seen, not for someone already using
     * BipPic (signed in, or waiting for a join approval: an update must not greet them with a tour),
     * and not when BipPic was opened by an invite, connect or passkey link (that flow goes first).
     */
    fun shouldShow(seen: Boolean, alreadySetUp: Boolean, openedByLink: Boolean): Boolean =
        !seen && !alreadySetUp && !openedByLink

    fun seen(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun markSeen(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
    }

    /** Decides once at start; anything but "show" is remembered as seen, so it never comes later by surprise. */
    fun decide(context: Context, alreadySetUp: Boolean, openedByLink: Boolean): Boolean {
        val seen = seen(context)
        val show = shouldShow(seen, alreadySetUp, openedByLink)
        if (!show && !seen) markSeen(context)
        return show
    }
}

private data class TourPage(val icon: ImageVector, val tint: Color, val title: String, val text: String)

private val pages = listOf(
    TourPage(Icons.Default.Lock, Palette.green, "Your photos stay yours",
        "They live on your own family server, not in someone else's cloud. Only you and the people you let in can see them."),
    TourPage(Icons.Default.CloudUpload, Palette.blue, "Backup is your choice",
        "After you sign in, choose whether BipPic backs up by itself and which folders (the camera to start with). " +
            "Change it any time in Settings (your initial, top right) > Backup. Nothing is ever deleted from this phone unless you approve it, " +
            "in Settings > Phone space > Free up space on this phone."),
    TourPage(Icons.Default.Groups, Palette.amber, "Share with your family",
        "Share albums with family and show photos on the TV. Got an invite? Tap Join with an invite and scan its QR code."),
)

/** Full screen, over everything: Skip, swipe or Next, dots for where you are, Done on the last page. */
@Composable
fun TourScreen(onDone: () -> Unit) {
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == pages.lastIndex
    BackHandler { if (pager.currentPage > 0) scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } else onDone() }
    Column(Modifier.fillMaxSize().background(Palette.ground).safeDrawingPadding().padding(Gold.s4)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!last) TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Skip", style = MaterialTheme.typography.titleMedium)
            }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { i ->
            val p = pages[i]
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Gold.s4),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Gold.s5, Alignment.CenterVertically)) {
                Box(Modifier.size(Gold.s8 + Gold.s6).clip(CircleShape).background(p.tint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center) {
                    Icon(p.icon, contentDescription = null, tint = p.tint, modifier = Modifier.size(Gold.s7))
                }
                Text(p.title, style = MaterialTheme.typography.displaySmall, color = Palette.text, textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { heading() })
                Text(p.text, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = Body, fontWeight = FontWeight.Normal),
                    color = Palette.muted, textAlign = TextAlign.Center)
            }
        }
        Dots(pager.currentPage, pages.size, Modifier.align(Alignment.CenterHorizontally).padding(vertical = Gold.s5))
        Button(onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
            modifier = Modifier.fillMaxWidth().heightIn(min = Gold.s7)) {
            Text(if (last) "Done" else "Next", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun Dots(current: Int, count: Int, modifier: Modifier) {
    Row(modifier.clearAndSetSemantics { contentDescription = "Page ${current + 1} of $count" },
        horizontalArrangement = Arrangement.spacedBy(Gold.s3)) {
        repeat(count) { i ->
            Box(Modifier.size(if (i == current) Gold.s4 else Gold.s3).clip(CircleShape)
                .background(if (i == current) Palette.blue else Palette.muted.copy(alpha = 0.4f)).align(Alignment.CenterVertically))
        }
    }
}
