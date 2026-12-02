package app.bippic.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FamilyRestroom
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import app.bippic.BuildConfig
import app.bippic.immich.Family
import app.bippic.library.Images
import app.bippic.library.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/*
 * Circles (public apps, owner 2026-12-01): "Who can see this?" with three circles, Family, Friends and
 * Others, each saying in plain words what it allows. The SERVER applies the rules (bippic_server/circles.py);
 * the app only shows them and asks for the choices a circle allows (expiry, PIN, view limit).
 * The family build (BuildConfig.CIRCLES false) and a server without circles keep the old "Send to…" as is.
 */

/**
 * What "Send"/"Share" opens: the circles sheet when this build and the server have circles, else "Send to…".
 * [albumId]: a whole album (Friends then share the album itself, and its new photos can be added later).
 */
@Composable
fun WhoCanSeeSheet(items: List<Item>, title: String = "", albumId: String? = null, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    if (!BuildConfig.CIRCLES) { ShareWithSheet(items, onDismiss, onDone); return }
    val context = LocalContext.current
    var stage by remember { mutableStateOf("loading") }      // loading | choose | family | friends | others
    var circles by remember { mutableStateOf<List<Family.CircleInfo>>(emptyList()) }
    var made by remember { mutableStateOf<Family.OutsideLink?>(null) }
    LaunchedEffect(Unit) {
        val list = runCatching { withContext(Dispatchers.IO) { Family.get(context).circles() } }.getOrNull()
        if (list == null) stage = "family"                    // no circles on this server: Family, as before
        else { circles = list; stage = "choose" }
    }
    when (stage) {
        "family" -> ShareWithSheet(items, onDismiss, onDone)
        "choose" -> CirclesSheet(items, circles, onDismiss) { stage = it }
        "friends" -> FriendsSheet(items, title, albumId, circles.firstOrNull { it.name == "friends" }?.expiryChoices,
            onBack = { stage = "choose" }, onDismiss = onDismiss, onDone = onDone)
        "others" -> {
            val link = made
            if (link != null) LinkReadyDialog(link) { onDone(if (link.videosLeftOut > 0) "Link made · videos left out" else "Link made") }
            else OthersSheet(items, title, circles.firstOrNull { it.name == "others" }?.expiryChoices.orEmpty(),
                onBack = { stage = "choose" }, onDismiss = onDismiss) { made = it }
        }
    }
}

