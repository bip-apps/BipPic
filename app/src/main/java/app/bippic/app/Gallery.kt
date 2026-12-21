package app.bippic.app

import android.content.Context
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.bippic.library.Item
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How the timeline is drawn; the person picks one (remembered). */
enum class Layout(val label: String, val hint: String) {
    MOSAIC("Golden mosaic", "A large photo leads each moment, in golden proportions"),
    JUSTIFIED("Natural", "Every photo keeps its real shape, rows fill the screen"),
    GRID("Grid", "Even squares; pinch to make them bigger or smaller");

    companion object {
        fun load(context: Context): Layout = runCatching {
            valueOf(context.getSharedPreferences("look", Context.MODE_PRIVATE).getString("layout", MOSAIC.name)!!)
        }.getOrDefault(MOSAIC)
        fun save(context: Context, l: Layout) {
            context.getSharedPreferences("look", Context.MODE_PRIVATE).edit().putString("layout", l.name).apply()
        }
        fun columns(context: Context) = context.getSharedPreferences("look", Context.MODE_PRIVATE).getInt("columns", 4)
        fun saveColumns(context: Context, n: Int) {
            context.getSharedPreferences("look", Context.MODE_PRIVATE).edit().putInt("columns", n).apply()
        }
    }
}

/** One positioned photo. */
private data class Tile(val index: Int, val item: Item, val w: Float, val h: Float)

private sealed interface Block {
    val key: String
    data class Header(override val key: String, val title: String, val place: String?, val count: Int) : Block
    data class Row(override val key: String, val tiles: List<Tile>) : Block
    /** Hero square + two tiles stacked beside it: the Fibonacci 34 / 21 / 13 arrangement. */
    data class Golden(override val key: String, val hero: Tile, val top: Tile, val bottom: Tile, val heroLeft: Boolean) : Block
}

private val monthDay = SimpleDateFormat("d MMMM yyyy", Locale.getDefault())

/**
 * Builds the blocks for a width (dp). Pure geometry, no Compose: easy to reason about.
 * - MOSAIC: golden block (hero + 2), then a natural row, alternating; the hero side alternates.
 * - JUSTIFIED: rows at a target height of width / φ², stretched to fill the width exactly.
 * - GRID: n even squares.
 */
private fun layout(items: List<Item>, mode: Layout, width: Float, columns: Int, gap: Float): List<Block> {
    val out = ArrayList<Block>()
    val days = items.withIndex().groupBy { dayTitle(it.value.taken) to monthDay.format(Date(it.value.taken)) }
    var flip = false
    days.entries.forEach { (k, entries) ->
        val place = entries.firstNotNullOfOrNull { it.value.city }
        out += Block.Header("h-${k.second}-${entries.first().index}", k.first, place, entries.size)
        when (mode) {
            Layout.GRID -> {
                val side = (width - gap * (columns - 1)) / columns
                entries.chunked(columns).forEach { row ->
                    out += Block.Row("r-${row.first().index}", row.map { Tile(it.index, it.value, side, side) })
                }
            }
            Layout.JUSTIFIED -> justify(entries, width, gap).forEach { out += it }
            Layout.MOSAIC -> {
                var rest = entries
                while (rest.isNotEmpty()) {
                    if (rest.size >= 3) {
                        // The favourite (or the first) leads the block.
                        val three = rest.take(3)
                        val hero = three.firstOrNull { it.value.favourite } ?: three.first()
                        val others = three - hero
                        val heroSide = (width - gap) / (1 + 1 / Gold.PHI)      // 0.618 of the width
                        val colW = width - gap - heroSide                      // 0.382 of the width
                        val bottomH = heroSide - colW - gap
                        out += Block.Golden("g-${hero.index}",
                            Tile(hero.index, hero.value, heroSide, heroSide),
                            Tile(others[0].index, others[0].value, colW, colW),
                            Tile(others[1].index, others[1].value, colW, bottomH), heroLeft = !flip)
                        flip = !flip
                        rest = rest.drop(3)
                    }
                    if (rest.isNotEmpty()) {
                        val n = minOf(rest.size, if (rest.size == 4) 2 else 3)
                        justify(rest.take(n), width, gap, stretchLast = true).forEach { out += it }
                        rest = rest.drop(n)
                    }
                }
            }
        }
    }
    return out
}

