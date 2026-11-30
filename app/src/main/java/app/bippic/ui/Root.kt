package app.bippic.ui

import android.Manifest
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.bippic.MainActivity
import app.bippic.backup.BackupWorker
import app.bippic.data.Account
import app.bippic.data.LocalDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Colors = darkColorScheme(
    primary = Color(0xFF8AB4FF),
    background = Color(0xFF0B0F14),
    surface = Color(0xFF0B0F14),
    surfaceVariant = Color(0xFF1A2129),
)

/** What a list screen shows. */
sealed interface Shelf {
    data object Timeline : Shelf
    data object Favourites : Shelf
    data object Trash : Shelf
    data class InAlbum(val album: LocalDb.Album) : Shelf
}

/** The Private vault (end-to-end encrypted, its own small server). Opened from Albums. */
@Composable
fun VaultRoot(activity: MainActivity, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val account = remember { Account.get(activity) }
    var state by remember { mutableStateOf(account.state()) }
    val refresh = { state = account.state() }

    // The recovery key must not end up in screenshots or the app switcher.
    DisposableEffect(state) {
        if (state == Account.State.NEEDS_RECOVERY_CHECK) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { }
    }

    MaterialTheme(colorScheme = Colors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (state) {
                Account.State.NOT_PAIRED -> PairScreen(activity, account, refresh)
                Account.State.NEEDS_NEW_KEYS -> NewKeysScreen(account, refresh)
                Account.State.NEEDS_RECOVERY_CHECK -> RecoveryKeyScreen(account, refresh)
                Account.State.NEEDS_UNLOCK -> UnlockScreen(account, refresh)
                Account.State.READY -> Library(activity, account) { refresh() }
            }
        }
    }
}

@Composable
private fun Library(activity: MainActivity, account: Account, onSignedOut: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var shelf by remember { mutableStateOf<Shelf?>(null) }
    var viewing by remember { mutableStateOf<Pair<List<LocalDb.Photo>, Int>?>(null) }
    var version by remember { mutableIntStateOf(0) }       // bumps when the local copy changed

    val permissions = buildList {
        if (Build.VERSION.SDK_INT >= 33) {
            add(Manifest.permission.READ_MEDIA_IMAGES); add(Manifest.permission.READ_MEDIA_VIDEO)
            add(Manifest.permission.POST_NOTIFICATIONS)
        } else add(Manifest.permission.READ_EXTERNAL_STORAGE)
        add(Manifest.permission.ACCESS_MEDIA_LOCATION)
    }.toTypedArray()
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        BackupWorker.schedule(activity)
        BackupWorker.runNow(activity)
    }
    LaunchedEffect(Unit) {
        askPermissions.launch(permissions)
        runCatching { withContext(Dispatchers.IO) { account.sync() } }
        version++
    }

    viewing?.let { (list, index) ->
        BackHandler { viewing = null }
        Viewer(account, list, index, onChanged = { version++ }, onClose = { viewing = null })
        return
    }
    shelf?.let { s ->
        BackHandler { shelf = null }
        PhotoGrid(account, s, version, onOpen = { list, i -> viewing = list to i }, onBack = { shelf = null })
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceVariant) {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.Photo, null) }, label = { Text("Photos") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("Albums") })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.Settings, null) }, label = { Text("Settings") })
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> PhotoGrid(account, Shelf.Timeline, version, onOpen = { list, i -> viewing = list to i }, onBack = null,
                    onRefresh = { runCatching { withContext(Dispatchers.IO) { account.sync() } }; version++ })
                1 -> AlbumsScreen(account, version, onOpen = { shelf = it })
                else -> SettingsScreen(activity, account, onSignedOut)
            }
        }
    }
}
