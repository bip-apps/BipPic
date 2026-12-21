package app.bippic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.bippic.immich.Immich

// One header style for the whole app, so every page reads the same way:
//  - a tab (Photos, Search, Memories, Albums, Family): big title on the left, your initial (with a
//    small gear) on the right. It always opens Settings, on every tab, at the same spot.
//  - a page opened from a tab (People, Map, an album, Settings…): back arrow, smaller title.

/** Header of a main tab. [actions] sit just before the Settings button. */
@Composable
fun TabHeader(title: String, onSettings: () -> Unit, sub: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = Gold.s5, end = Gold.s3, top = Gold.s3, bottom = Gold.s3),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            sub?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Palette.muted) }
        }
        actions()
        SettingsButton(onSettings)
    }
}

/** Header of a page opened over the tabs: back, title, optional line under it and actions. */
@Composable
fun PageHeader(title: String, onBack: () -> Unit, sub: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = Gold.s2, end = Gold.s3, top = Gold.s3, bottom = Gold.s3),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            sub?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Palette.muted) }
        }
        actions()
    }
}

/**
 * Your initial in a blue circle with a small gear on its corner: the one way into Settings, on every
 * tab. The gear says what it opens (a first-time tester didn't guess that the initial was Settings).
 */
@Composable
fun SettingsButton(onClick: () -> Unit) {
    val context = LocalContext.current
    val initial = remember { Immich.get(context).userName.take(1).uppercase() }
    Box(Modifier.padding(start = Gold.s1).size(48.dp).clip(CircleShape).clickable(onClick = onClick)
        .semantics(mergeDescendants = true) { contentDescription = "Settings"; role = Role.Button }) {
        Box(Modifier.align(Alignment.Center).size(40.dp).clip(CircleShape).background(Palette.blue), contentAlignment = Alignment.Center) {
            Text(initial, color = Palette.ground, fontWeight = FontWeight.Bold)
        }
        Box(Modifier.align(Alignment.BottomEnd).size(18.dp).clip(CircleShape).background(Palette.card),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Settings, contentDescription = null, tint = Palette.text, modifier = Modifier.size(14.dp))
        }
    }
}
