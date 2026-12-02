package app.bippic.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import app.bippic.MainActivity
import app.bippic.immich.Frames
import app.bippic.library.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RemoveRed = Color(0xFFFF8A80)
private val NIGHT_STARTS = listOf(20, 21, 22, 23).map { it * 60 }
private val NIGHT_ENDS = listOf(6, 7, 8, 9).map { it * 60 }

/**
 * Family > Photo frames ("Grandparents mode"): a TV or a tablet that shows the family's photos by itself. Each frame
 * with its name, when it was last seen, what it shows and its night hours; Change, Night hours, Remove (stops it at
 * once). "Add a photo frame": name it, choose what it shows, its night hours, then link it (a QR code for a tablet,
 * or the code BipPic TV shows). Nothing is ever set on the frame itself.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun FramesScreen(activity: MainActivity, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf<Frames.Frame?>(null) }
    var night by remember { mutableStateOf<Frames.Frame?>(null) }
    var removing by remember { mutableStateOf<Frames.Frame?>(null) }
    var linking by remember { mutableStateOf<Triple<Long, String, String?>?>(null) }   // (frame id, name, a tablet's QR link)
    val data by produceState<Pair<List<Frames.Frame>, Frames.Reach>?>(null, tick) {
        value = runCatching { withContext(Dispatchers.IO) { Frames.list(activity) } }.onFailure { error = it.message }.getOrNull()
    }
    fun act(block: () -> Unit) = scope.launch {
        runCatching { withContext(Dispatchers.IO) { block() } }.onFailure { error = it.message }
        tick++
    }
    val now = System.currentTimeMillis() / 1000
    val reach = data?.second

    Column(Modifier.fillMaxSize().background(Palette.ground).verticalScroll(rememberScrollState())) {
        PageHeader("Photo frames", onBack, sub = "A TV or a tablet that shows the family's photos by itself")
        error?.let { Text(it, color = Palette.amber, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 18.dp)) }
        Text("New family photos appear on it by themselves, with memories mixed in. Nothing to learn: no menus, no " +
            "settings on the frame. A big heart lets them say they loved a photo; you see it on that photo.",
            fontSize = 13.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp))
        val frames = data?.first.orEmpty()
        if (data != null && frames.isEmpty()) Text("No photo frame yet.", fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp))
        frames.forEach { f ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().clip(Gold.medium).background(Palette.card)
                .padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Wallpaper, null, tint = if (f.linked) Palette.green else Palette.muted)
                    Text(f.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp).weight(1f))
                }
                Text(listOfNotNull(FrameLogic.seen(f.linked, f.lastSeen, now),
                    if (f.place == "away") "at another house" else "in this home",
                    f.addedBy.takeIf { it.isNotBlank() }?.let { "added by $it" }).joinToString(" · "), fontSize = 12.sp, color = Palette.muted)
                Text("Shows: " + FrameLogic.shows(f.family, f.albums.map { it.name }), fontSize = 13.sp)
                Text(FrameLogic.nightLabel(f.nightFrom, f.nightTo), fontSize = 13.sp, color = Palette.muted)
                if (f.place == "away" && reach?.remote == false) reach.note?.let { Text(it, fontSize = 12.sp, color = Palette.amber) }
                if (f.mine) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { changing = f }) { Text("Change") }
                    TextButton(onClick = { night = f }) { Text("Night hours") }
                    TextButton(onClick = { linking = Triple(f.id, f.name, null) }) { Text(if (f.linked) "Link another device" else "Link it") }
                    TextButton(onClick = { removing = f }) { Text("Remove", color = RemoveRed) }
                }
            }
        }
        Button(onClick = { adding = true }, modifier = Modifier.padding(18.dp).fillMaxWidth()) { Text("Add a photo frame") }
        Text("A frame shows only what the family TV may show: photos hidden from the family TV never appear on it. It " +
            "can't upload, and its key opens nothing else.", fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 18.dp))
        Spacer(Modifier.height(24.dp))
    }

    if (adding) AddFrameDialog(reach, onDismiss = { adding = false }) { name, tv, place, family, albums, nf, nt ->
        adding = false
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Frames.add(activity, name, place, family, albums, nf, nt) } }
                .onSuccess { a -> linking = Triple(a.id, a.name, a.link.takeIf { !tv }) }.onFailure { error = it.message }
            tick++
        }
    }
    changing?.let { f -> ChangeDialog(f, onDismiss = { changing = null }) { name, family, albums ->
        changing = null; act { Frames.change(activity, f.id, name = name, family = family, albums = albums) }
    } }
    night?.let { f -> NightDialog(f.nightFrom, f.nightTo, onDismiss = { night = null }) { nf, nt ->
        night = null; act { if (nf == null || nt == null) Frames.change(activity, f.id, noNight = true) else Frames.change(activity, f.id, nightFrom = nf, nightTo = nt) }
    } }
    removing?.let { f ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove ${f.name}?") },
            text = { Text("It stops showing the family's photos right now and forgets its key. The hearts it sent stay on your photos.") },
            confirmButton = { TextButton(onClick = { removing = null; act { Frames.remove(activity, f.id) } }) { Text("Remove", color = RemoveRed) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } })
    }
    linking?.let { (id, name, link) -> LinkDialog(activity, id, name, link, onDone = { linking = null; tick++ }) }
}

/** Link a frame: a tablet scans this QR code, or this phone scans the code BipPic TV shows. */
@Composable
private fun LinkDialog(activity: MainActivity, id: Long, name: String, tabletLink: String?, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf(tabletLink) }
    var message by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Link $name") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val l = link
                if (l != null) {
                    val qr = remember(l) { BarcodeEncoder().encodeBitmap(l, BarcodeFormat.QR_CODE, 900, 900) }
                    Box(Modifier.size(250.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
                        Image(qr.asImageBitmap(), "Photo frame code", Modifier.fillMaxSize())
                    }
                    Text("On the tablet: open BipPic, tap \"This tablet is a photo frame\" and scan this code. " +
                        "It works once, for 24 hours. Plug the tablet in: it stays on during the day.", fontSize = 13.sp)
                } else {
                    Text("A tablet: show a code for it to scan. A TV: open BipPic TV on it, then scan the code it shows.", fontSize = 13.sp)
                    OutlinedButton(onClick = {
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { Frames.newCode(activity, id) } }
                                .onSuccess { link = it.second }.onFailure { message = it.message }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("A tablet: show its code") }
                    OutlinedButton(onClick = {
                        activity.scan({ text ->
                            message = "Linking…"
                            scope.launch {
                                message = runCatching { withContext(Dispatchers.IO) { Frames.linkTv(activity, id, text) } }
                                    .fold({ "$name is linked: the photos appear on the TV in a moment." }, { it.message ?: "Couldn't link the TV" })
                            }
                        }, "Scan the code shown on the TV")
                    }, modifier = Modifier.fillMaxWidth()) { Text("A TV: scan the code it shows") }
                }
                message?.let { Text(it, fontSize = 13.sp, color = Palette.blue) }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Choice(options: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) ->
            if (v == selected) Button(onClick = {}) { Text(label) } else OutlinedButton(onClick = { onPick(v) }) { Text(label) }
        }
    }
}

