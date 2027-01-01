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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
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
import app.bippic.immich.HomePin
import app.bippic.immich.Immich
import app.bippic.immich.JoinLink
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
    /** [album]: an album's photos (it can then be shared whole, "Who can see this?", in the public build). */
    data class Results(val title: String, val album: Boolean = false, val albumId: String? = null,
                       val load: suspend () -> List<Item>) : Overlay {
        // Only scroll coordinates; the result is loaded again when returning from the viewer.
        val scrollState = LazyListState()
    }
    data object Settings : Overlay
    data object Family : Overlay
    data object People : Overlay
    data object Map : Overlay
    data object Vault : Overlay
    data object Tour : Overlay
    /** "Where do I stand?": the Privacy check (Settings, the Family tab, Shared outside the family). */
    data object Privacy : Overlay
    /** Family > Photo frames ("Grandparents mode"): the family's TVs and tablets that show photos by themselves. */
    data object Frames : Overlay
    /** "This week in our family": the weekly digest made by the family server (Family tab card, the Sunday note). */
    data object Digest : Overlay
}

@Composable
fun AppRoot(activity: MainActivity) {
    val immich = remember { Immich.get(activity) }
    var signedIn by remember { mutableStateOf(immich.signedIn) }
    // A friend (circles, public build): no family account, only "Shared with you" (FriendHome).
    var friend by remember { mutableStateOf(app.bippic.BuildConfig.CIRCLES && Family.get(activity).isFriend) }
    // A photo frame ("Grandparents mode", both builds): this tablet only shows the family's photos (FrameHome).
    var frame by remember { mutableStateOf(app.bippic.immich.Frames.isFrame(activity)) }
    // Bumped when a connect link set the server: the sign-in screen starts again with it.
    var connectTick by remember { mutableIntStateOf(0) }
    // First-use tour: a fresh start only (not signed in, no join waiting, not opened by a link).
    var showTour by remember {
        mutableStateOf(FirstRun.decide(activity,
            alreadySetUp = immich.signedIn || Family.get(activity).pendingJoin || Family.get(activity).isFriend ||
                app.bippic.immich.Frames.isFrame(activity),
            openedByLink = activity.join.value != null || activity.connect.value != null ||
                activity.oauthCallback.value != null || activity.connectError.value != null))
    }
    androidx.compose.material3.MaterialTheme(colorScheme = BipColors, typography = BipType, shapes = BipShapes) {
        Surface(Modifier.fillMaxSize(), color = Palette.ground) {
            if (frame) FrameHome { frame = false; connectTick++ }
            else if (showTour) TourScreen { FirstRun.markSeen(activity); showTour = false }
            else if (friend && !signedIn) FriendHome { friend = false; connectTick++ }
            else if (!signedIn) androidx.compose.runtime.key(connectTick) { SignInScreen(activity, immich, onFriend = { friend = true },
                onFrame = { FirstRun.markSeen(activity); frame = true }) {
                // The first sign-in on this phone asks "Back up this phone?" (FirstBackupChoice) before backing up.
                app.bippic.backup.Status.signedIn(activity); signedIn = true
            } }
            else Main(activity) { signedIn = false }
            if (!frame) {
                ConnectDialog(activity, immich, signedIn || friend) { connectTick++ }
                JoinDialog(activity, immich, signedIn || friend) { connectTick++ }
            }
        }
    }
}

/**
 * "Connect to 192.168.1.20:8443?" for a "Home Wi-Fi only" server (bippic://connect link or the
 * installer's QR code). Nothing is changed before the OK. Signed in, only the same server may get a
 * new certificate (e.g. renewed); another server needs signing out first.
 */