private fun circleIcon(name: String): Pair<ImageVector, Color> = when (name) {
    "family" -> Icons.Default.FamilyRestroom to Palette.blue
    "friends" -> Icons.Default.Group to Palette.green
    else -> Icons.Default.Public to Palette.amber
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CirclesSheet(items: List<Item>, circles: List<Family.CircleInfo>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val n = items.count { it.assetId != null }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Gold.s5, vertical = Gold.s3),
            verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
            Text("Who can see this?", style = MaterialTheme.typography.headlineSmall)
            Text(if (n == 1) "1 photo. Each circle has its own rules, applied by your server."
                else "$n photos and videos. Each circle has its own rules, applied by your server.",
                style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            circles.forEach { c ->
                val (icon, tint) = circleIcon(c.name)
                Row(Modifier.fillMaxWidth().clip(Gold.large).background(Palette.chip)
                    .clickable(enabled = c.available) { onPick(c.name) }.padding(Gold.s4)
                    .graphicsLayer { alpha = if (c.available) 1f else 0.6f },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).clip(Gold.medium).background(tint.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
                        Text(c.label, style = MaterialTheme.typography.titleMedium)
                        Text(c.summary.ifBlank { CircleWords.fallbackSummary[c.name].orEmpty() },
                            style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                        if (!c.available) c.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.amber) }
                    }
                }
            }
            Spacer(Modifier.height(Gold.s2))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OthersSheet(items: List<Item>, title: String, choices: List<Int>, onBack: () -> Unit, onDismiss: () -> Unit,
                        onMade: (Family.OutsideLink) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val expiries = choices.ifEmpty { listOf(1, 7, 30) }
    var days by remember { mutableIntStateOf(if (7 in expiries) 7 else expiries.first()) }
    var usePin by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var limitViews by remember { mutableStateOf(false) }
    var views by remember { mutableIntStateOf(3) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val photos = items.filter { it.assetId != null && !it.isVideo }
    val videos = items.count { it.assetId != null && it.isVideo }
    val notBackedUp = items.count { it.assetId == null }
    val pinOk = !usePin || (pin.isNotEmpty() && CircleWords.pinOk(pin))

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = Gold.s5, vertical = Gold.s3), verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the circles") }
                Text("Share with Others", style = MaterialTheme.typography.headlineSmall)
            }
            Text("A link for people outside the family. They see copies your server makes: smaller, with no location, " +
                "no camera details and no names of people. View only, no comments. The link stops working by itself.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
            if (videos > 0) Text(if (videos == 1) "1 video stays out: links have photos only for now."
                else "$videos videos stay out: links have photos only for now.", style = MaterialTheme.typography.bodySmall, color = Palette.amber)
            if (notBackedUp > 0) Text("$notBackedUp not backed up yet won't be in the link.", style = MaterialTheme.typography.bodySmall,
                color = Palette.amber)

            Choices("The link works for", expiries, days, { CircleWords.days(it) }) { days = it }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Ask for a PIN")
                    Text("Tell it to them separately", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
                Switch(usePin, { usePin = it })
            }
            if (usePin) OutlinedTextField(pin, { v -> pin = v.filter { it.isDigit() }.take(8) }, singleLine = true,
                label = { Text("PIN, 4 to 8 digits") }, isError = pin.isNotEmpty() && !CircleWords.pinOk(pin),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Limit how many times it opens")
                    Text("Then it stops, even before it expires", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
                Switch(limitViews, { limitViews = it })
            }
            if (limitViews) Choices("It can be opened", listOf(1, 3, 10), views, { if (it == 1) "Once" else "$it times" }) { views = it }

            error?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall) }
            Button(enabled = !busy && photos.isNotEmpty() && pinOk, modifier = Modifier.fillMaxWidth(), onClick = {
                scope.launch {
                    busy = true; error = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            Family.get(context).createOthersLink(photos.mapNotNull { it.assetId }, title, days,
                                pin.takeIf { usePin }, views.takeIf { limitViews })
                        }
                    }.onSuccess(onMade).onFailure { error = it.message ?: "Couldn't reach the server" }
                    busy = false
                }
            }) {
                Text(when {
                    busy -> "Making the copies…"
                    photos.isEmpty() -> "No photo to share"
                    photos.size == 1 -> "Make a link for 1 photo"
                    else -> "Make a link for ${photos.size} photos"
                })
            }
        }
    }
}