private fun justify(entries: List<IndexedValue<Item>>, width: Float, gap: Float, stretchLast: Boolean = false): List<Block> {
    val target = width / (Gold.PHI * Gold.PHI) * 1.15f          // ~ width / 2.28
    val out = ArrayList<Block>()
    var row = ArrayList<IndexedValue<Item>>()
    fun ratio(i: IndexedValue<Item>) = i.value.ratio.coerceIn(0.56f, 2.4f)
    fun flush(full: Boolean) {
        if (row.isEmpty()) return
        val sum = row.sumOf { ratio(it).toDouble() }.toFloat()
        val h = if (full) (width - gap * (row.size - 1)) / sum
                else minOf(target, (width - gap * (row.size - 1)) / sum)
        out += Block.Row("r-${row.first().index}", row.map { Tile(it.index, it.value, ratio(it) * h, h) })
        row = ArrayList()
    }
    for (e in entries) {
        row += e
        val sum = row.sumOf { ratio(it).toDouble() }.toFloat()
        if (sum * target + gap * (row.size - 1) >= width) flush(full = true)
    }
    flush(full = stretchLast)
    return out
}

/**
 * The photo timeline in the chosen layout. Pinch changes the grid size (and switches to the grid
 * from the other layouts when pinching out far).
 */
@Composable
fun Gallery(
    items: List<Item>,
    mode: Layout,
    onOpen: (Int) -> Unit,
    modifier: Modifier = Modifier,
    header: (LazyListScope.() -> Unit)? = null,
    selection: Set<String>? = null,            // keys of selected items; null = not selecting
    onSelect: ((Int) -> Unit)? = null,         // long-press, or tap while selecting
    state: LazyListState = rememberLazyListState(),
) {
    val tap: (Int) -> Unit = { i -> if (selection != null && onSelect != null) onSelect(i) else onOpen(i) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var columns by remember { mutableIntStateOf(Layout.columns(context)) }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val width = maxWidth.value
        val gap = Gold.gap.value
        val blocks = remember(items, mode, width, columns) { layout(items, mode, width, columns, gap) }
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(bottom = Gold.s6),
            modifier = Modifier.fillMaxSize().pointerInput(mode) {
                if (mode != Layout.GRID) return@pointerInput
                // Two fingers: pinch the grid bigger/smaller (one finger still scrolls).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var zoom = 1f
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size >= 2) {
                            zoom *= event.calculateZoom()
                            val next = when {
                                zoom > 1.35f -> (columns - 1).coerceAtLeast(2)
                                zoom < 0.74f -> (columns + 1).coerceAtMost(7)
                                else -> columns
                            }
                            if (next != columns) { columns = next; Layout.saveColumns(context, next); zoom = 1f }
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        ) {
            header?.invoke(this)
            items(blocks, key = { it.key }) { b ->
                when (b) {
                    is Block.Header -> DayHeader(b)
                    is Block.Row -> Row(Modifier.padding(bottom = Gold.gap), horizontalArrangement = Arrangement.spacedBy(Gold.gap)) {
                        b.tiles.forEach { TileView(it, tap, onSelect, selection) }
                    }
                    is Block.Golden -> Row(Modifier.padding(bottom = Gold.gap), horizontalArrangement = Arrangement.spacedBy(Gold.gap)) {
                        val side: @Composable () -> Unit = {
                            Column(verticalArrangement = Arrangement.spacedBy(Gold.gap)) {
                                TileView(b.top, tap, onSelect, selection); TileView(b.bottom, tap, onSelect, selection)
                            }
                        }
                        if (b.heroLeft) { TileView(b.hero, tap, onSelect, selection, hero = true); side() }
                        else { side(); TileView(b.hero, tap, onSelect, selection, hero = true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TileView(t: Tile, onTap: (Int) -> Unit, onSelect: ((Int) -> Unit)?, selection: Set<String>?, hero: Boolean = false) {
    Thumb(t.item, Modifier.size(Dp(t.w), Dp(t.h)).clip(if (hero) Gold.small else androidx.compose.foundation.shape.RoundedCornerShape(3.dp)),
        onClick = { onTap(t.index) }, square = false, large = hero,
        onLongClick = onSelect?.let { { it(t.index) } }, selected = selection?.contains(t.item.key))
}

@Composable
private fun DayHeader(h: Block.Header) {
    Row(Modifier.fillMaxWidth().padding(start = Gold.s4, end = Gold.s4, top = Gold.s5, bottom = Gold.s3),
        verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(h.title, style = MaterialTheme.typography.headlineSmall)
            Text(listOfNotNull(h.place, if (h.count == 1) "1 item" else "${h.count} items").joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        }
    }
    Spacer(Modifier.height(0.dp))
}
