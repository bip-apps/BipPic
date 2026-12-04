package app.bippic.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoDelete
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.OfflineBolt
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.BuildConfigInfo
import app.bippic.MainActivity
import app.bippic.immich.HomePin
import app.bippic.backup.LibraryBackupWorker
import app.bippic.backup.Status
import app.bippic.immich.Immich
import app.bippic.library.LibraryDb
import app.bippic.storage.SmartStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AppSettings(activity: MainActivity, onBack: () -> Unit, freeUp: (List<app.bippic.library.LibraryDb.Local>) -> Unit, onSignedOut: () -> Unit,
                onFamily: () -> Unit = {}, onTour: () -> Unit = {}, onPrivacy: () -> Unit = {}) {
    val immich = remember { Immich.get(activity) }
    val progress by Status.progress.collectAsState()
    var backup by remember { mutableStateOf(Status.settings(activity)) }
    var tick by remember { mutableIntStateOf(0) }
    var chosenFolders by remember { mutableStateOf(Status.folders(activity)) }
    var pickFolders by remember { mutableStateOf(false) }
    val folderList by produceState(emptyList<app.bippic.backup.BackupRules.Folder>(), chosenFolders, tick) {
        value = withContext(Dispatchers.IO) { runCatching { LibraryDb.get(activity).folders() }.getOrDefault(emptyList()) }
    }
    val waitingHere by produceState(0, backup, chosenFolders, progress, tick) {
        value = withContext(Dispatchers.IO) { runCatching { app.bippic.library.Library.waiting(activity, Status.rules(activity)).size }.getOrDefault(0) }
    }
    fun saveBackup(s: Status.Settings) { backup = s; Status.saveSettings(activity, s); LibraryBackupWorker.schedule(activity) }
    var smart by remember { mutableStateOf(SmartStorage.settings(activity)) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmForgetPin by remember { mutableStateOf(false) }
    var tvMessage by remember { mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tailscale by remember { mutableStateOf(immich.tailscaleUrl) }
    var internet by remember { mutableStateOf(immich.internetUrls.joinToString(" ")) }

    val candidates by produceState(0 to 0L, smart, tick) {
        value = withContext(Dispatchers.IO) { SmartStorage.reviewCandidates(activity, true, 30).let { it.size to it.sumOf { l -> l.size } } }
    }
    val offline by produceState(0L to emptyList<Pair<String, Int>>(), tick) {
        value = withContext(Dispatchers.IO) { LibraryDb.get(activity).let { it.offlineBytes() to it.offlineReasons() } }
    }
    val path by produceState<Immich.Path?>(null, tick) { value = withContext(Dispatchers.IO) { immich.route(force = true)?.path } }
    fun saveSmart(s: SmartStorage.Settings) { smart = s; SmartStorage.save(activity, s) }

    val family = remember { app.bippic.immich.Family.get(activity) }
    var showAdvanced by remember { mutableStateOf(false) }
    var digestNote by remember { mutableStateOf(app.bippic.immich.Digest.noteOn(activity)) }
    var explainDelete by remember { mutableStateOf(false) }
    var showFreeUp by remember { mutableStateOf(false) }
    if (showFreeUp) FreeUpSpaceScreen(activity, onClose = { showFreeUp = false; tick++ }) { approved -> freeUp(approved) }
    var showOutside by remember { mutableStateOf(false) }
    var showWeb by remember { mutableStateOf(false) }
    if (showWeb) WebViewerDialog(family.webViewerUrl, onDone = { showWeb = false })
    if (showOutside) SharedOutsideScreen(onClose = { showOutside = false }, onPrivacy = { showOutside = false; onPrivacy() })

    val (n, bytes) = candidates
    val (used, reasons) = offline
    var pageName by rememberSaveable { mutableStateOf<String?>(null) }
    val page = pageName?.let { n -> SettingsPage.entries.firstOrNull { it.name == n } }
    BackHandler(enabled = page != null) { pageName = null }
    var query by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().background(Palette.ground).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = Gold.s2, top = Gold.s2, end = Gold.s4, bottom = Gold.s2),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (page != null) pageName = null else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(page?.title ?: "Settings", style = MaterialTheme.typography.headlineMedium)
        }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
      when (page) {
      null -> {
        // ---- "where do I stand?" first: the Privacy check, with its one-line answer
        PrivacyCheckLine(onPrivacy, Modifier.padding(horizontal = Gold.s4, vertical = Gold.s2))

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

        // ---- find a setting by name ("backup", "TV", "web")
        OutlinedTextField(query, { query = it.take(40) }, singleLine = true,
            placeholder = { Text("Search settings (backup, TV, web, space…)") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = Gold.s4, vertical = Gold.s2))
        val found = searchSettings(query, family.isKid)
        if (query.isNotBlank()) Group("Found") {
            if (found.isEmpty()) Text("Nothing called \"$query\". Try another word, or open a page below.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.muted, modifier = Modifier.padding(Gold.s4))
            found.forEach { e ->
                NavRow(e.page.icon, e.page.tint, e.label, "In ${e.page.title}") { query = ""; pageName = e.page.name }
            }
        }

        Group("Settings") {
            SettingsPage.entries.forEach { p ->
                val sub = when (p) {
                    SettingsPage.PRIVACY -> "Privacy check, other devices, sign out"
                    SettingsPage.BACKUP -> when {
                        !backup.auto -> "Automatic backup is off"
                        progress.error != null -> "Paused: ${progress.error}"
                        progress.pending > 0 -> "${progress.pending} waiting"
                        else -> "On · everything chosen is safe"
                    }
                    SettingsPage.FAMILY -> if (family.isAdmin) "Members, invites, TV, weekly digest" else "Members, TV, weekly digest"
                    SettingsPage.SPACE -> if (n > 0) "${Formatter.formatShortFileSize(activity, bytes)} can be freed" else "Free up space, smart download"
                    SettingsPage.CONNECTION -> "Notifications, server addresses"
                    SettingsPage.HELP -> "Tour, version ${BuildConfigInfo.versionName(activity)}"
                }
                NavRow(p.icon, p.tint, p.title, sub) { pageName = p.name }
            }
        }
        Text("BipPic ${BuildConfigInfo.versionName(activity)}  ·  your photos live on your family server",
            style = MaterialTheme.typography.labelMedium, color = Palette.muted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(Gold.s5))
      }
      SettingsPage.PRIVACY -> {
        Group("Privacy") {
            NavRow(Icons.Default.Shield, Palette.green, "Privacy check", "What is shared outside the family, with whom, until when; signed-in browsers", onClick = onPrivacy)
            // The web viewer (/web): the family's photos on an iPhone or a computer, read only, each with their own passkey.
            NavRow(Icons.Default.Devices, Palette.blue, "Open on another device: web viewer",
                "For an iPhone or a computer: a link and a QR code") { showWeb = true }
            // Circles (public build): the links made for people outside the family, to see and stop.
            if (app.bippic.BuildConfig.CIRCLES && !family.isKid)
                NavRow(Icons.Default.Public, Palette.amber, "Shared outside the family", "Links: views, when they end, Stop") { showOutside = true }
        }
        Group("This phone") {
            NavRow(Icons.AutoMirrored.Filled.Logout, Color(0xFFFF8A80), "Sign out of this phone", null, danger = true) { confirmSignOut = true }
        }
      }
      SettingsPage.BACKUP -> {
        Group("Backup", footer = "$BACKUP_KEEPS Videos over 95 MB wait for the private link (the internet path can't take them).") {
            ToggleRow(Icons.Default.Sync, Palette.green, "Back up automatically",
                if (backup.auto) "New photos from the chosen folders, by themselves" else "Off: nothing is sent until you tap Back up now",
                backup.auto) { saveBackup(backup.copy(auto = it)) }
            // "Selected photos only" (Android 14+): BipPic sees just those, so folders can't be backed up whole.
            val limitedAccess = remember {
                android.os.Build.VERSION.SDK_INT >= 34 &&
                    androidx.core.content.ContextCompat.checkSelfPermission(activity, android.Manifest.permission.READ_MEDIA_IMAGES) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    androidx.core.content.ContextCompat.checkSelfPermission(activity, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            if (limitedAccess) NavRow(Icons.Default.Lock, Palette.amber, "BipPic can only see the photos you selected",
                "Tap to allow all photos, so whole folders can be backed up") {
                activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", activity.packageName, null)))
            }
            NavRow(Icons.Default.Folder, Palette.amber, "Folders to back up",
                app.bippic.backup.BackupRules.summary(folderList, chosenFolders)) { pickFolders = true }
            ToggleRow(Icons.Default.Videocam, Palette.blue, "Back up videos", if (backup.videos) "Photos and videos" else "Photos only",
                backup.videos) { saveBackup(backup.copy(videos = it)) }
            ToggleRow(Icons.Default.Event, Palette.blue, "Only photos taken from today on",
                if (backup.since > 0) "Since ${java.text.DateFormat.getDateInstance().format(java.util.Date(backup.since))}; older ones stay on the phone only"
                else "Older photos too", backup.since > 0) {
                saveBackup(backup.copy(since = if (it) app.bippic.backup.BackupRules.startOfDay(System.currentTimeMillis()) else 0L))
            }
            ToggleRow(Icons.Default.Wifi, Palette.blue, "Only on Wi-Fi", "Saves mobile data", backup.wifiOnly) {
                saveBackup(backup.copy(wifiOnly = it))
            }
            if (backup.wifiOnly) ToggleRow(Icons.Default.SignalCellularAlt, Palette.blue, "Use mobile data for photos",
                "Photos go right away; videos still wait for Wi-Fi", backup.mobilePhotos) { saveBackup(backup.copy(mobilePhotos = it)) }
            ToggleRow(Icons.Default.BatteryChargingFull, Palette.green, "Only while charging", "Saves battery", backup.chargingOnly) {
                saveBackup(backup.copy(chargingOnly = it))
            }
            NavRow(Icons.Default.CloudUpload, Palette.blue, "Back up now", when {
                progress.running && progress.pending > 0 -> "Backing up… ${progress.pending} left"
                progress.error != null -> "Paused: ${progress.error}"
                waitingHere > 0 -> "$waitingHere waiting in chosen folders"
                else -> "Everything chosen is on the server"
            }) { LibraryBackupWorker.runNow(activity, manual = true); tick++ }
        }

      }
      SettingsPage.FAMILY -> {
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
            ToggleRow(Icons.Default.AutoAwesome, Palette.amber, "Weekly family digest",
                if (digestNote) "A gentle note on Sunday evening: this week in your family" else "Off: no Sunday note (the card stays on the Family tab)",
                digestNote) { digestNote = it; app.bippic.immich.Digest.setNoteOn(activity, it) }
        }
        Group("Family TV") { Box(Modifier.padding(Gold.s4)) { FamilyTvSettings() } }

      }
      SettingsPage.SPACE -> {
        Group("Phone space") {
            NavRow(Icons.Default.CleaningServices, Palette.blue, "Free up space on this phone",
                if (n > 0) "${Formatter.formatShortFileSize(activity, bytes)} in $n items are safe on the server: review and choose"
                else "Nothing to free right now") { showFreeUp = true }
            NavRow(Icons.Default.Shield, Palette.muted, "How it stays safe", if (explainDelete) null else "Tap to read") { explainDelete = !explainDelete }
            if (explainDelete) Text("BipPic never removes anything by itself. You choose what to remove and approve it, " +
                "and that approval covers only those items, that time. Right before removing, BipPic checks each file with the " +
                "server; anything not confirmed stays. Removed items stay in Android's trash for 30 days.", style = MaterialTheme.typography.bodySmall, color = Palette.muted,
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

      }
      SettingsPage.CONNECTION -> {
        Group("Connection and notifications") {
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
            // "Home Wi-Fi only" server: say plainly how this phone trusts it, and let the pin be forgotten.
            val pin = remember(tick) { (listOf(immich.tailscaleUrl) + immich.internetUrls).firstNotNullOfOrNull { HomePin.pinForUrl(it) } }
            if (pin != null) NavRow(Icons.Default.Lock, Palette.muted, "Connection: Home (pinned certificate)",
                "Only this server's own certificate is trusted (${pin.take(16)}…). Tap to forget it") { confirmForgetPin = true }
        }
      }
      SettingsPage.HELP -> {
        Group("Help") {
            NavRow(Icons.AutoMirrored.Filled.HelpOutline, Palette.blue, "Show the tour again", "Three short pages on how BipPic works",
                onClick = onTour)
        }

        Text("BipPic ${BuildConfigInfo.versionName(activity)}  ·  your photos live on your family server",
            style = MaterialTheme.typography.labelMedium, color = Palette.muted, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(Gold.s5))
      }
      }
        Spacer(Modifier.height(Gold.s6))
    }
    }
    if (pickFolders) BackupFoldersDialog(
        title = "Folders to back up",
        intro = "Tick the folders BipPic should back up from this phone.",
        initial = chosenFolders,
        onSave = { ids -> Status.saveFolders(activity, ids); chosenFolders = ids; pickFolders = false; LibraryBackupWorker.schedule(activity) },
        onDismiss = { pickFolders = false },
    )
    if (confirmForgetPin) AlertDialog(
        onDismissRequest = { confirmForgetPin = false },
        title = { Text("Forget the certificate?") },
        text = { Text("BipPic will stop reaching your home server until you scan its QR code again " +
            "(the BipPic home installer shows it). Do this when the server got a new certificate.") },
        confirmButton = { TextButton(onClick = { confirmForgetPin = false; HomePin.forget(); tick++ }) { Text("Forget") } },
        dismissButton = { TextButton(onClick = { confirmForgetPin = false }) { Text("Cancel") } },
    )
    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        title = { Text("Sign out?") },
        text = { Text("Your photos stay on your server and on this phone. Backup stops until you sign in again.") },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; immich.signOut(); onSignedOut() }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
    )
}

