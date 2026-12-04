package app.bippic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.BuildConfig
import app.bippic.app.PrivacyWords.Line
import app.bippic.app.PrivacyWords.Tone
import app.bippic.backup.BackupRules
import app.bippic.backup.Status
import app.bippic.immich.Family
import app.bippic.immich.HomePin
import app.bippic.immich.Immich
import app.bippic.library.Library
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Privacy check (owner, 2026-12-01): one calm screen that answers "where do I stand?" in plain words, with a
 * clear action next to each line. Facts from the family server (GET /family/privacy: read only, the same rules
 * as the screens it sums up) and from this phone. Both builds; the circles parts (Friends, links for Others)
 * only when this build and the server have circles. Kids see a simple version: backup, and "Ask a parent".
 */

/** The server's facts, or null when it can't be reached (or is older): the screen then shows this phone's. */
private sealed interface Loaded {
    data object Loading : Loaded
    data class Done(val report: PrivacyWords.Report?, val failed: Boolean) : Loaded
}

private suspend fun loadReport(family: Family): Loaded = withContext(Dispatchers.IO) {
    runCatching { family.privacy() }.fold({ Loaded.Done(it, false) }, { Loaded.Done(null, true) })
}

/** The circles parts are shown only when this build and the server both have circles. */
private fun outsideOf(r: PrivacyWords.Report?): PrivacyWords.Outside? = r?.outside?.takeIf { BuildConfig.CIRCLES && r.circles }

@Composable
fun PrivacyCheckScreen(onBack: () -> Unit, onFamily: () -> Unit, onSettings: () -> Unit, onFrames: () -> Unit = onFamily) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val immich = remember { Immich.get(context) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var showOutside by remember { mutableStateOf(false) }
    var confirmStopAll by remember { mutableStateOf(false) }
    var confirmWebOut by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val loaded by produceState<Loaded>(Loaded.Loading, tick) { value = loadReport(family) }
    val backup = remember(tick) { Status.settings(context) }
    val firstQuestion = remember(tick) { Status.firstChoicePending(context) }
    val folders by produceState("", tick) {
        value = withContext(Dispatchers.IO) {
            runCatching { BackupRules.summary(LibraryDb.get(context).folders(), Status.folders(context)) }.getOrDefault("Camera")
        }
    }
    val waiting by produceState(0, tick) {
        value = withContext(Dispatchers.IO) { runCatching { Library.waiting(context, Status.rules(context)).size }.getOrDefault(0) }
    }
    val urls = remember(tick) { listOf(immich.tailscaleUrl) + immich.internetUrls }
    val pinnedHost = remember(tick) { urls.firstOrNull { HomePin.pinForUrl(it) != null }?.let { HomePin.hostOf(it) } }
    val now = System.currentTimeMillis() / 1000

    val done = loaded as? Loaded.Done
    val report = done?.report
    val kid = report?.role?.let { it == "kid" } ?: family.isKid
    val admin = report?.role?.let { it == "admin" } ?: family.isAdmin
    val circles = BuildConfig.CIRCLES && report?.circles == true
    val outside = outsideOf(report)

    fun act(line: Line) {
        when (line.key) {
            "links", "friends" -> showOutside = true
            "stop_all" -> confirmStopAll = true
            "family", "pending", "kid_phones" -> onFamily()
            "frames" -> onFrames()
            "backup" -> onSettings()
            "retry" -> tick++
            "web" -> confirmWebOut = true
        }
    }

    Column(Modifier.fillMaxSize().background(Palette.ground)) {
        PageHeader("Privacy check", onBack, sub = "Where you stand, in plain words")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            // The one answer at the top.
            if (done == null) Box(Modifier.fillMaxWidth().padding(Gold.s6), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else SummaryCard(when {
                kid -> PrivacyWords.summary(null, kid = true)
                done.failed && BuildConfig.CIRCLES ->
                    PrivacyWords.Summary(Tone.NOTE, "Couldn't check your server", "Below is what this phone knows. Try again in a moment.")
                else -> PrivacyWords.summary(outside, kid = false)
            })
            message?.let { Text(it, color = Palette.blue, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = Gold.s5, vertical = Gold.s2)) }
            if (done?.failed == true) Section("Your server", listOf(
                Line("retry", Tone.NOTE, "Couldn't reach your family server just now, so some parts are missing.", "Try again")), ::act)

            if (kid) {
                Section("This phone", PrivacyWords.backupLines(backup.auto, firstQuestion, folders, waiting, backup.wifiOnly,
                    backup.mobilePhotos), ::act)
                Section("Sharing", listOf(PrivacyWords.askAParent, PrivacyWords.digestLine), ::act)
                report?.web?.takeIf { it > 0 }?.let { Section("Signing in", listOf(PrivacyWords.webLine(it)), ::act) }
            } else {
                // 1. Outside the family (circles).
                if (outside != null) Section("Outside the family", PrivacyWords.outsideLines(outside, now), ::act)
                // 2. Who's in your circles.
                report?.let { Section(if (circles) "Who's in your circles" else "Your family",
                    PrivacyWords.peopleLines(it.people, admin, circles) + PrivacyWords.digestLine, ::act) }
                // 3. This phone.
                Section("This phone", PrivacyWords.backupLines(backup.auto, firstQuestion, folders, waiting, backup.wifiOnly,
                    backup.mobilePhotos), ::act)
                // 4. How your server is reached (this phone's ways; the server's own address says if links are possible).
                val kinds = PrivacyWords.accessKinds(urls, pinnedHost).ifEmpty { listOfNotNull(report?.server?.access) }
                val reached = kinds.map { PrivacyWords.accessLine(it, pinned = it == "home_wifi" && pinnedHost != null) } +
                    listOfNotNull(report?.server?.takeIf { circles }?.let { PrivacyWords.outsideLinksLine(it.outsideLinks) })
                if (reached.isNotEmpty()) Section("How your server is reached", reached, ::act)
                // 5. Signing in.
                Section("Signing in", listOf(PrivacyWords.signInLine(immich.signInMethod, immich.userName), PrivacyWords.keyLine) +
                    listOfNotNull(report?.web?.let { PrivacyWords.webLine(it) }), ::act)
            }
            Text("This check only reads. Nothing is changed unless you tap a button.",
                style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                modifier = Modifier.fillMaxWidth().padding(Gold.s5))
            Spacer(Modifier.height(Gold.s6))
        }
    }

    if (showOutside) SharedOutsideScreen(onClose = { showOutside = false; tick++ })
    if (confirmWebOut) WebBrowsersDialog(family, onDone = { said -> confirmWebOut = false; said?.let { message = it }; tick++ })
    if (confirmStopAll) AlertDialog(
        onDismissRequest = { confirmStopAll = false },
        title = { Text("Stop all outside shares?") },
        text = { Text((if (admin) "Every link anyone in the family made" else "Every link you made") +
            " and everything shared with friends stop now, and the copies on your server are deleted. Your photos stay in BipPic.") },
        confirmButton = {
            TextButton(onClick = {
                confirmStopAll = false
                scope.launch {
                    message = runCatching { withContext(Dispatchers.IO) { family.stopAllLinks() + family.stopAllFriendsShares() } }
                        .fold({ n -> if (n == 1) "Stopped 1 share." else "Stopped $n shares." }, { it.message ?: "Couldn't reach the server" })
                    tick++
                }
            }) { Text("Stop all", color = StopAllRed) }
        },
        dismissButton = { TextButton(onClick = { confirmStopAll = false }) { Text("Cancel") } },
    )
}

