package app.bippic.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.backup.BackupDisplay
import app.bippic.backup.Status
import app.bippic.immich.FamilyActivity
import app.bippic.immich.Immich
import app.bippic.library.Item
import app.bippic.library.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One card of the strip above the timeline. [slideshow]: opens as a slideshow, else as a grid. */
data class Highlight(val kind: Kind, val title: String, val sub: String, val items: List<Item>) {
    enum class Kind { FAMILY, THIS_WEEK, TRIP }
    val slideshow get() = kind == Kind.THIS_WEEK
}

/**
 * The cards of the Photos strip, worked out on this phone from the timeline it already has
 * (no extra server call): "this week, N years ago" and recent trips. "New from family" comes from
 * [FamilyActivity] (cached). Pure functions: easy to reason about, run off the main thread.
 */
object Highlights {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    /** Photos from the same week (3 days either side of today) in past years, one card per year. */
    fun thisWeek(all: List<Item>, today: LocalDate = LocalDate.now()): List<Highlight> =
        all.asSequence().filter { it.taken > 0 }.mapNotNull { item ->
            val d = day(item.taken)
            if (d.year >= today.year) return@mapNotNull null
            val gap = kotlin.math.abs(ChronoUnit.DAYS.between(d.withYear(today.year), today))
            if (gap <= 3 || gap >= 362) d.year to item else null      // also across New Year
        }.groupBy({ it.first }, { it.second }).entries.sortedByDescending { it.key }.map { (year, items) ->
            val ago = today.year - year
            Highlight(Highlight.Kind.THIS_WEEK, if (ago == 1) "1 year ago" else "$ago years ago",
                "This week · ${items.size}", items.sortedBy { it.taken })
        }

    /**
     * Recent trips: photos taken away from home (home = the town with the most photos), in a row
     * with at most 3 days between them, at least 6 photos. Newest 3, from the last 18 months.
     */
    fun trips(all: List<Item>, now: Long = System.currentTimeMillis()): List<Highlight> {
        val home = all.mapNotNull { it.city }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return emptyList()
        val since = now - 548L * 24 * 3600 * 1000
        val away = all.filter { it.taken >= since && it.city != null && it.city != home }.sortedBy { it.taken }
        val runs = ArrayList<List<Item>>()
        var run = ArrayList<Item>()
        away.forEach { i ->
            if (run.isNotEmpty() && i.taken - run.last().taken > 3L * 24 * 3600 * 1000) { runs += run; run = ArrayList() }
            run += i
        }
        if (run.isNotEmpty()) runs += run
        val month = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())
        return runs.filter { it.size >= 6 }.takeLast(3).reversed().map { r ->
            val place = r.mapNotNull { it.city }.groupingBy { it }.eachCount().maxBy { it.value }.key
            Highlight(Highlight.Kind.TRIP, place, "${month.format(day(r.first().taken)).replaceFirstChar { it.uppercase() }} · ${r.size}", r)
        }
    }

    /** What family members added these last 2 weeks, as one card. */
    fun fromFamily(events: List<FamilyActivity.Event>, now: Long = System.currentTimeMillis()): Highlight? {
        val recent = events.filter { now - it.at < 14L * 24 * 3600 * 1000 }
        if (recent.isEmpty()) return null
        val items = recent.flatMap { it.items }.distinctBy { it.key }
        val who = recent.map { it.who }.distinct()
        val names = if (who.size <= 2) who.joinToString(" & ") else "${who.take(2).joinToString(", ")} +${who.size - 2}"
        return Highlight(Highlight.Kind.FAMILY, "New from family", "$names · ${items.size}", items)
    }
}

/** The horizontal strip of cards above the timeline. Nothing at all when there is nothing to show. */
@Composable
fun HighlightsStrip(all: List<Item>, version: Int, onOpen: (Highlight) -> Unit) {
    val context = LocalContext.current
    val local by produceState(emptyList<Highlight>(), all) {
        value = withContext(Dispatchers.Default) { Highlights.thisWeek(all) + Highlights.trips(all) }
    }
    val start = remember { Highlights.fromFamily(FamilyActivity.cached(context)) }   // last result, read once
    val family by produceState(start, version) {
        value = runCatching { withContext(Dispatchers.IO) { Highlights.fromFamily(FamilyActivity.recent(context)) } }
            .getOrDefault(value)
    }
    val cards = listOfNotNull(family) + local
    if (cards.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        cards.forEach { HighlightCard(it) { onOpen(it) } }
    }
}