/**
 * Settings pages (owner, 2026-12-04: "organize, make it easy"): a short list with what's set now, each opening a
 * short page; the Privacy check stays on top; a search box finds any option by name.
 */
private enum class SettingsPage(val title: String, val icon: ImageVector, val tint: Color) {
    PRIVACY("Privacy & security", Icons.Default.Shield, Palette.green),
    BACKUP("Backup", Icons.Default.CloudDone, Palette.blue),
    FAMILY("Family & TV", Icons.Default.Groups, Palette.amber),
    SPACE("Phone space", Icons.Default.PhoneAndroid, Palette.blue),
    CONNECTION("Connection & notifications", Icons.Default.Dns, Palette.muted),
    HELP("Help & about", Icons.AutoMirrored.Filled.HelpOutline, Palette.blue),
}

private class SettingsEntry(val label: String, val words: String, val page: SettingsPage, val kids: Boolean = true)

private val SETTINGS_INDEX = listOf(
    SettingsEntry("Privacy check", "privacy shared outside who what until stop safe security", SettingsPage.PRIVACY),
    SettingsEntry("Open on another device: web viewer", "web browser iphone computer pc link qr sign out browsers", SettingsPage.PRIVACY),
    SettingsEntry("Shared outside the family", "share links friends others stop", SettingsPage.PRIVACY, kids = false),
    SettingsEntry("Sign out of this phone", "sign out log out logout account", SettingsPage.PRIVACY),
    SettingsEntry("Back up automatically", "backup auto upload sync", SettingsPage.BACKUP),
    SettingsEntry("Folders to back up", "folders camera whatsapp screenshots", SettingsPage.BACKUP),
    SettingsEntry("Back up videos", "videos", SettingsPage.BACKUP),
    SettingsEntry("Only on Wi-Fi", "wifi mobile data", SettingsPage.BACKUP),
    SettingsEntry("Only while charging", "battery charging", SettingsPage.BACKUP),
    SettingsEntry("Back up now", "backup now upload", SettingsPage.BACKUP),
    SettingsEntry("Family members and invites", "family members invite approve people", SettingsPage.FAMILY),
    SettingsEntry("Link a TV", "tv television fire link scan", SettingsPage.FAMILY),
    SettingsEntry("Family TV", "tv screensaver frame slideshow", SettingsPage.FAMILY),
    SettingsEntry("Weekly family digest", "digest week sunday note", SettingsPage.FAMILY),
    SettingsEntry("Free up space on this phone", "space storage free delete clean", SettingsPage.SPACE),
    SettingsEntry("Smart download", "offline download ready memories", SettingsPage.SPACE),
    SettingsEntry("Notifications", "notifications alerts", SettingsPage.CONNECTION),
    SettingsEntry("Server addresses", "server address tailscale internet certificate connection", SettingsPage.CONNECTION),
    SettingsEntry("Show the tour again", "tour help how", SettingsPage.HELP),
)

private fun fold(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

/** Every typed word must start a word of the option's name, extra words or page ("fol" finds "Folders to back up"). */
private fun searchSettings(query: String, kid: Boolean): List<SettingsEntry> {
    val typed = fold(query).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    if (typed.isEmpty()) return emptyList()
    return SETTINGS_INDEX.filter { e ->
        (e.kids || !kid) && fold("${e.label} ${e.words} ${e.page.title}").split(Regex("[^\\p{L}\\p{N}]+"))
            .let { words -> typed.all { t -> words.any { it.startsWith(t) } } }
    }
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