/**
 * "Share with Friends": the server makes large copies (2048 px) with the town as a caption, no GPS, no camera
 * details, no faces or names; view only unless downloads are allowed; likes and short comments; optional expiry.
 * For all friends (also those who join later) or chosen friends. Own photos only, no videos for now.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FriendsSheet(items: List<Item>, title: String, albumId: String?, choices: List<Int>?, onBack: () -> Unit,
                         onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val family = remember { Family.get(context) }
    val friends by produceState<List<Family.FriendInfo>?>(null) {
        value = runCatching { withContext(Dispatchers.IO) { family.friends() } }.getOrDefault(emptyList())
    }
    // "Never" plus the server's choices (it also allows 1 day; 7, 30 and 90 are enough here).
    val expiries: List<Int?> = listOf<Int?>(null) + (choices ?: listOf(7, 30, 90)).filter { it in listOf(7, 30, 90) }
    var days by remember { mutableStateOf<Int?>(null) }
    var everyone by remember { mutableStateOf(true) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var download by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val photos = items.filter { it.assetId != null && !it.isVideo }
    val videos = items.count { it.assetId != null && it.isVideo }
    val list = friends.orEmpty()
    val ready = !busy && list.isNotEmpty() && (albumId != null || photos.isNotEmpty()) && (everyone || chosen.isNotEmpty())

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Palette.card) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal = Gold.s5, vertical = Gold.s3), verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to the circles") }
                Text("Share with Friends", style = MaterialTheme.typography.headlineSmall)
            }
            Text("Friends see large copies your server makes: the date and the town, no exact place, no camera details, " +
                "no names of people. They can like and comment. Only your own photos; never the originals.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.muted)
            if (albumId != null) Text("The album \"${title.ifBlank { "Album" }}\": your photos in it. Add its new photos later " +
                "with Update, in Settings > Shared outside the family.", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            if (videos > 0) Text(if (videos == 1) "1 video stays out: photos only for now." else "$videos videos stay out: photos only for now.",
                style = MaterialTheme.typography.bodySmall, color = Palette.amber)
            when {
                friends == null -> CircularProgressIndicator()
                list.isEmpty() -> Text("No friends yet. Invite one: Family > Members > Invite > Friend.",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.amber)
                else -> {
                    Choices("Who", listOf(true, false), everyone, { if (it) "All friends" else "Choose" }) { everyone = it }
                    if (!everyone) list.forEach { f ->
                        Row(Modifier.fillMaxWidth().clickable { chosen = if (f.id in chosen) chosen - f.id else chosen + f.id },
                            verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Checkbox(f.id in chosen, { chosen = if (it) chosen + f.id else chosen - f.id })
                            Text(f.name)
                        }
                    }
                }
            }
            Choices("Until", expiries, days, { CircleWords.expiry(it) }) { days = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow downloads")
                    Text("Off: view only in BipPic", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
                Switch(download, { download = it })
            }
            error?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall) }
            Button(enabled = ready, modifier = Modifier.fillMaxWidth(), onClick = {
                scope.launch {
                    busy = true; error = null
                    runCatching {
                        withContext(Dispatchers.IO) {
                            family.shareWithFriends(photos.mapNotNull { it.assetId }, albumId, title,
                                if (everyone) null else chosen.toList(), days, download)
                        }
                    }.onSuccess(onDone).onFailure { error = it.message ?: "Couldn't reach the server" }
                    busy = false
                }
            }) {
                Text(when {
                    busy -> "Making the copies…"
                    albumId != null -> "Share the album with friends"
                    photos.isEmpty() -> "No photo to share"
                    photos.size == 1 -> "Share 1 photo with friends"
                    else -> "Share ${photos.size} photos with friends"
                })
            }
        }
    }
}

@Composable
private fun <T> Choices(label: String, options: List<T>, value: T, text: (T) -> String, onPick: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
        Row(Modifier.fillMaxWidth().clip(Gold.pill).background(Palette.chip).padding(Gold.s1)) {
            options.forEach { o ->
                val sel = o == value
                Box(Modifier.weight(1f).clip(Gold.pill).background(if (sel) Palette.blue else Color.Transparent)
                    .clickable { onPick(o) }.padding(vertical = Gold.s3), contentAlignment = Alignment.Center) {
                    Text(text(o), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, color = if (sel) Palette.ground else Palette.text)
                }
            }
        }
    }
}

private fun dateOf(seconds: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(seconds * 1000))
private fun dateTimeOf(seconds: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(seconds * 1000))

/** The new link: its QR code, Copy, Send. Shown once after making it (and again from "Shared outside the family"). */
@Composable
fun LinkReadyDialog(l: Family.OutsideLink, onDone: () -> Unit) {
    val context = LocalContext.current
    val link = l.link ?: return
    val qr = remember(link) { BarcodeEncoder().encodeBitmap(link, BarcodeFormat.QR_CODE, 900, 900) }
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Your link is ready") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Gold.s3)) {
                LinkQr(qr)
                Text(buildString {
                    append(if (l.count == 1) "Anyone with this link can see this photo" else "Anyone with this link can see these ${l.count} photos")
                    append(" until ${dateOf(l.expiresAt)}: smaller copies, no location, view only.")
                    if (l.pin) append(" They also need the PIN: tell it to them separately.")
                    l.viewLimit?.let { append(if (it == 1) " It opens once." else " It opens $it times.") }
                    if (l.videosLeftOut > 0) append(" Videos were left out.")
                    append(" Stop it any time in Settings > Shared outside the family.")
                }, style = MaterialTheme.typography.bodySmall)
                Text(if (copied) "Copied" else link, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 2)
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
        dismissButton = {
            Row {
                TextButton(onClick = { copy(context, link); copied = true }) { Text("Copy") }
                TextButton(onClick = {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(Intent.EXTRA_TEXT, link)
                    }, "Send the link"))
                }) { Text("Send") }
            }
        },
    )
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java)
    val clip = ClipData.newPlainText("BipPic link", text)
    // Android 13+: don't show the link in the clipboard preview (it opens the photos).
    clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    cm?.setPrimaryClip(clip)
}