/** What the frame shows: the family photos (the family TV's rules) and/or chosen albums. */
@Composable
private fun WhatItShows(family: Boolean, onFamily: (Boolean) -> Unit, chosen: Set<String>, onChosen: (Set<String>) -> Unit) {
    val context = LocalContext.current
    val albums by produceState<List<Frames.Album>?>(null) {
        value = runCatching { withContext(Dispatchers.IO) { Frames.myAlbums(context) } }.getOrDefault(emptyList())
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Family photos", fontWeight = FontWeight.SemiBold)
            Text("What the family TV shows; never what's kept off it.", fontSize = 12.sp, color = Palette.muted)
        }
        Switch(family, onFamily)
    }
    Text("Albums" + if (family) " (optional)" else "", fontSize = 12.sp, color = Palette.muted)
    val list = albums
    if (list == null) Text("Loading your albums…", fontSize = 12.sp, color = Palette.muted)
    else if (list.isEmpty()) Text("No albums.", fontSize = 12.sp, color = Palette.muted)
    else Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
        list.forEach { a ->
            Row(Modifier.fillMaxWidth().clickable { onChosen(if (a.id in chosen) chosen - a.id else chosen + a.id) },
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(a.id in chosen, { onChosen(if (it) chosen + a.id else chosen - a.id) })
                Text(a.name, fontSize = 14.sp)
            }
        }
    }
    if (chosen.isNotEmpty()) Text("Album photos also follow the family TV's rules.", fontSize = 12.sp, color = Palette.muted)
}

@Composable
private fun NightChoice(on: Boolean, onOn: (Boolean) -> Unit, from: Int, onFrom: (Int) -> Unit, to: Int, onTo: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sleep at night", fontWeight = FontWeight.SemiBold)
            Text("The frame goes dark, then wakes up by itself.", fontSize = 12.sp, color = Palette.muted)
        }
        Switch(on, onOn)
    }
    if (on) {
        Text("From", fontSize = 12.sp, color = Palette.muted)
        Choice(NIGHT_STARTS.map { it.toString() to FrameLogic.hhmm(it) }, from.toString()) { onFrom(it.toInt()) }
        Text("Until", fontSize = 12.sp, color = Palette.muted)
        Choice(NIGHT_ENDS.map { it.toString() to FrameLogic.hhmm(it) }, to.toString()) { onTo(it.toInt()) }
    }
}