@Composable
private fun ConnectDialog(activity: MainActivity, immich: Immich, signedIn: Boolean, onConnected: () -> Unit) {
    activity.connectError.value?.let { message ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { activity.connectError.value = null },
            title = { Text("Can't use this link") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { activity.connectError.value = null }) { Text("OK") } },
        )
        return
    }
    val c = activity.connect.value ?: return
    val sameServer = (listOf(immich.tailscaleUrl) + immich.internetUrls).mapNotNull { HomePin.hostOf(it) }.contains(c.host)
    val blocked = signedIn && !sameServer
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { activity.connect.value = null },
        title = {
            Text(when {
                blocked -> "Another server"
                signedIn -> "Replace this server's certificate?"
                else -> "Connect to ${c.host}?"
            })
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.url, fontWeight = FontWeight.SemiBold)
                if (blocked) {
                    Text("This phone is signed in to another server. Sign out first (Settings), then open this link again.")
                } else {
                    Text("Home (pinned certificate): BipPic will trust only this server's own certificate, fingerprint " +
                        "${c.fingerprint.take(16)}…${c.fingerprint.takeLast(8)}. Only connect to your own server.")
                    Text("Passkeys need Tailscale or your own domain; here sign in with your password.",
                        fontSize = 12.sp, color = Palette.muted)
                }
            }
        },
        confirmButton = {
            if (!blocked) TextButton(onClick = {
                val result = runCatching {
                    HomePin.set(c.host, c.fingerprint)
                    if (!sameServer) {
                        immich.internetUrls = listOf(c.url)
                        Family.get(activity).serverUrl = c.url
                    }
                }
                activity.connect.value = null
                result.onSuccess { onConnected() }.onFailure { activity.connectError.value = it.message ?: "Something went wrong" }
            }) { Text(if (signedIn) "Replace" else "Connect") }
        },
        dismissButton = { TextButton(onClick = { activity.connect.value = null }) { Text(if (blocked) "OK" else "Cancel") } },
    )
}

/**
 * "Join the circle at photos.example.org?" for an invite (bippic://join link, invite QR code or a
 * typed code). Nothing is changed before the OK; then this phone uses that server (and, for a
 * "Home Wi-Fi only" one, trusts exactly the certificate the invite names) and the profile form opens.
 * Signed in to another server: never switches silently, the person must sign out first.
 */
@Composable
private fun JoinDialog(activity: MainActivity, immich: Immich, signedIn: Boolean, onReady: () -> Unit) {
    val j = activity.join.value ?: return
    val family = remember { Family.get(activity) }
    val sameServer = (listOf(immich.tailscaleUrl) + immich.internetUrls).mapNotNull { HomePin.hostOf(it) }.contains(j.host)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { activity.join.value = null },
        title = {
            Text(when {
                signedIn && sameServer -> "You're already in this circle"
                signedIn -> "Another circle"
                else -> "Join the circle at ${j.host}?"
            })
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(j.base, fontWeight = FontWeight.SemiBold)
                when {
                    signedIn && sameServer -> Text("This phone is already signed in to this circle. The invite stays unused: " +
                        "give it to the person it's meant for.")
                    signedIn -> Text("This phone is signed in to another circle. To join this one, sign out first " +
                        "(Settings), then open the invite again.")
                    else -> {
                        Text("A kid's sign-in code or a friend invite signs this phone in at once (no email, no password). " +
                            "Any other invite: you'll give your name and email, then the circle's admin approves you.")
                        j.fingerprint?.let { fp ->
                            Text("Home (pinned certificate): BipPic will trust only this server's own certificate, fingerprint " +
                                "${fp.take(16)}…${fp.takeLast(8)}. Only join a circle you know.", fontSize = 12.sp, color = Palette.muted)
                        }
                        if (family.pendingJoin) Text("This replaces the request you're waiting on.", fontSize = 12.sp, color = Palette.muted)
                    }
                }
            }
        },
        confirmButton = {
            if (!signedIn) TextButton(onClick = {
                val result = runCatching { family.forgetJoin(); family.useServerOf(j) }
                activity.join.value = null
                result.onSuccess { activity.joinConfirmed.value = j; onReady() }
                    .onFailure { activity.connectError.value = it.message ?: "Something went wrong" }
            }) { Text("Join") }
        },
        dismissButton = { TextButton(onClick = { activity.join.value = null }) { Text(if (signedIn) "OK" else "Cancel") } },
    )
}