@Composable
private fun LinkQr(bmp: Bitmap) {
    Box(Modifier.size(240.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
        Image(bmp.asImageBitmap(), "QR code of the link", Modifier.fillMaxSize())
    }
}

/**
 * Settings > "Shared outside the family": every link made for people outside the family (the admin sees
 * the whole family's), with how often it was opened, when it ends, its log, Stop, and "Stop all".
 */
@Composable
fun SharedOutsideScreen(onClose: () -> Unit, onPrivacy: (() -> Unit)? = null) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    var stopOne by remember { mutableStateOf<Family.OutsideLink?>(null) }
    var showQr by remember { mutableStateOf<Family.OutsideLink?>(null) }
    var showLog by remember { mutableStateOf<Family.OutsideLink?>(null) }
    val links by produceState<List<Family.OutsideLink>?>(null, tick) {
        value = runCatching { withContext(Dispatchers.IO) { family.outsideLinks() } }
            .onFailure { error = it.message }.getOrDefault(emptyList())
    }
    // Shared with Friends (circles step 2): albums and photos, who saw them, likes and comments.
    val friendShares by produceState<List<Family.FriendsShare>>(emptyList(), tick) {
        value = runCatching { withContext(Dispatchers.IO) { family.friendsShares() } }.getOrDefault(emptyList())
    }
    var stopShare by remember { mutableStateOf<Family.FriendsShare?>(null) }
    var showActivity by remember { mutableStateOf<Family.FriendsShare?>(null) }
    fun act(block: () -> Unit) = scope.launch {
        runCatching { withContext(Dispatchers.IO) { block() } }.onFailure { error = it.message ?: "Couldn't reach the server" }
        tick++
    }
    val now = System.currentTimeMillis() / 1000
    val me = remember { app.bippic.immich.Immich.get(context).userName }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Palette.ground).statusBarsPadding().navigationBarsPadding()) {
            PageHeader("Shared outside the family", onClose, sub = "With friends, and links for anyone else")
            val list = links
            val live = list.orEmpty().filter { it.live }
            val ended = list.orEmpty().filter { !it.live }
            val friendsLive = friendShares.filter { it.live }
            Text("Friends see large copies with the town only. Links show smaller copies with no location, view only, and " +
                "stop by themselves. Never the originals.",
                style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.padding(horizontal = Gold.s5))
            // Everything else about where you stand (family, this phone, your server) is one tap away.
            if (onPrivacy != null) PrivacyCheckLine(onPrivacy, Modifier.padding(horizontal = Gold.s4, vertical = Gold.s3))
            error?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = Gold.s5, vertical = Gold.s2)) }
            when {
                list == null -> Box(Modifier.fillMaxWidth().padding(Gold.s6), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                list.isEmpty() && friendShares.isEmpty() -> Text("Nothing shared outside the family. To share, select photos, " +
                    "tap Share, then Friends or Others.", color = Palette.muted, modifier = Modifier.padding(Gold.s5))
                else -> LazyColumn(Modifier.weight(1f).padding(top = Gold.s3)) {
                    if (friendShares.isNotEmpty()) item {
                        Text("FRIENDS", style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                            modifier = Modifier.padding(start = Gold.s5, top = Gold.s2, bottom = Gold.s2))
                    }
                    items(friendShares, key = { "f" + it.id }) { s ->
                        FriendsShareRow(s, now, mine = s.by.isBlank() || s.by == me, onActivity = { showActivity = s },
                            onUpdate = { act { family.updateFriendsShare(s.id) } }, onStop = { stopShare = s })
                    }
                    if (list.isNotEmpty() && friendShares.isNotEmpty()) item {
                        Text("LINKS", style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                            modifier = Modifier.padding(start = Gold.s5, top = Gold.s5, bottom = Gold.s2))
                    }
                    items(live, key = { it.id }) { l ->
                        LinkRow(l, now, mine = l.by.isBlank() || l.by == me,
                            onQr = { showQr = l }, onLog = { showLog = l }, onStop = { stopOne = l })
                    }
                    if (ended.isNotEmpty()) item {
                        Text("ENDED", style = MaterialTheme.typography.labelMedium, color = Palette.muted,
                            modifier = Modifier.padding(start = Gold.s5, top = Gold.s5, bottom = Gold.s2))
                    }
                    items(ended, key = { it.id }) { l ->
                        LinkRow(l, now, mine = l.by.isBlank() || l.by == me, onQr = null, onLog = { showLog = l }, onStop = null)
                    }
                }
            }
            if (list.isNullOrEmpty() && friendShares.isEmpty()) Spacer(Modifier.weight(1f))
            if (live.isNotEmpty() || friendsLive.isNotEmpty()) Button(onClick = { confirmAll = true },
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = StopRed, contentColor = Palette.ground),
                modifier = Modifier.fillMaxWidth().padding(Gold.s5)) {
                Text(if (family.isAdmin) "Stop all outside shares (whole family)" else "Stop all outside shares")
            }
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Stop all outside shares?") },
        text = { Text((if (family.isAdmin) "Every link anyone in the family made" else "Every link you made") +
            " and everything shared with friends stop now, and the copies on your server are deleted. Your photos stay in BipPic.") },
        confirmButton = { TextButton(onClick = { confirmAll = false; act { family.stopAllLinks(); family.stopAllFriendsShares() } }) {
            Text("Stop all", color = StopRed) } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
    )
    stopOne?.let { l ->
        AlertDialog(
            onDismissRequest = { stopOne = null },
            title = { Text("Stop this link?") },
            text = { Text("It stops working now and its copies are deleted from your server. Your photos stay in BipPic.") },
            confirmButton = { TextButton(onClick = { stopOne = null; act { family.stopLink(l.id) } }) { Text("Stop", color = StopRed) } },
            dismissButton = { TextButton(onClick = { stopOne = null }) { Text("Cancel") } },
        )
    }
    showQr?.let { l -> LinkReadyDialog(l) { showQr = null } }
    showLog?.let { l -> LinkLogDialog(l) { showLog = null } }
    stopShare?.let { s ->
        AlertDialog(
            onDismissRequest = { stopShare = null },
            title = { Text("Stop sharing with friends?") },
            text = { Text("Friends can't see it any more, and its copies, likes and comments are deleted from your server. " +
                "Your photos stay in BipPic.") },
            confirmButton = { TextButton(onClick = { stopShare = null; act { family.stopFriendsShare(s.id) } }) { Text("Stop", color = StopRed) } },
            dismissButton = { TextButton(onClick = { stopShare = null }) { Text("Cancel") } },
        )
    }
    showActivity?.let { s -> FriendsActivityDialog(s) { showActivity = null } }
}