@Composable
private fun AddFrameDialog(reach: Frames.Reach?, onDismiss: () -> Unit,
                           onAdd: (String, Boolean, String, Boolean, List<String>, Int?, Int?) -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("tablet") }
    var place by remember { mutableStateOf("away") }
    var family by remember { mutableStateOf(true) }
    var albums by remember { mutableStateOf(setOf<String>()) }
    var nightOn by remember { mutableStateOf(true) }
    var from by remember { mutableIntStateOf(22 * 60) }
    var to by remember { mutableIntStateOf(7 * 60) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(listOf("Add a photo frame", "What it shows", "Night hours")[step]) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (step) {
                    0 -> {
                        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Its name") }, singleLine = true,
                            placeholder = { Text(if (kind == "tv") "Grandma's TV" else "Grandma's tablet") }, modifier = Modifier.fillMaxWidth())
                        Choice(listOf("tablet" to "A tablet", "tv" to "A TV"), kind) { kind = it }
                        Text(if (kind == "tv") "A Fire TV or Android TV with BipPic TV." else "An old Android tablet is perfect, with BipPic on it.",
                            fontSize = 12.sp, color = Palette.muted)
                        Choice(listOf("home" to "In our home", "away" to "At another house"), place) { place = it }
                        if (place == "away" && reach?.remote == false) reach.note?.let { Text(it, fontSize = 12.sp, color = Palette.amber) }
                    }
                    1 -> WhatItShows(family, { family = it }, albums, { albums = it.take(20).toSet() })
                    else -> NightChoice(nightOn, { nightOn = it }, from, { from = it }, to, { to = it })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = when (step) { 0 -> name.isNotBlank(); 1 -> family || albums.isNotEmpty(); else -> true }, onClick = {
                if (step < 2) step++
                else onAdd(name.trim(), kind == "tv", place, family, albums.toList(), from.takeIf { nightOn }, to.takeIf { nightOn })
            }) { Text(if (step < 2) "Next" else "Add and link it") }
        },
        dismissButton = { TextButton(onClick = { if (step == 0) onDismiss() else step-- }) { Text(if (step == 0) "Cancel" else "Back") } },
    )
}

@Composable
private fun ChangeDialog(f: Frames.Frame, onDismiss: () -> Unit, onSave: (String, Boolean, List<String>) -> Unit) {
    var name by remember { mutableStateOf(f.name) }
    var family by remember { mutableStateOf(f.family) }
    var albums by remember { mutableStateOf(f.albums.map { it.id }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Change ${f.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Its name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                WhatItShows(family, { family = it }, albums, { albums = it.take(20).toSet() })
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && (family || albums.isNotEmpty()), onClick = { onSave(name.trim(), family, albums.toList()) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NightDialog(nightFrom: Int?, nightTo: Int?, onDismiss: () -> Unit, onSave: (Int?, Int?) -> Unit) {
    var on by remember { mutableStateOf(nightFrom != null) }
    var from by remember { mutableIntStateOf(nightFrom ?: 22 * 60) }
    var to by remember { mutableIntStateOf(nightTo ?: 7 * 60) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Night hours") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NightChoice(on, { on = it }, from, { from = it }, to, { to = it })
            Text("In the frame's own time. Nothing to do on the frame.", fontSize = 12.sp, color = Palette.muted)
        } },
        confirmButton = { TextButton(onClick = { onSave(from.takeIf { on }, to.takeIf { on }) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * The Family tab's entry: "Photo frames", with a quiet heart line when a frame loved some of my photos
 * ("Grandma's TV loved 2 of your photos": opens them; no notification).
 */
@Composable
fun FramesEntry(onOpen: () -> Unit, onHearts: (String, List<Item>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var seen by remember { mutableIntStateOf(0) }
    val hearts by produceState<Pair<List<Frames.Heart>, Int>?>(null, seen) {
        value = runCatching { withContext(Dispatchers.IO) { Frames.hearts(context) } }.getOrNull()
    }
    val (list, fresh) = hearts ?: (emptyList<Frames.Heart>() to 0)
    val line = FrameLogic.heartsLine(list.map { it.frame }, if (fresh > 0) fresh else list.size)
    Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp).fillMaxWidth().clip(Gold.medium).background(Palette.card)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Wallpaper, null, tint = Palette.green)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Photo frames", fontWeight = FontWeight.SemiBold)
                Text("A TV or a tablet for grandparents: the family's photos, by themselves", fontSize = 12.sp, color = Palette.muted)
            }
            Icon(Icons.Default.ChevronRight, null, tint = Palette.muted)
        }
        if (line != null) Row(Modifier.fillMaxWidth().clickable {
            val items = list.distinctBy { it.assetId }.map { h ->
                Item(h.assetId, h.assetId, null, h.taken, false, 0, false, h.city, null)
            }
            scope.launch { withContext(Dispatchers.IO) { Frames.heartsSeen(context) }; seen++ }
            onHearts("Loved on a photo frame", items)
        }.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Favorite, null, tint = Color(0xFFFF4D6D), modifier = Modifier.size(18.dp))
            Text(line, fontSize = 13.sp, fontWeight = if (fresh > 0) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(start = 8.dp).weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (fresh > 0) Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(Color(0xFFFF4D6D)))
        }
    }
}