/** "Type a code": the circle's address and the invite code (or the whole invite link pasted). */
@Composable
private fun TypeACode(busy: Boolean, onJoin: (JoinLink.Join) -> Unit, onError: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth()) { Text(if (open) "Hide" else "Type a code") }
    if (!open) return
    OutlinedTextField(address, { address = it.trim() }, label = { Text("Circle address") },
        placeholder = { Text("photos.example.org") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(code, { code = it.trim() }, label = { Text("Invite code (or the whole link)") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    Button(enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth(), onClick = {
        val j = JoinLink.fromTyped(address, code)
        if (j == null) onError("Check the address (https only) and the code: the code is the end of the invite link, after /join/")
        else onJoin(j)
    }) { Text("Continue") }
}

@Composable
private fun SignInScreen(activity: MainActivity, immich: Immich, onFriend: () -> Unit = {}, onFrame: () -> Unit = {}, onDone: () -> Unit) {
    val family = remember { Family.get(activity) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // "Home Wi-Fi only" server (pinned certificate): no passkeys there, so the password form shows at once.
    val pinnedHome = remember { (listOf(immich.tailscaleUrl) + immich.internetUrls).any { HomePin.pinForUrl(it) != null } }
    var showPassword by remember { mutableStateOf(pinnedHome) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var join by remember { mutableStateOf<JoinLink.Join?>(null) }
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

    // Scanned with "Join with an invite" but it's the server's own address (the admin page's
    // "or scan this code"): offer to sign in there instead of a dead end.
    var scannedServer by remember { mutableStateOf<String?>(null) }
    // A photo frame's code ("This tablet is a photo frame", or scanned as an invite by mistake): asks first.
    var frameLink by remember { mutableStateOf<FrameLogic.Link?>(null) }
    fun scannedFrame(text: String) {
        val l = FrameLogic.parseLink(text)
        if (l == null) error = "That's not a photo frame code. On a family member's phone: Family > Photo frames > Add a photo frame."
        else { error = null; frameLink = l }
    }
    fun scannedInvite(text: String) {
        FrameLogic.parseLink(text)?.let { frameLink = it; return }
        family.parseInvite(text)?.let { activity.join.value = it; return }
        val a = JoinLink.serverAddress(text)
        when {
            a == null -> error = "That's not a BipPic invite. Ask your family's admin to show the invite QR code again."
            // A "Home Wi-Fi only" server with its pin: the same "Connect to …?" as the installer's QR code.
            a.fingerprint != null -> activity.connect.value = HomePin.Connect(a.url, a.fingerprint)
            else -> { error = null; scannedServer = a.url }
        }
    }
    /** Checks that a server answers at [url], then this phone signs in there (nothing changes if it doesn't). */
    suspend fun useServer(url: String) {
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                HomePin.secure(okhttp3.OkHttpClient.Builder()).build().newCall(okhttp3.Request.Builder().url("$url/api/server/ping").build())
                    .execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }
        if (!ok) throw Exception("No server answers at $url. Check the address.")
        val known = (listOf(immich.tailscaleUrl) + immich.internetUrls).mapNotNull { HomePin.hostOf(it) }
        if (HomePin.hostOf(url) !in known) {
            immich.internetUrls = listOf(url)
            family.serverUrl = url
            internet = url
        }
        hasAddress = true
    }
    frameLink?.let { l ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { frameLink = null },
            title = { Text("Make this tablet a photo frame?") },
            text = { Text("It will show your family's photos by themselves, full screen, with a big heart to send. " +
                "No sign-in, nothing to set up here: what it shows and its night hours are chosen on the phone that made " +
                "this code. It can't upload or open anything else.") },
            confirmButton = {
                TextButton(onClick = {
                    frameLink = null
                    run { withContext(Dispatchers.IO) { app.bippic.immich.Frames.become(activity, l) }; onFrame() }
                }) { Text("Yes, a photo frame") }
            },
            dismissButton = { TextButton(onClick = { frameLink = null }) { Text("Cancel") } },
        )
    }
    scannedServer?.let { url ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { scannedServer = null },
            title = { Text("This is your server's address") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(url, fontWeight = FontWeight.SemiBold)
                    Text("It's not an invite. Already have an account on this server? Sign in with it. " +
                        "New here? Ask your family's admin for an invite.")
                }
            },
            confirmButton = {
                TextButton(onClick = { scannedServer = null; run { useServer(url) } }) { Text("Sign in with it") }
            },
            dismissButton = { TextButton(onClick = { scannedServer = null }) { Text("Cancel") } },
        )
    }

    // An invite the person just said OK to (JoinDialog): a kid's sign-in code asks only "Sign in as Sam?";
    // any other invite goes to the profile form (also when the server is older and can't say which it is).
    var kidJoin by remember { mutableStateOf<Pair<JoinLink.Join, String>?>(null) }
    // A friend invite (circles, public build): "Join as a friend?", no email, no password, no family account.
    var friendJoin by remember { mutableStateOf<Pair<JoinLink.Join, String>?>(null) }
    val confirmed = activity.joinConfirmed.value
    LaunchedEffect(confirmed) {
        if (confirmed != null) {
            activity.joinConfirmed.value = null; waiting = false
            val about = withContext(Dispatchers.IO) { runCatching { family.inviteAbout(confirmed) }.getOrNull() }
            when {
                about?.kid == true -> kidJoin = confirmed to about.name
                about?.friend == true && app.bippic.BuildConfig.CIRCLES -> friendJoin = confirmed to about.name
                else -> join = confirmed
            }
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
            kidJoin != null -> KidSignIn(kidJoin!!.second, busy, onSignIn = {
                val j = kidJoin!!.first
                run {
                    val status = withContext(Dispatchers.IO) { family.redeemKid(j) }
                    kidJoin = null
                    if (status == "signed_in") onDone() else { waiting = true }
                }
            }, onCancel = { kidJoin = null })
            friendJoin != null -> FriendSignIn(friendJoin!!.second, busy, onJoin = {
                val j = friendJoin!!.first
                run {
                    val status = withContext(Dispatchers.IO) { family.redeemFriend(j) }
                    friendJoin = null
                    if (status == "signed_in") onFriend() else { waiting = true }
                }
            }, onCancel = { friendJoin = null })
            waiting -> JoinWaiting(activity, family, pinnedHome, busy, onPasskeyReady = { startPasskey() },
                onFriendApproved = {
                    run {
                        withContext(Dispatchers.IO) { family.finishFriendJoin() }
                        onFriend()
                    }
                },
                onKidApproved = {
                    run {
                        withContext(Dispatchers.IO) { family.finishKidJoin() }
                        onDone()
                    }
                },
                onChoosePassword = { chosen ->
                    run {
                        withContext(Dispatchers.IO) {
                            val mail = family.choosePassword(chosen)
                            immich.signIn(mail, chosen)
                            family.forgetJoin()
                        }
                        onDone()
                    }
                },
                onPassword = {
                    run {
                        email = family.joinEmail
                        withContext(Dispatchers.IO) { family.joinFinished() }
                        waiting = false; showPassword = true
                    }
                },
                onCancel = { family.forgetJoin(); waiting = false })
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
                app.bipconnect.NearbyHomes(enabled = !busy)
                var showProvision by remember { mutableStateOf(false) }
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { showProvision = true }) {
                    Text("Set up a new Bip Home")
                }
                if (showProvision) app.bipconnect.ProvisionHomeDialog { showProvision = false }
                Text("Joining a family? Scan the invite your family's admin shows you. Setting up your own server? Type its address, " +
                    "or scan the QR code the BipPic home installer shows.",
                    color = Palette.muted)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    activity.scan({ text -> scannedInvite(text) }, "Scan the invite QR code")
                }) { Text("Join with an invite") }
                TypeACode(busy, onJoin = { activity.join.value = it }, onError = { error = it })
                FrameButton(busy) { activity.scan({ text -> scannedFrame(text) }, "Scan the photo frame's code") }
                var address by remember { mutableStateOf("") }
                OutlinedTextField(address, { address = it.trim() }, label = { Text("Server address") },
                    placeholder = { Text("photos.example.org") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && address.contains("."), modifier = Modifier.fillMaxWidth(), onClick = {
                    run { useServer(Immich.normalize(address)) }
                }) { Text(if (busy) "Checking…" else "Continue") }
            }
            else -> {
                Text("Your family's photos, on your own server.", color = Palette.muted)
                if (pinnedHome) Text("Home (pinned certificate). Passkeys need Tailscale or your own domain; here sign in with your password.",
                    color = Palette.muted, fontSize = 12.sp)
                Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = { startPasskey() }) {
                    Text(if (busy) "Opening…" else "Sign in with passkey")
                }
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    activity.scan({ text -> scannedInvite(text) }, "Scan the invite QR code")
                }) { Text("Join with an invite") }
                TypeACode(busy, onJoin = { activity.join.value = it }, onError = { error = it })
                FrameButton(busy) { activity.scan({ text -> scannedFrame(text) }, "Scan the photo frame's code") }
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

