package app.bippic.app

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import app.bippic.immich.Family
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val roleNames = mapOf("admin" to "Admin", "adult" to "Adult", "kid" to "Kid")

@Composable
fun FamilyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var inviting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Family.Member?>(null) }

    val data by produceState<Pair<List<Family.Member>, List<Family.JoinRequest>>?>(null, tick) {
        value = runCatching {
            withContext(Dispatchers.IO) { family.refreshRole(); family.members() to family.requests() }
        }.onFailure { error = it.message }.getOrNull()
    }
    fun act(block: () -> Unit) = scope.launch {
        runCatching { withContext(Dispatchers.IO) { block() } }.onFailure { error = it.message }
        tick++
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Members and TVs", onBack, sub = "Who is in the family, their roles" + if (family.isAdmin) ", and the TVs" else "")
        error?.let { Text(it, color = Palette.amber, modifier = Modifier.padding(horizontal = 18.dp)) }
        val (members, requests) = data ?: (emptyList<Family.Member>() to emptyList())

        if (requests.isNotEmpty()) {
            Text("Waiting for your approval", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(18.dp, 14.dp, 18.dp, 6.dp))
            requests.forEach { r ->
                Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(Palette.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${r.name} wants to join as ${roleNames[r.role]}", fontWeight = FontWeight.SemiBold)
                    Text(r.email + (r.invitedBy?.let { " · invited by $it" } ?: ""), fontSize = 12.sp, color = Palette.muted)
                    if (r.existingAccount) Text("Already has photos here: approving links that account (only if this is really them).",
                        fontSize = 12.sp, color = Palette.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { act { family.approve(r.id) } }) { Text("Approve") }
                        OutlinedButton(onClick = { act { family.refuse(r.id) } }) { Text("Refuse") }
                    }
                }
            }
        }

        Text("Members", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(18.dp, 14.dp, 18.dp, 6.dp))
        members.forEach { m ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(if (m.role == "admin") Palette.amber else Palette.blue),
                    contentAlignment = Alignment.Center) { Text(m.name.take(1).uppercase(), color = Palette.ground, fontWeight = FontWeight.Bold) }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(m.name, fontWeight = FontWeight.SemiBold)
                    Text("${roleNames[m.role]} · ${m.email}", fontSize = 12.sp, color = Palette.muted)
                }
                if (family.isAdmin) TextButton(onClick = { editing = m }) { Text("Manage") }
            }
        }

        if (family.isAdmin) TvsSection(onChanged = { tick++ })

        if (!family.isKid) {
            Button(onClick = { inviting = true }, modifier = Modifier.padding(18.dp).fillMaxWidth()) { Text("Invite to our family") }
            Text(if (family.isAdmin) "Your invites are approved in advance." else "The family admin approves the people you invite.",
                fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 18.dp))
        }
        Spacer(Modifier.height(24.dp))
    }

    InviteFlow(inviting, onClose = { inviting = false }, onError = { error = it })
    editing?.let { m ->
        var confirmRemove by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(m.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Role", fontSize = 12.sp, color = Palette.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("admin", "adult", "kid").forEach { role ->
                            val sel = role == m.role
                            OutlinedButton(onClick = { editing = null; act { family.setRole(m.id, role) } }, enabled = !sel) {
                                Text(roleNames.getValue(role))
                            }
                        }
                    }
                    if (confirmRemove) Text("${m.name} won't be able to sign in any more. Their photos are kept 7 days on the server, " +
                        "then deleted. Sure?", color = Palette.amber, fontSize = 13.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!confirmRemove) confirmRemove = true else { editing = null; act { family.remove(m.id) } }
                }) { Text(if (confirmRemove) "Yes, remove" else "Remove from the family", color = MaterialThemeError) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Close") } },
        )
    }
}

/**
 * The invite flow, the same wherever it starts (Family tab or Members screen): name and role, then
 * a QR code to scan (or a link to send). Shown while [open].
 */
@Composable
fun InviteFlow(open: Boolean, onClose: () -> Unit, onError: (String?) -> Unit) {
    val context = LocalContext.current
    val family = remember { Family.get(context) }
    val scope = rememberCoroutineScope()
    var invite by remember { mutableStateOf<Family.Invite?>(null) }
    if (open) InviteDialog(canVideos = family.canInviteVideos, onDismiss = onClose) { name, role, videos, age ->
        onClose()
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { family.invite(name, role, videos, age) } }
                .onSuccess { invite = it; onError(it.videosProblem) }.onFailure { onError(it.message) }
        }
    }
    invite?.let { (_, qrLink, _, approved, videos) ->
        // One code for everyone: the invite page (their camera opens the download, or "Already have
        // BipPic? Open it"); BipPic's own "Join with an invite" scan reads it directly too.
        val qr = remember(qrLink) { BarcodeEncoder().encodeBitmap(qrLink, BarcodeFormat.QR_CODE, 900, 900) }
        AlertDialog(
            onDismissRequest = { invite = null },
            title = { Text("Scan with their phone") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    QrImage(qr)
                    val approveNote = if (!approved) " You'll be asked to approve them." else ""
                    Text(
                        if (videos) "Photos and videos in one code. With their camera: a page with BipPic (photos) and " +
                            "BipPlay (videos), to download or open each. In BipPic or BipPlay, scanning this code works too. " +
                            "Photos: once, for 2 days; videos: once, for 7 days.$approveNote"
                        else "With their camera: a page to download BipPic, or to open it if they have it. In BipPic: " +
                            "\"Join with an invite\" reads this code too. Works once, for 2 days.$approveNote", fontSize = 13.sp)
                }
            },
            confirmButton = { TextButton(onClick = { invite = null }) { Text("Done") } },
            dismissButton = {
                TextButton(onClick = {
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, (if (videos) "Join our family photos and videos: " else "Join our family photos: ") + qrLink)
                    }, "Send the invite"))
                }) { Text("Send as a link") }
            },
        )
    }
}