@Composable
private fun FriendsShareRow(s: Family.FriendsShare, now: Long, mine: Boolean, onActivity: () -> Unit, onUpdate: () -> Unit,
                            onStop: () -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = Gold.s4, vertical = Gold.s2).clip(Gold.large).background(Palette.card)
        .padding(Gold.s4).graphicsLayer { alpha = if (s.live) 1f else 0.6f }, verticalAlignment = Alignment.CenterVertically) {
        val cover by produceState<File?>(null, s.cover) {
            value = s.cover?.takeIf { mine }?.let { runCatching { Images.thumbnail(context, it) }.getOrNull() }
        }
        Box(Modifier.size(55.dp).clip(Gold.medium).background(Palette.tile)) {
            cover?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f).padding(start = Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
            Text(s.title.ifBlank { if (s.count == 1) "1 photo" else "${s.count} photos" }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(CircleWords.audience(s.everyone, s.to) + (if (s.download) " · downloads allowed" else " · view only"),
                style = MaterialTheme.typography.labelSmall, color = Palette.green, maxLines = 1)
            Text(CircleWords.friendsStatus(s.state, s.views.map { it.name }, s.likes, s.comments, s.expiresAt, now),
                style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2)
            if (!mine && s.by.isNotBlank()) Text("by ${s.by}", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(Gold.s1)) {
                TextButton(onClick = onActivity) { Text("Activity") }
                if (s.live && s.album && mine) TextButton(onClick = onUpdate) { Text("Update") }
                if (s.live) TextButton(onClick = onStop) { Text("Stop", color = StopRed) }
            }
        }
    }
}