/** "This tablet is a photo frame": a tablet (an old one is fine) shows the family's photos, set up from a phone. */
@Composable
private fun FrameButton(busy: Boolean, onScan: () -> Unit) {
    TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onScan) { Text("This tablet is a photo frame") }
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
    // A child with no email signs in with a kid's sign-in QR code instead (owner, 2026-12-01).
    Text("A child without email? Ask for a kid's sign-in QR code instead: no email or password needed.", fontSize = 12.sp,
        color = Palette.muted)
    Button(enabled = !busy && name.isNotBlank() && email.contains("@"), modifier = Modifier.fillMaxWidth(),
        onClick = { onSend(name, email) }) { Text(if (busy) "Sending…" else "Send") }
    TextButton(onClick = onCancel) { Text("Cancel") }
}

/** A friend invite: one tap and this phone sees what the family shares with friends (no family account at all). */
@Composable
private fun FriendSignIn(name: String, busy: Boolean, onJoin: () -> Unit, onCancel: () -> Unit) {
    Text("Join as a friend?", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    Text("This invite is for ${name.ifBlank { "a friend" }}. You'll see only the photos this family shares with friends: " +
        "no email, no password. They can stop sharing or remove you at any time.", color = Palette.muted)
    Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onJoin) { Text(if (busy) "Joining…" else "Join") }
    TextButton(onClick = onCancel) { Text("Cancel") }
}