private val StopAllRed = Color(0xFFFF6B6B)

private fun toneColor(t: Tone): Color = when (t) {
    Tone.GOOD -> Palette.green
    Tone.NOTE -> Palette.amber
    Tone.ACT -> Palette.blue
}

private fun iconOf(key: String): ImageVector = when (key) {
    "outside" -> Icons.Default.VerifiedUser
    "links", "outside_links" -> Icons.Default.Link
    "friends", "friends_count" -> Icons.Default.Group
    "stop_all" -> Icons.Default.Block
    "family" -> Icons.Default.Groups
    "pending" -> Icons.Default.PersonAdd
    "kid_phones" -> Icons.Default.PhoneAndroid
    "backup" -> Icons.Default.CloudUpload
    "waiting" -> Icons.Default.CloudDone
    "network" -> Icons.Default.Wifi
    "delete" -> Icons.Default.Shield
    "access" -> Icons.Default.Router
    "sign_in" -> Icons.Default.Key
    "key" -> Icons.Default.Lock
    "ask_parent" -> Icons.Default.FamilyRestroom
    "retry" -> Icons.Default.CloudOff
    "digest" -> Icons.Default.AutoAwesome
    "web" -> Icons.Default.Language
    else -> Icons.Default.Info
}

@Composable
private fun SummaryCard(s: PrivacyWords.Summary) {
    val tint = toneColor(s.tone)
    Row(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3).fillMaxWidth().clip(Gold.large)
        .background(tint.copy(alpha = 0.12f)).padding(Gold.s5), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(55.dp).clip(CircleShape).background(tint.copy(alpha = 0.22f)), contentAlignment = Alignment.Center) {
            Icon(if (s.tone == Tone.GOOD) Icons.Default.VerifiedUser else Icons.Default.Public, null, tint = tint, modifier = Modifier.size(30.dp))
        }
        Column(Modifier.weight(1f).padding(start = Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
            Text(s.title, style = MaterialTheme.typography.titleLarge, color = tint)
            Text(s.text, style = MaterialTheme.typography.bodyMedium, color = Palette.text)
        }
    }
}

