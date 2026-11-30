package app.bippic.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AutoDelete
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.OfflineBolt
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.BuildConfigInfo
import app.bippic.MainActivity
import app.bippic.backup.LibraryBackupWorker
import app.bippic.backup.Status
import app.bippic.immich.Immich
import app.bippic.library.LibraryDb
import app.bippic.storage.SmartStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppSettings(activity: MainActivity, onBack: () -> Unit, runSmartDelete: () -> Unit, onSignedOut: () -> Unit,
                onFamily: () -> Unit = {}) {
    val immich = remember { Immich.get(activity) }
    val progress by Status.progress.collectAsState()
    var backup by remember { mutableStateOf(Status.settings(activity)) }
    var smart by remember { mutableStateOf(SmartStorage.settings(activity)) }
    var tick by remember { mutableIntStateOf(0) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var tvMessage by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tailscale by remember { mutableStateOf(immich.tailscaleUrl) }
    var internet by remember { mutableStateOf(immich.internetUrls.joinToString(" ")) }

    val candidates by produceState(0 to 0L, smart, tick) {
        value = withContext(Dispatchers.IO) { SmartStorage.deleteCandidates(activity).let { it.first.size to it.second } }
    }
    val offline by produceState(0L to emptyList<Pair<String, Int>>(), tick) {
        value = withContext(Dispatchers.IO) { LibraryDb.get(activity).let { it.offlineBytes() to it.offlineReasons() } }
    }
    val path by produceState<Immich.Path?>(null, tick) { value = withContext(Dispatchers.IO) { immich.route(force = true)?.path } }
    fun saveSmart(s: SmartStorage.Settings) { smart = s; SmartStorage.save(activity, s) }

    val family = remember { app.bippic.immich.Family.get(activity) }
    var showAdvanced by remember { mutableStateOf(false) }
    var explainDelete by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Palette.ground).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = Gold.s2, top = Gold.s2, end = Gold.s4, bottom = Gold.s2),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {

        // ---- who and where: the profile card
        Row(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3).fillMaxWidth().clip(Gold.large)
            .background(Brush.linearGradient(listOf(Color(0xFF1C2A3D), Palette.card))).padding(Gold.s5),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(55.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Palette.blue, Color(0xFF3DFFD5)))),
                contentAlignment = Alignment.Center) {
                Text(immich.userName.take(1).uppercase(), style = MaterialTheme.typography.headlineSmall, color = Palette.ground)
            }
            Column(Modifier.weight(1f).padding(start = Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(immich.userName, style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    Text(when { family.isAdmin -> "Admin"; family.isKid -> "Kid"; else -> "Adult" },
                        style = MaterialTheme.typography.labelMedium, color = Palette.ground,
                        modifier = Modifier.padding(start = Gold.s3).clip(RoundedCornerShape(50))
                            .background(if (family.isAdmin) Palette.amber else Palette.blue).padding(horizontal = Gold.s3, vertical = 2.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (path == null) Palette.amber else Palette.green))
                    Text(when (path) {
                        Immich.Path.TAILSCALE -> "Connected · private link"
                        Immich.Path.INTERNET -> "Connected · internet"
                        null -> "Server not reachable right now"
                    }, style = MaterialTheme.typography.labelMedium, color = Palette.muted, modifier = Modifier.padding(start = Gold.s2))
                }
            }
        }

        // ---- three numbers at a glance
        val (n, bytes) = candidates
        val (used, reasons) = offline
        Row(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s2).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Gold.s3)) {
            Glance(Icons.Default.CloudDone, when {
                progress.running && progress.pending > 0 -> "${progress.pending} left"
                progress.error != null -> "Paused"
                progress.pending > 0 -> "${progress.pending} waiting"
                else -> "All safe"
            }, "Backup", if (progress.error != null) Palette.amber else Palette.green, Modifier.weight(1f))
            Glance(Icons.Default.PhoneAndroid, if (n > 0) Formatter.formatShortFileSize(activity, bytes) else "0", "Can be freed",
                Palette.blue, Modifier.weight(1f))
            Glance(Icons.Default.OfflineBolt, Formatter.formatShortFileSize(activity, used), "Ready offline", Palette.amber, Modifier.weight(1f))
        }

        Group("Family") {
            NavRow(Icons.Default.Groups, Palette.blue, "Family", if (family.isAdmin) "Members, invites, approvals" else "Members and invites", onClick = onFamily)
            NavRow(Icons.Default.Tv, Color(0xFF3DFFD5), "Link a TV", tvMessage ?: "Scan the code shown on a TV") {
                activity.scan({ text ->
                    tvMessage = "Linking…"
                    scope.launch {
                        tvMessage = runCatching { withContext(Dispatchers.IO) { family.linkTv(text) } }
                            .fold({ "Your photos are now on $it" }, { e ->
                                if (e is app.bippic.immich.ImmichException && e.code == 403)
                                    "Sign out and sign in again once, then link the TV (one more permission)."
                                else e.message ?: "Couldn't link the TV" })
                    }
                }, "Scan the code shown on the TV")
            }
        }

        Group("Backup", footer = "Videos over 95 MB wait for the private link (the internet path can't take them).") {
            ToggleRow(Icons.Default.Wifi, Palette.blue, "Only on Wi-Fi", "Saves mobile data", backup.wifiOnly) {
                backup = backup.copy(wifiOnly = it); Status.saveSettings(activity, backup); LibraryBackupWorker.schedule(activity)
            }
            ToggleRow(Icons.Default.BatteryChargingFull, Palette.green, "Only while charging", "Saves battery", backup.chargingOnly) {
                backup = backup.copy(chargingOnly = it); Status.saveSettings(activity, backup); LibraryBackupWorker.schedule(activity)
            }
            NavRow(Icons.Default.CloudUpload, Palette.blue, "Back up now", when {
                progress.running && progress.pending > 0 -> "Backing up… ${progress.pending} left"
                progress.error != null -> "Paused: ${progress.error}"
                progress.pending > 0 -> "${progress.pending} waiting"
                else -> "Everything from this phone is on the server"
            }) { LibraryBackupWorker.runNow(activity) }
        }

        Group("Family TV") { Box(Modifier.padding(Gold.s4)) { FamilyTvSettings() } }

        Group("Phone space") {
            ToggleRow(Icons.Default.AutoDelete, Palette.amber, "Keep the phone light", "Removes old photos the server holds", smart.deleteOn) {
                saveSmart(smart.copy(deleteOn = it))
            }
            if (smart.deleteOn) Column(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3), verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
                Choice("Older than", listOf(3, 6, 12, 24), smart.olderThanMonths, { if (it < 12) "$it mo" else if (it == 12) "1 year" else "${it / 12} years" }) { saveSmart(smart.copy(olderThanMonths = it)) }
                Choice("Keep the phone under", listOf(4, 8, 12, 24), smart.keepUnderGb, { "$it GB" }) { saveSmart(smart.copy(keepUnderGb = it)) }
            }
            if (Build.VERSION.SDK_INT >= 31 && !SmartStorage.canManageMedia(activity)) {
                NavRow(Icons.Default.VerifiedUser, Palette.green, "Allow without asking each time", "One Android permission") {
                    activity.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.parse("package:${activity.packageName}")))
                }
            }
            NavRow(Icons.Default.CleaningServices, Palette.blue,
                if (n > 0) "Free ${Formatter.formatShortFileSize(activity, bytes)} now" else "Nothing to free right now",
                if (n > 0) "$n items, all safe on the server" else "Everything old is already off the phone", enabled = n > 0) { runSmartDelete(); tick++ }
            NavRow(Icons.Default.Shield, Palette.muted, "How it stays safe", if (explainDelete) null else "Tap to read") { explainDelete = !explainDelete }
            if (explainDelete) Text("BipPic removes from this phone only what the server confirms it holds, checked file by file right " +
                "before removing. If the server can't be reached, nothing is removed. Always kept: favourites and the last 30 days. " +
                "Removed items stay in Android's trash for 30 days.", style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                modifier = Modifier.padding(start = 68.dp, end = Gold.s4, bottom = Gold.s4))
        }

        Group("Smart download", footer = "At home, on Wi-Fi and charging, BipPic keeps sharp copies of upcoming memories, recent " +
            "moments and favourites, so old photos open instantly even without signal.") {
            ToggleRow(Icons.Default.Download, Palette.blue, "Keep ready what I'll want to see", "Ready now: ${Formatter.formatShortFileSize(activity, used)}",
                smart.downloadOn) { saveSmart(smart.copy(downloadOn = it)) }
            if (smart.downloadOn) Column(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3), verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                Choice("Space for it", listOf(1, 2, 5, 10), smart.offlineBudgetGb, { "$it GB" }) { saveSmart(smart.copy(offlineBudgetGb = it)) }
                if (reasons.isNotEmpty()) Text(reasons.joinToString("  ·  ") { (why, c) -> "$why $c" },
                    style = MaterialTheme.typography.labelMedium, color = Palette.muted)
            }
        }

        Group("This phone") {
            NavRow(Icons.Default.Notifications, Palette.amber, "Notifications", "Choose which ones you get") {
                activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            }
            NavRow(Icons.Default.Dns, Palette.muted, "Server addresses", if (showAdvanced) null else "Advanced") { showAdvanced = !showAdvanced }
            if (showAdvanced) Column(Modifier.padding(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                OutlinedTextField(tailscale, { tailscale = it }, label = { Text("Private link (tried first)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(internet, { internet = it }, label = { Text("Internet") }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    runCatching {
                        immich.tailscaleUrl = tailscale
                        immich.internetUrls = internet.split(" ", ",", "\n").filter { it.isNotBlank() }
                    }
                    tick++
                }) { Text("Save and test") }
            }
            NavRow(Icons.AutoMirrored.Filled.Logout, Color(0xFFFF8A80), "Sign out of this phone", null, danger = true) { confirmSignOut = true }
        }

        Text("BipPic ${BuildConfigInfo.versionName(activity)}  ·  your photos live on your family server",
            style = MaterialTheme.typography.labelMedium, color = Palette.muted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(Gold.s5))
        Spacer(Modifier.height(Gold.s6))
    }
    }
    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        title = { Text("Sign out?") },
        text = { Text("Your photos stay on your server and on this phone. Backup stops until you sign in again.") },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; immich.signOut(); onSignedOut() }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
    )
}