/** A kid's sign-in QR code: one tap and this phone is signed in as that kid (no email, no password, no passkey). */
@Composable
private fun KidSignIn(name: String, busy: Boolean, onSignIn: () -> Unit, onCancel: () -> Unit) {
    Text("Sign in as ${name.ifBlank { "this kid" }}?", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    Text("This code signs this phone in as ${name.ifBlank { "the kid it was made for" }}. No email, no password. " +
        "A parent can sign this phone out from their own phone.", color = Palette.muted)
    Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onSignIn) { Text(if (busy) "Signing in…" else "Sign in") }
    TextButton(onClick = onCancel) { Text("Cancel") }
}

@Composable
private fun JoinWaiting(activity: MainActivity, family: Family, pinnedHome: Boolean, busy: Boolean, onPasskeyReady: () -> Unit,
                        onFriendApproved: () -> Unit, onKidApproved: () -> Unit,
                        onChoosePassword: (String) -> Unit, onPassword: () -> Unit, onCancel: () -> Unit) {
    var status by remember { mutableStateOf("pending") }
    var setupUrl by remember { mutableStateOf<String?>(null) }
    var passkeyMade by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { withContext(Dispatchers.IO) { family.joinStatus() } }.onSuccess { (s, url) -> status = s; setupUrl = url }
            if (status == "pending") kotlinx.coroutines.delay(5_000) else break
        }
    }
    AlsoJoinVideos(activity, family)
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
            if (family.pendingFriend) {
                // A friend invite, now approved: this phone gets its friend key by itself.
                LaunchedEffect(Unit) { onFriendApproved() }
                Text("Opening what's shared with you…", color = Palette.muted)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onFriendApproved) { Text("Try again") }
            } else if (family.pendingKid) {
                // A kid's sign-in code, now approved: this phone signs in by itself (no email, no password).
                LaunchedEffect(Unit) { onKidApproved() }
                Text("Signing this phone in…", color = Palette.muted)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = onKidApproved) { Text("Try again") }
            } else if (pinnedHome) {
                // "Home Wi-Fi only" circle: passkeys need a real domain or Tailscale, so it's a password here.
                ChoosePassword(busy, onChoosePassword)
                TextButton(onClick = onPassword) { Text("I already have a password") }
            } else if (!passkeyMade) {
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

/**
 * A circle invite (photos and videos in one QR code): BipPlay's own invite link, opened in BipPlay.
 * Not installed yet: the invite page, which has BipPlay to download (and its own "Open it").
 */
@Composable
private fun AlsoJoinVideos(activity: MainActivity, family: Family) {
    var link by remember { mutableStateOf(family.videosLink) }
    val open = link ?: return
    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
        val page = family.videosPage
        val opened = runCatching {
            activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(open)))
        }.isSuccess
        if (!opened && page != null) activity.openPage(page)
        if (opened) { family.videosOpened(); link = null }
    }) { Text("Also join videos in BipPlay") }
}