@Composable
private fun Section(title: String, lines: List<Line>, onAction: (Line) -> Unit) {
    if (lines.isEmpty()) return
    Column(Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.muted, letterSpacing = 1.5.sp,
            modifier = Modifier.padding(start = Gold.s4, bottom = Gold.s3).semantics { heading() })
        Column(Modifier.fillMaxWidth().clip(Gold.large).background(Palette.card)) {
            lines.forEach { LineRow(it, onAction) }
        }
    }
}

@Composable
private fun LineRow(line: Line, onAction: (Line) -> Unit) {
    val tint = toneColor(line.tone)
    Row(Modifier.fillMaxWidth().padding(horizontal = Gold.s4, vertical = Gold.s3), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(Gold.medium).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(iconOf(line.key), null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Text(line.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(horizontal = Gold.s4))
        line.action?.let { a ->
            TextButton(onClick = { onAction(line) }) {
                Text(a, color = if (line.key == "stop_all") StopAllRed else Palette.blue)
            }
        }
    }
}

/**
 * The small line at the top of Settings and on the sharing screens: "Privacy check · All private" (green) or
 * "Privacy check · 2 things shared outside the family" (amber). Tapping opens the Privacy check.
 */
@Composable
fun PrivacyCheckLine(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val loaded by produceState<Loaded>(Loaded.Loading) { value = loadReport(family) }
    val done = loaded as? Loaded.Done
    val kid = done?.report?.role?.let { it == "kid" } ?: family.isKid
    val summary = when {
        done == null -> null
        done.failed -> null
        else -> PrivacyWords.summary(outsideOf(done.report), kid)
    }
    val tint = summary?.let { toneColor(it.tone) } ?: Palette.muted
    Row(modifier.fillMaxWidth().clip(Gold.large).background(Palette.card).clickable(onClick = onOpen).padding(Gold.s4),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(Gold.medium).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.VerifiedUser, null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(start = Gold.s4)) {
            Text("Privacy check", style = MaterialTheme.typography.bodyLarge)
            Text(summary?.title ?: "Where you stand, in plain words", style = MaterialTheme.typography.bodySmall,
                color = if (summary == null) Palette.muted else tint, maxLines = 1)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.muted)
    }
}


/**
 * The browsers signed in to the web viewer as you (owner, 2026-12-04: "I cannot sign out one browser"): each with
 * when it signed in and was last used, and its own Sign out; Sign out all below. Nothing happens to the photos.
 */
@Composable
private fun WebBrowsersDialog(family: Family, onDone: (String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var said by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val list by produceState<List<Family.WebBrowser>?>(null, tick) {
        value = withContext(Dispatchers.IO) { runCatching { family.webBrowsers() }.getOrNull() }
    }
    fun run(what: () -> String) {
        busy = true
        scope.launch {
            said = runCatching { withContext(Dispatchers.IO) { what() } }.getOrElse { it.message ?: "Couldn't reach the server" }
            busy = false; tick++
        }
    }
    AlertDialog(
        onDismissRequest = { onDone(said) },
        title = { Text("Browsers signed in as you") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                Text("Signing one out ends it there right away. This phone stays signed in, and nothing happens to your photos.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                val l = list
                when {
                    l == null -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    l.isEmpty() -> Text("No browser is signed in as you.", style = MaterialTheme.typography.bodyMedium)
                    else -> l.forEach { b ->
                        Row(Modifier.fillMaxWidth().clip(Gold.medium).background(Palette.chip).padding(Gold.s3),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(b.label, style = MaterialTheme.typography.bodyLarge)
                                Text("Signed in ${day(b.since)} · used ${ago(b.lastSeen)}",
                                    style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                            }
                            TextButton(enabled = !busy, onClick = { run { family.webSignOut(b.id); "Signed out ${b.label}." } }) {
                                Text("Sign out", color = StopAllRed)
                            }
                        }
                    }
                }
                said?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.blue) }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(said) }) { Text("Done") } },
        dismissButton = {
            if ((list?.size ?: 0) > 1) TextButton(enabled = !busy, onClick = {
                run { family.webSignOutAll().let { n -> if (n == 1) "Signed out 1 browser." else "Signed out $n browsers." } }
            }) { Text("Sign out all", color = StopAllRed) }
        },
    )
}

private fun day(sec: Long): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(sec * 1000))

private fun ago(sec: Long): String {
    val m = (System.currentTimeMillis() / 1000 - sec) / 60
    return when {
        m < 2 -> "just now"
        m < 60 -> "$m minutes ago"
        m < 60 * 24 -> (m / 60).let { h -> if (h == 1L) "1 hour ago" else "$h hours ago" }
        else -> (m / (60 * 24)).let { d -> if (d == 1L) "1 day ago" else "$d days ago" }
    }
}