@Composable
private fun HighlightCard(h: Highlight, onClick: () -> Unit) {
    val accent = when (h.kind) {
        Highlight.Kind.FAMILY -> Palette.blue
        Highlight.Kind.THIS_WEEK -> Palette.amber
        Highlight.Kind.TRIP -> Palette.green
    }
    Box(Modifier.size(width = 132.dp, height = 172.dp).clip(Gold.large).background(Palette.tile).clickable(onClick = onClick)) {
        // The newest photo for family, the first one for a memory or a trip.
        val cover = if (h.kind == Highlight.Kind.FAMILY) h.items.first() else h.items[h.items.size / 3]
        Thumb(cover, Modifier.fillMaxSize(), square = false, large = true)
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(10.dp)) {
            Text(h.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(h.sub, color = accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The chips under the strip: backup state first, then the views of the timeline, then People and Places. */
@Composable
fun QuickFilters(filter: Library.Filter, onFilter: (Library.Filter) -> Unit, backup: @Composable () -> Unit,
                 onPeople: () -> Unit, onPlaces: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) { backup() }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Library.Filter.entries.forEach { f ->
                val on = f == filter
                Text(f.label, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) Palette.ground else Palette.text,
                    modifier = Modifier.clip(Gold.pill).background(if (on) Palette.text else Palette.chip)
                        .clickable { onFilter(f) }.padding(horizontal = 12.dp, vertical = 7.dp))
            }
            IconChip(Icons.Default.Face, "People", Palette.text, onPeople)
            IconChip(Icons.Default.Place, "Places", Palette.text, onPlaces)
        }
    }
}

@Composable
private fun IconChip(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Row(Modifier.clip(Gold.pill).border(1.dp, Palette.chip, Gold.pill).clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Text(" $label", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}

/**
 * Backup in words: shows the local queue, worker and connection without promising verification. Reads the
 * same state as the backup workers ([Status]) plus how many items of the chosen folders still wait.
 */
@Composable
fun BackupChip(version: Int, refreshing: Boolean, waitingHere: Int?, onClick: () -> Unit) {
    val context = LocalContext.current
    val progress by Status.progress.collectAsState()
    val immich = remember { Immich.get(context) }
    val path by produceState(immich.currentPath, version, refreshing) {
        value = withContext(Dispatchers.IO) { immich.route()?.path }
    }
    val changes by Status.changes.collectAsState()
    val settings = remember(version, progress, changes) { Status.settings(context) }
    val display = backupDisplay(context, progress, settings, path != null, waitingHere)
    val (icon, tint) = when (display.kind) {
        BackupDisplay.Kind.WORKING, BackupDisplay.Kind.ACTION -> Icons.Default.CloudSync to Palette.blue
        BackupDisplay.Kind.ATTENTION -> Icons.Default.CloudOff to Palette.amber
        BackupDisplay.Kind.NEUTRAL -> Icons.Default.CloudOff to Palette.muted
    }
    Row(Modifier.clip(Gold.medium).background(tint.copy(alpha = 0.16f)).clickable(onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
        Text(" ${display.label}", style = MaterialTheme.typography.labelLarge, fontSize = 13.sp, color = tint)
    }
}

/** Shared wording for Photos, its backup sheet, and Settings. No changes to worker policy. */
internal fun backupDisplay(context: Context, progress: Status.Progress, settings: Status.Settings,
                           connected: Boolean, waiting: Int?): BackupDisplay = BackupDisplay.describe(
    running = progress.running, pending = progress.pending, error = progress.error,
    auto = settings.auto, choicePending = Status.firstChoicePending(context),
    connected = connected, waiting = waiting,
    wifiWait = settings.wifiOnly && !settings.mobilePhotos && !onUnmetered(context),
    chargingWait = settings.chargingOnly && !charging(context),
)

/** Wi-Fi or another network that doesn't count data (what "Wi-Fi only" backup waits for). */
private fun onUnmetered(context: Context): Boolean = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
}.getOrDefault(true)

private fun charging(context: Context): Boolean = runCatching {
    context.getSystemService(BatteryManager::class.java).isCharging
}.getOrDefault(true)
