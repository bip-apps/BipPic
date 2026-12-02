package app.bippic.app

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import app.bippic.immich.Immich
import app.bippic.library.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Details of one photo or video: when, where, camera, size, people (from Immich). */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun DetailsSheet(item: Item, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val asset by produceState<JSONObject?>(null, item.key) {
        value = item.assetId?.let { id -> runCatching { withContext(Dispatchers.IO) { JSONObject(Immich.get(context).get("/api/assets/$id")) } }.getOrNull() }
    }
    // "Grandma's TV loved this": hearts from the family's photo frames (frames.py), quietly, no notification.
    val hearts by produceState<List<Pair<String, Long>>>(emptyList(), item.key) {
        value = item.assetId?.let { id -> runCatching { withContext(Dispatchers.IO) { app.bippic.immich.Frames.heartsOn(context, id) } }
            .getOrNull() }.orEmpty()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Gold.s5, vertical = Gold.s3),
            verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
            Text(DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date(item.taken)),
                style = MaterialTheme.typography.titleMedium)
            hearts.forEach { (frame, at) ->
                Text("❤️ $frame loved this · " + CircleWords.ago(at, System.currentTimeMillis() / 1000),
                    style = MaterialTheme.typography.bodyMedium)
            }
            val a = asset
            val exif = a?.optJSONObject("exifInfo")
            fun s(o: JSONObject?, k: String) = o?.optString(k)?.takeIf { it.isNotBlank() && it != "null" }

            val place = listOfNotNull(s(exif, "city"), s(exif, "state"), s(exif, "country")).distinct().joinToString(", ")
            if (place.isNotBlank()) Line("Place", place)

            val camera = listOfNotNull(s(exif, "make"), s(exif, "model")).joinToString(" ")
            if (camera.isNotBlank()) Line("Camera", camera)
            val settings = listOfNotNull(
                s(exif, "fNumber")?.let { "ƒ/$it" },
                s(exif, "exposureTime")?.let { "$it s" },
                s(exif, "iso")?.let { "ISO $it" },
                s(exif, "focalLength")?.let { "$it mm" },
            ).joinToString("  ·  ")
            if (settings.isNotBlank()) Line("Settings", settings)
            s(exif, "lensModel")?.let { Line("Lens", it) }

            val w = a?.optInt("width") ?: 0
            val h = a?.optInt("height") ?: 0
            val bytes = exif?.optLong("fileSizeInByte") ?: 0L
            val size = listOfNotNull(
                if (w > 0 && h > 0) "$w × $h" else null,
                if (w > 0 && h > 0) "%.1f MP".format(w * h / 1_000_000.0) else null,
                if (bytes > 0) Formatter.formatShortFileSize(context, bytes) else null,
            ).joinToString("  ·  ")
            if (size.isNotBlank()) Line("Size", size)
            s(a, "originalFileName")?.let { Line("File", it) }
            Line("Stored", when (item.where) {
                Item.Where.BOTH -> "On your server and on this phone"
                Item.Where.SERVER_ONLY -> if (item.offlinePath != null) "On your server · ready offline here" else "On your server"
                Item.Where.PHONE_ONLY -> "Only on this phone, backs up soon"
            })

            val people = a?.optJSONArray("people")?.let { arr ->
                (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { s(it, "name") }
            }.orEmpty()
            if (people.isNotEmpty()) {
                Text("People", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Gold.s3), verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                    people.forEach { name ->
                        Text(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(Gold.pill)
                            .background(Palette.chip).padding(horizontal = Gold.s4, vertical = Gold.s2))
                    }
                }
            }
            if (item.assetId != null && a == null) Text("Loading details…", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.weight(0.382f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.618f))
    }
}
