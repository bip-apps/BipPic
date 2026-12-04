package app.bippic.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder

/** The web viewer's address on the family server (pure logic, unit-tested). */
object WebViewer {
    /** "https://photos.example.org/" -> "https://photos.example.org/web/"; null when there is no usable address. */
    fun link(server: String): String? {
        val base = server.trim().trimEnd('/')
        if (!base.startsWith("https://") || base.length <= "https://".length || base.any { it.isWhitespace() }) return null
        return "$base/web/"
    }
}

/**
 * Settings > "Open on another device: web viewer": the link and its QR code, for an iPhone or a computer.
 * The link alone opens nothing: whoever opens it still signs in with their own passkey (or joins by invite).
 */
@Composable
fun WebViewerDialog(link: String?, onDone: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val qr = remember(link) { link?.let { BarcodeEncoder().encodeBitmap(it, BarcodeFormat.QR_CODE, 900, 900) } }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Web viewer") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                if (link == null || qr == null) {
                    Text("Your family server has no address the web viewer can use yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
                        Image(qr.asImageBitmap(), "QR code of the web viewer", Modifier.fillMaxSize())
                    }
                    Text("Scan it with an iPhone's camera, or open the link on a computer. Each person signs in with " +
                        "their own passkey and sees what they see here; read only. In Safari: Share, then Add to Home Screen.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (copied) "Copied" else link, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 2)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
        dismissButton = {
            if (link != null) Row {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("BipPic web viewer", link))
                    copied = true
                }) { Text("Copy") }
                TextButton(onClick = {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link)
                    }, "Send the link"))
                }) { Text("Send") }
            }
        },
    )
}