private val MaterialThemeError = Color(0xFFFF8A80)

@Composable
private fun QrImage(bmp: Bitmap) {
    Box(Modifier.size(264.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp)) {
        Image(bmp.asImageBitmap(), "Invite QR code", Modifier.fillMaxSize())
    }
}

@Composable
private fun InviteDialog(canVideos: Boolean, onDismiss: () -> Unit, onCreate: (String, String, Boolean, Int?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("adult") }
    // "Photos and videos": the same QR code also invites them to BipPlay (only when the server is linked to it).
    var videos by remember { mutableStateOf(canVideos) }
    var age by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invite someone") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Their name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("adult" to "Adult", "kid" to "Kid").forEach { (r, label) ->
                        if (r == role) Button(onClick = {}) { Text(label) } else OutlinedButton(onClick = { role = r }) { Text(label) }
                    }
                }
                Text(if (role == "kid") "Kids can look and back up, but can't delete or share outside the family."
                    else "Adults can do everything except manage the family.", fontSize = 12.sp, color = Palette.muted)
                if (canVideos) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(true to "Photos and videos", false to "Photos only").forEach { (v, label) ->
                            if (v == videos) Button(onClick = {}) { Text(label) } else OutlinedButton(onClick = { videos = v }) { Text(label) }
                        }
                    }
                    if (videos && role == "kid") {
                        OutlinedTextField(age, { s -> age = s.filter { it.isDigit() }.take(2) }, label = { Text("Their age (for BipPlay's kids mode)") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    if (videos) Text(if (role == "kid") "BipPlay (videos) opens in kids mode, with the safe channels for their age."
                        else "BipPlay (videos) gets their own profile.", fontSize = 12.sp, color = Palette.muted)
                }
            }
        },
        confirmButton = {
            val ageOk = !(videos && role == "kid") || (age.toIntOrNull() ?: 0) in 3..17
            TextButton(enabled = name.isNotBlank() && ageOk, onClick = {
                onCreate(name, role, videos && canVideos, age.toIntOrNull()?.takeIf { it in 3..17 })
            }) { Text("Make the QR code") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}


/** Admin: the TVs that show the family photos (linked by the server when it installs the app). */
@Composable
private fun TvsSection(onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var renaming by remember { mutableStateOf<app.bippic.immich.FamilyTv.Tv?>(null) }
    var unlinking by remember { mutableStateOf<app.bippic.immich.FamilyTv.Tv?>(null) }
    val tvs by produceState(emptyList<app.bippic.immich.FamilyTv.Tv>(), tick) {
        value = runCatching { withContext(Dispatchers.IO) { app.bippic.immich.FamilyTv.tvs(context) } }.getOrDefault(emptyList())
    }
    fun act(block: () -> Unit) = scope.launch { runCatching { withContext(Dispatchers.IO) { block() } }; tick++; onChanged() }
    Text("TVs", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(18.dp, 14.dp, 18.dp, 6.dp))
    if (tvs.isEmpty()) Text("No TV yet. The server links each TV by itself when it installs BipPic TV.",
        fontSize = 12.sp, color = Palette.muted, modifier = Modifier.padding(horizontal = 18.dp))
    tvs.forEach { tv ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (tv.online) Palette.green else Palette.muted))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(tv.name, fontWeight = FontWeight.SemiBold)
                Text(if (tv.online) "On now" else "Off or asleep", fontSize = 12.sp, color = Palette.muted)
            }
            TextButton(onClick = { renaming = tv }) { Text("Rename") }
            TextButton(onClick = { unlinking = tv }) { Text("Unlink", color = MaterialThemeError) }
        }
    }
    renaming?.let { tv ->
        var name by remember(tv.id) { mutableStateOf(tv.name) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename TV") },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true, placeholder = { Text("Living room") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                renaming = null; act { app.bippic.immich.FamilyTv.rename(context, tv.id, name.trim()) } }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
    unlinking?.let { tv ->
        AlertDialog(onDismissRequest = { unlinking = null }, title = { Text("Unlink ${tv.name}?") },
            text = { Text("It stops showing family photos immediately. To bring it back, the server links it again when it reinstalls BipPic TV.") },
            confirmButton = { TextButton(onClick = {
                unlinking = null; act { app.bippic.immich.FamilyTv.unlink(context, tv.id) } }) { Text("Unlink", color = MaterialThemeError) } },
            dismissButton = { TextButton(onClick = { unlinking = null }) { Text("Cancel") } })
    }
}
