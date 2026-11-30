package app.bippic.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.MainActivity
import app.bippic.backup.LibraryBackupWorker
import app.bippic.immich.Family
import app.bippic.immich.Immich
import app.bippic.library.Item
import app.bippic.library.Library
import app.bippic.storage.SmartDownloadWorker
import app.bippic.storage.SmartStorage
import app.bippic.ui.VaultRoot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screens shown over the tabs. The tabs themselves: Photos (timeline, memories strip, quick filters,
 * backup), Search (words, people, places, map), Memories, Albums (yours + the private vault) and
 * Family (invites, what's new, shared albums, members and TVs). Settings: your initial, top right,
 * on every tab.
 */
sealed interface Overlay {
    data class Viewer(val items: List<Item>, val index: Int) : Overlay
    data class Slideshow(val items: List<Item>, val index: Int) : Overlay
    data class Results(val title: String, val load: suspend () -> List<Item>) : Overlay
    data object Settings : Overlay
    data object Family : Overlay
    data object People : Overlay
    data object Map : Overlay
    data object Vault : Overlay
}

@Composable
fun AppRoot(activity: MainActivity) {
    val immich = remember { Immich.get(activity) }
    var signedIn by remember { mutableStateOf(immich.signedIn) }
    androidx.compose.material3.MaterialTheme(colorScheme = BipColors, typography = BipType) {
        Surface(Modifier.fillMaxSize(), color = Palette.ground) {
            if (!signedIn) SignInScreen(activity, immich) { signedIn = true }
            else Main(activity) { signedIn = false }
        }
    }
}

@Composable
private fun SignInScreen(activity: MainActivity, immich: Immich, onDone: () -> Unit) {
    val family = remember { Family.get(activity) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showPassword by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var join by remember { mutableStateOf<Family.Join?>(null) }
    var waiting by remember { mutableStateOf(family.pendingJoin) }
    var advanced by remember { mutableStateOf(false) }
    var tailscale by remember { mutableStateOf(immich.tailscaleUrl) }
    var internet by remember { mutableStateOf(immich.internetUrls.joinToString(" ")) }
    var hasAddress by remember { mutableStateOf(immich.hasAddress) }
    val scope = rememberCoroutineScope()

    fun run(block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true; error = null
            try { block() } catch (e: Exception) { error = e.message ?: "Something went wrong" }
            busy = false
        }
    }
    val startPasskey = {
        run {
            val url = withContext(Dispatchers.IO) { family.startPasskeySignIn() }
            activity.openPage(url)
        }
    }

    // Back from the passkey page.
    val callback = activity.oauthCallback.value
    LaunchedEffect(callback) {
        if (callback != null) {
            activity.oauthCallback.value = null
            run {
                withContext(Dispatchers.IO) { family.finishPasskeySignIn(callback); family.joinFinished() }
                onDone()
            }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        androidx.compose.foundation.layout.Row(Modifier.padding(top = 32.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.bippic.R.drawable.app_logo), null,
                Modifier.padding(end = Gold.s4).size(Gold.s7))
            Text("BipPic", style = MaterialTheme.typography.displaySmall)
        }
        when {
            waiting -> JoinWaiting(activity, family, onPasskeyReady = { startPasskey() }, onCancel = { family.forgetJoin(); waiting = false })
            join != null -> JoinForm(busy, onSend = { name, mail ->
                val j = join!!
                run {
                    withContext(Dispatchers.IO) { family.requestToJoin(j, name, mail) }
                    join = null; waiting = true
                }
            }, onCancel = { join = null })
            // Only in a build without a built-in server ("open" flavor): ask for its address once.
            !hasAddress -> {
                Text("Your family's photos, on your own server.", color = Palette.muted)
                Text("Joining a family? Scan the invite your family's admin shows you. Setting up your own server? Type its address.",
                    color = Palette.muted)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    activity.scan({ text ->
                        val j = family.parseInvite(text)
                        if (j == null) error = "That's not a BipPic invite" else join = j
                    }, "Scan the invite QR code")
                }) { Text("Join with an invite") }
                var address by remember { mutableStateOf("") }
                OutlinedTextField(address, { address = it.trim() }, label = { Text("Server address") },
                    placeholder = { Text("photos.example.org") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && address.contains("."), modifier = Modifier.fillMaxWidth(), onClick = {
                    run {
                        val url = Immich.normalize(address)
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                okhttp3.OkHttpClient().newCall(okhttp3.Request.Builder().url("$url/api/server/ping").build())
                                    .execute().use { it.isSuccessful }
                            }.getOrDefault(false)
                        }
                        if (!ok) throw Exception("No server answers at $url. Check the address.")
                        immich.internetUrls = listOf(url)
                        family.serverUrl = url
                        internet = url
                        hasAddress = true
                    }
                }) { Text(if (busy) "Checking…" else "Continue") }
            }
            else -> {
                Text("Your family's photos, on your own server.", color = Palette.muted)
                Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { startPasskey() }) {
                    Text(if (busy) "Opening…" else "Sign in with passkey")
                }
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    activity.scan({ text ->
                        val j = family.parseInvite(text)
                        if (j == null) error = "That's not a BipPic invite" else join = j
                    }, "Scan the invite QR code")
                }) { Text("Join with an invite") }
                TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Hide password sign-in" else "Use a password instead") }
                if (showPassword) {
                    OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Button(enabled = !busy && email.isNotBlank() && password.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
                        run {
                            withContext(Dispatchers.IO) { immich.signIn(email, password) }
                            password = ""; onDone()
                        }
                    }) { Text("Sign in") }
                }
                Text("BipPic keeps only a key for this phone, never a password.", fontSize = 12.sp, color = Palette.muted)
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide server addresses" else "Server addresses") }
                if (advanced) {
                    OutlinedTextField(tailscale, { tailscale = it }, label = { Text("Private link (tried first)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(internet, { internet = it }, label = { Text("Internet") }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = {
                        runCatching {
                            immich.tailscaleUrl = tailscale
                            immich.internetUrls = internet.split(" ", ",", "\n").filter { it.isNotBlank() }
                        }.onFailure { error = it.message }
                    }) { Text("Save addresses") }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun JoinForm(busy: Boolean, onSend: (String, String) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    Text("Create your profile", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    Text("Your name as the family will see it, and your email (used only to recognise you).", color = Palette.muted)
    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(email, { email = it.trim() }, label = { Text("Email") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
    Button(enabled = !busy && name.isNotBlank() && email.contains("@"), modifier = Modifier.fillMaxWidth(),
        onClick = { onSend(name, email) }) { Text(if (busy) "Sending…" else "Send") }
    TextButton(onClick = onCancel) { Text("Cancel") }
}

@Composable
private fun JoinWaiting(activity: MainActivity, family: Family, onPasskeyReady: () -> Unit, onCancel: () -> Unit) {
    var status by remember { mutableStateOf("pending") }
    var setupUrl by remember { mutableStateOf<String?>(null) }
    var passkeyMade by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { family.joinStatus() } }.onSuccess { (s, url) -> status = s; setupUrl = url }
            if (status == "pending") kotlinx.coroutines.delay(5_000) else break
        }
    }
    when (status) {
        "pending" -> {
            Text("Waiting for approval", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text("The family admin has been asked to approve you. This screen moves on by itself.", color = Palette.muted)
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = onCancel) { Text("Cancel my request") }
        }
        "refused" -> {
            Text("Not approved", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text("The admin didn't approve this request. Ask them for a new invite if it was a mistake.", color = Palette.muted)
            TextButton(onClick = onCancel) { Text("OK") }
        }
        else -> {
            Text("You're in!", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            if (!passkeyMade) {
                Text("Now create your passkey: your phone will ask for your fingerprint or face. No password to remember.", color = Palette.muted)
                Button(enabled = setupUrl != null, modifier = Modifier.fillMaxWidth(), onClick = {
                    setupUrl?.let { activity.openPage(it); passkeyMade = true }
                }) { Text("Create my passkey") }
            } else {
                Text("Passkey created? Then sign in with it.", color = Palette.muted)
                Button(modifier = Modifier.fillMaxWidth(), onClick = onPasskeyReady) { Text("Sign in with my passkey") }
                TextButton(onClick = { passkeyMade = false }) { Text("I couldn't create it, show the link again") }
            }
        }
    }
}

@Composable
private fun Main(activity: MainActivity, onSignedOut: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var overlays by remember { mutableStateOf(listOf<Overlay>()) }
    var version by remember { mutableIntStateOf(0) }
    var waiting by remember { mutableIntStateOf(0) }    // join requests for the admin
    val scope = rememberCoroutineScope()
    val push: (Overlay) -> Unit = { overlays = overlays + it }
    val pop: () -> Unit = { overlays = overlays.dropLast(1) }

    val refresh: suspend () -> Unit = {
        withContext(Dispatchers.IO) {
            runCatching { Library.scanPhone(activity) }
            runCatching { Library.syncServer(activity) }
        }
        version++
    }

    // Smart delete: when there is something to free, Android moves it to its trash
    // (no prompt if "media management" is allowed; otherwise one confirmation).
    var pendingTrash by remember { mutableStateOf(listOf<app.bippic.library.LibraryDb.Local>()) }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) {
            val done = pendingTrash
            scope.launch { withContext(Dispatchers.IO) { SmartStorage.afterTrashed(activity, done) }; version++ }
        }
        pendingTrash = emptyList()
    }
    val runSmartDelete: suspend () -> Unit = {
        // Only items the server confirms right now, file by file (nothing if it can't be reached).
        val items = withContext(Dispatchers.IO) {
            SmartStorage.verifiedOnServer(activity, SmartStorage.deleteCandidates(activity).first)
        }
        SmartStorage.trashRequest(activity, items)?.let { pi ->
            pendingTrash = items
            trashLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        }
    }

    val permissions = buildList {
        if (Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.READ_MEDIA_IMAGES); add(Manifest.permission.READ_MEDIA_VIDEO)
            add(Manifest.permission.POST_NOTIFICATIONS)
        } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }.toTypedArray()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        LibraryBackupWorker.schedule(activity)
        LibraryBackupWorker.runNow(activity)
        SmartDownloadWorker.schedule(activity)
        scope.launch {
            withContext(Dispatchers.IO) {
                val family = Family.get(activity)
                runCatching { family.refreshRole() }
                runCatching { app.bippic.immich.FamilyTv.apply(activity) }
                app.bippic.notify.Notify.schedule(activity)
                waiting = runCatching { family.requests().size }.getOrDefault(0)
            }
            refresh()
            runCatching { app.bippic.notify.Notify.check(activity) }
            if (SmartStorage.settings(activity).deleteOn && SmartStorage.canManageMedia(activity)) runSmartDelete()
        }
    }
    LaunchedEffect(Unit) { ask.launch(permissions) }

    // A tapped notification: go where it points.
    val target = activity.openTarget.value
    LaunchedEffect(target) {
        when (target) {
            "sharing" -> { overlays = emptyList(); tab = 4 }
            "family" -> push(Overlay.Family)
            "update" -> withContext(Dispatchers.IO) { app.bippic.immich.Updater.downloadAndInstall(activity) }
        }
        activity.openTarget.value = null
    }

    overlays.lastOrNull()?.let { top ->
        BackHandler { pop() }
        when (top) {
            is Overlay.Viewer -> ItemViewer(top.items, top.index, onChanged = { version++ }, onClose = pop,
                onSlideshow = { list, i -> push(Overlay.Slideshow(list, i)) })
            is Overlay.Slideshow -> Slideshow(top.items, top.index, onClose = pop)
            is Overlay.Results -> ResultsScreen(top, onOpen = { list, i -> push(Overlay.Viewer(list, i)) }, onBack = pop)
            Overlay.Settings -> AppSettings(activity, onBack = pop, runSmartDelete = { scope.launch { runSmartDelete() } },
                onSignedOut = onSignedOut, onFamily = { push(Overlay.Family) })
            Overlay.Family -> FamilyScreen(onBack = pop)
            Overlay.People -> PeopleScreen(onBack = pop, push = push)
            Overlay.Map -> MapScreen(onBack = pop, push = push)
            Overlay.Vault -> VaultRoot(activity, onClose = pop)
        }
        return
    }

    Scaffold(
        containerColor = Palette.ground,
        bottomBar = {
            if (!SelectionUi.active) NavigationBar(containerColor = Palette.card) {
                val colors = NavigationBarItemDefaults.colors(indicatorColor = Palette.chip)
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.Image, null) }, label = { Text("Photos") }, colors = colors)
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Search, null) }, label = { Text("Search") }, colors = colors)
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.AutoAwesome, null) }, label = { Text("Memories") }, colors = colors)
                NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("Albums") }, colors = colors)
                NavigationBarItem(tab == 4, { tab = 4 }, { Icon(Icons.Default.Group, null) }, label = { Text("Family") }, colors = colors)
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> PhotosScreen(activity, version, onOpen = { list, i -> push(Overlay.Viewer(list, i)) },
                    onSettings = { push(Overlay.Settings) }, onRefresh = refresh,
                    waitingApproval = waiting, onFamily = { push(Overlay.Family) },
                    onSlideshow = { list -> push(Overlay.Slideshow(list, 0)) }, onMap = { push(Overlay.Map) },
                    onPeople = { push(Overlay.People) },
                    onHighlight = { h ->
                        if (h.slideshow) push(Overlay.Slideshow(h.items, 0)) else push(Overlay.Results(h.title) { h.items })
                    })
                1 -> SearchScreen(push)
                2 -> MemoriesScreen(push)
                3 -> AlbumsScreen(push)
                else -> FamilyTab(push, waiting)
            }
        }
    }
}