/** Who saw a Friends share (names: they are the family's friends), its comments (with a reply) and likes. */
@Composable
private fun FriendsActivityDialog(s: Family.FriendsShare, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var reply by remember { mutableStateOf("") }
    val act by produceState<Family.FriendsActivity?>(null, s.id, tick) {
        value = runCatching { withContext(Dispatchers.IO) { Family.get(context).friendsActivity(s.id) } }.getOrNull()
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Activity") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gold.s2)) {
                Text("Shared ${dateTimeOf(s.createdAt)} with ${CircleWords.audience(s.everyone, s.to)}.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                val a = act
                if (a == null) CircularProgressIndicator() else {
                    Text("Seen", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                    if (a.views.isEmpty()) Text("Not seen yet.", color = Palette.muted)
                    a.views.forEach { v ->
                        Row {
                            Text(v.name + if (v.count > 1) " (${v.count} times)" else "", Modifier.weight(1f))
                            Text(dateTimeOf(v.lastAt), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                        }
                    }
                    if (a.likes > 0) Text(if (a.likes == 1) "1 like" else "${a.likes} likes", color = Palette.muted)
                    if (s.live) {
                        Text("Comments", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                        if (a.comments.isEmpty()) Text("None yet.", color = Palette.muted)
                        a.comments.forEach { c ->
                            Column {
                                Text(c.by, style = MaterialTheme.typography.labelMedium)
                                Text(c.text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        OutlinedTextField(reply, { reply = it.take(280) }, label = { Text("Reply") }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {
            if (reply.isNotBlank()) TextButton(onClick = {
                val text = reply
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Family.get(context).replyToFriends(s.id, text) } }
                    reply = ""; tick++
                }
            }) { Text("Send") } else TextButton(onClick = onDone) { Text("Close") }
        },
    )
}

private val StopRed = Color(0xFFFF6B6B)

@Composable
private fun LinkRow(l: Family.OutsideLink, now: Long, mine: Boolean, onQr: (() -> Unit)?, onLog: () -> Unit, onStop: (() -> Unit)?) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(horizontal = Gold.s4, vertical = Gold.s2).clip(Gold.large).background(Palette.card)
        .padding(Gold.s4).graphicsLayer { alpha = if (l.live) 1f else 0.6f }, verticalAlignment = Alignment.CenterVertically) {
        val cover by produceState<File?>(null, l.cover) {
            value = l.cover?.takeIf { mine }?.let { runCatching { Images.thumbnail(context, it) }.getOrNull() }
        }
        Box(Modifier.size(55.dp).clip(Gold.medium).background(Palette.tile)) {
            cover?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f).padding(start = Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s1)) {
            Text(l.title.ifBlank { if (l.count == 1) "1 photo" else "${l.count} photos" }, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(CircleWords.status(l.state, l.views, l.viewLimit, l.lastOpenedAt, l.expiresAt, now),
                style = MaterialTheme.typography.bodySmall, color = if (l.state == "locked") Palette.amber else Palette.muted, maxLines = 2)
            val extras = listOfNotNull("PIN".takeIf { l.pin }, "${l.wrongPins} wrong PINs".takeIf { l.wrongPins > 0 },
                "by ${l.by}".takeIf { !mine && l.by.isNotBlank() })
            if (extras.isNotEmpty()) Text(extras.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = Palette.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(Gold.s1)) {
                if (onQr != null && l.link != null) TextButton(onClick = onQr) { Text("QR code") }
                TextButton(onClick = onLog) { Text("Activity") }
                if (onStop != null) TextButton(onClick = onStop) { Text("Stop", color = StopRed) }
            }
        }
    }
}

@Composable
private fun LinkLogDialog(l: Family.OutsideLink, onDone: () -> Unit) {
    val context = LocalContext.current
    val events by produceState<List<Family.LinkEvent>?>(null, l.id) {
        value = runCatching { withContext(Dispatchers.IO) { Family.get(context).linkLog(l.id) } }.getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Activity") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Gold.s2)) {
                Text("Made ${dateTimeOf(l.createdAt)}. BipPic keeps no details about who opened it: only when.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                val list = events
                when {
                    list == null -> CircularProgressIndicator()
                    list.isEmpty() -> Text("Nothing yet.", color = Palette.muted)
                    else -> list.forEach { e ->
                        Row {
                            Text(CircleWords.event(e.kind), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(dateTimeOf(e.at), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Close") } },
    )
}