/** A titled group of rows on one card, like a well-kept settings page. */
@Composable
private fun Group(title: String, footer: String? = null, content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.muted,
            letterSpacing = 1.5.sp, modifier = Modifier.padding(start = Gold.s4, bottom = Gold.s3))
        Column(Modifier.fillMaxWidth().clip(Gold.large).background(Palette.card)) { content() }
        footer?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                modifier = Modifier.padding(start = Gold.s4, end = Gold.s4, top = Gold.s3))
        }
    }
}

/** A coloured rounded square with an icon: each row recognisable at a glance. */
@Composable
private fun Badge(icon: ImageVector, tint: Color) {
    Box(Modifier.size(34.dp).clip(Gold.medium).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun NavRow(icon: ImageVector, tint: Color, title: String, sub: String?, enabled: Boolean = true, danger: Boolean = false,
                   onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = Gold.s4, vertical = Gold.s4)
        .graphicsLayer { alpha = if (enabled) 1f else 0.5f }, verticalAlignment = Alignment.CenterVertically) {
        Badge(icon, tint)
        Column(Modifier.weight(1f).padding(start = Gold.s4)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) tint else Palette.text)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2) }
        }
        if (!danger) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.muted)
    }
}

@Composable
private fun ToggleRow(icon: ImageVector, tint: Color, title: String, sub: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = Gold.s4, vertical = Gold.s3),
        verticalAlignment = Alignment.CenterVertically) {
        Badge(icon, tint)
        Column(Modifier.weight(1f).padding(start = Gold.s4)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
        }
        Switch(on, onChange)
    }
}

/** One number at a glance at the top of Settings. */
@Composable
private fun Glance(icon: ImageVector, value: String, label: String, tint: Color, modifier: Modifier) {
    Column(modifier.clip(Gold.large).background(Palette.card).padding(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s2)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 1)
    }
}

@Composable
private fun <T> Choice(label: String, options: List<T>, value: T, text: (T) -> String, onPick: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Palette.chip).padding(Gold.s1)) {
            options.forEach { o ->
                val sel = o == value
                Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(if (sel) Palette.blue else Color.Transparent)
                    .clickable { onPick(o) }.padding(vertical = Gold.s3), contentAlignment = Alignment.Center) {
                    Text(text(o), style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (sel) Palette.ground else Palette.text)
                }
            }
        }
    }
}