/** "Home Wi-Fi only" circle: the approved person chooses their password (twice, show/hide). */
@Composable
private fun ChoosePassword(busy: Boolean, onChoose: (String) -> Unit) {
    var pass by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    Text("Choose your password", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Text("This circle is a home server: you sign in with a password (at least 10 characters). " +
        "BipPic keeps only a key for this phone, never the password.", color = Palette.muted)
    val hide = if (show) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation()
    OutlinedTextField(pass, { pass = it }, label = { Text("Password") }, singleLine = true, visualTransformation = hide,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(again, { again = it }, label = { Text("Same password again") }, singleLine = true, visualTransformation = hide,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") }
    if (again.isNotEmpty() && again != pass) Text("The two are not the same", color = MaterialTheme.colorScheme.error)
    Button(enabled = !busy && pass.length >= 10 && pass == again, modifier = Modifier.fillMaxWidth(),
        onClick = { onChoose(pass) }) { Text(if (busy) "Signing in…" else "Save and sign in") }
}

@Composable
private fun Main(activity: MainActivity, onSignedOut: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // Main outlives full-screen viewers, settings and other tabs. Keep coordinates, not media.
    val timelineState = rememberLazyListState()
    var timelineFilter by rememberSaveable { mutableStateOf(Library.Filter.ALL) }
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

    // Free up space: only what the person chose and approved, now (never by itself). Android moves it to
    // its trash (recoverable 30 days).
    var pendingTrash by remember { mutableStateOf(listOf<app.bippic.library.LibraryDb.Local>()) }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) {
            val done = pendingTrash
            scope.launch { withContext(Dispatchers.IO) { SmartStorage.afterTrashed(activity, done) }; version++ }
        }
        pendingTrash = emptyList()
    }
    val removeApproved: suspend (List<app.bippic.library.LibraryDb.Local>) -> Unit = { approved ->
        // Only items the server confirms right now, file by file (nothing if it can't be reached).
        val items = withContext(Dispatchers.IO) { SmartStorage.verifiedOnServer(activity, approved) }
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
    fun afterPermissions() {
        LibraryBackupWorker.schedule(activity)
        LibraryBackupWorker.runNow(activity, manual = false)   // does nothing when automatic backup is off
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
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { afterPermissions() }
    // Ask only for what is still missing. Someone who chose "selected photos only" (Android 14+) is not
    // asked again at every start: Android would open its photo picker each time (owner, 2026-11-30).
    // Settings > Backup explains the limit and offers "Allow all photos".
    LaunchedEffect(Unit) {
        val granted = { perm: String -> androidx.core.content.ContextCompat.checkSelfPermission(activity, perm) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED }
        val media = setOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val limited = Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        val missing = permissions.filter { !granted(it) && !(limited && it in media) }
        if (missing.isEmpty()) afterPermissions() else ask.launch(missing.toTypedArray())
    }

    // A tapped notification: go where it points.
    val target = activity.openTarget.value
    LaunchedEffect(target) {
        when (target) {
            "sharing" -> { overlays = emptyList(); tab = 4 }
            "family" -> push(Overlay.Family)
            "digest" -> { overlays = emptyList(); tab = 4; push(Overlay.Digest) }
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
            Overlay.Settings -> AppSettings(activity, onBack = pop, freeUp = { approved -> scope.launch { removeApproved(approved) } },
                onSignedOut = onSignedOut, onFamily = { push(Overlay.Family) }, onTour = { push(Overlay.Tour) },
                onPrivacy = { push(Overlay.Privacy) })
            Overlay.Family -> FamilyScreen(onBack = pop)
            Overlay.Frames -> FramesScreen(activity, onBack = pop)
            Overlay.Digest -> DigestScreen(onBack = pop, onSlideshow = { list, i -> push(Overlay.Slideshow(list, i)) })
            Overlay.People -> PeopleScreen(onBack = pop, push = push)
            Overlay.Map -> MapScreen(onBack = pop, push = push)
            Overlay.Vault -> VaultRoot(activity, onClose = pop)
            Overlay.Tour -> TourScreen(onDone = pop)
            // Its backup action goes back to Settings when it was opened from there, else opens Settings.
            Overlay.Privacy -> PrivacyCheckScreen(onBack = pop, onFamily = { push(Overlay.Family) }, onFrames = { push(Overlay.Frames) }, onSettings = {
                if (overlays.dropLast(1).lastOrNull() == Overlay.Settings) pop() else push(Overlay.Settings)
            })
        }
        return
    }

    Scaffold(
        containerColor = Palette.ground,
        bottomBar = {
            if (!SelectionUi.active) NavigationBar(containerColor = Palette.card) {
                val colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Palette.ground, indicatorColor = Palette.blue,
                    selectedTextColor = Palette.blue, unselectedIconColor = Palette.muted,
                    unselectedTextColor = Palette.muted,
                )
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
                    galleryState = timelineState, filter = timelineFilter, onFilter = { timelineFilter = it },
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
