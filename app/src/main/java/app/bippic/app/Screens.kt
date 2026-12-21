package app.bippic.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import kotlinx.coroutines.launch
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import kotlinx.coroutines.CancellationException
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import app.bippic.immich.Immich
import app.bippic.library.Images
import app.bippic.library.Item
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

// ---------- server queries (Immich search API) ----------

private fun assets(json: String): List<Item> {
    val items = JSONObject(json).getJSONObject("assets").getJSONArray("items")
    return (0 until items.length()).map { itemOf(items.getJSONObject(it)) }
}

private fun smartSearch(immich: Immich, query: String) =
    assets(immich.post("/api/search/smart", JSONObject().put("query", query).put("size", 150)))

private fun metadataSearch(immich: Immich, filter: JSONObject) =
    assets(immich.post("/api/search/metadata", filter.put("size", 500).put("order", "desc").put("withExif", true)))

@Composable
private fun Section(text: String) {
    Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 18.dp, top = 18.dp, bottom = 8.dp))
}

@Composable
private fun ServerImage(load: suspend () -> File?, modifier: Modifier) {
    var file by remember { mutableStateOf<File?>(null) }
    LaunchedEffect(Unit) { file = load() }
    Box(modifier.background(Palette.tile)) {
        file?.let { AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

// ---------- results (search, person, place, album) ----------

@Composable
fun ResultsScreen(r: Overlay.Results, onOpen: (List<Item>, Int) -> Unit, onBack: () -> Unit) {
    var retry by remember(r) { mutableStateOf(0) }
    val result by produceState<Result<List<Item>>?>(null, r, retry) {
        value = null
        value = try {
            Result.success(withContext(Dispatchers.IO) { r.load() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    val items = result?.getOrNull()
    val failed = result?.isFailure == true
    Column(Modifier.fillMaxSize()) {
        var share by remember { mutableStateOf(false) }
        var shared by remember { mutableStateOf<String?>(null) }
        PageHeader(r.title, onBack, sub = if (failed) "Could not load" else shared ?: items?.let { "${it.size} found" }) {
            // A whole album, "Who can see this?" (public build only: circles).
            if (r.album && app.bippic.BuildConfig.CIRCLES && !items.isNullOrEmpty())
                IconButton(onClick = { share = true }) { Icon(Icons.Default.Share, "Share this album") }
        }
        if (share) items?.let { WhoCanSeeSheet(it, title = r.title, albumId = r.albumId, onDismiss = { share = false }) { msg -> share = false; shared = msg } }
        val list = items
        when {
            failed -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Could not load these photos. Check your connection and try again.", color = Palette.muted)
                Button(onClick = { retry++ }) { Text("Try again") }
            }
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Text("Nothing found.", color = Palette.muted, modifier = Modifier.padding(24.dp))
            else -> Gallery(list, Layout.load(LocalContext.current), onOpen = { onOpen(list, it) }, state = r.scrollState)
        }
    }
}

// ---------- Search ----------

@Composable
fun SearchScreen(push: (Overlay) -> Unit) {
    val context = LocalContext.current
    val immich = remember { Immich.get(context) }
    var query by remember { mutableStateOf("") }
    val people by produceState(emptyList<Pair<String, String>>()) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val arr = JSONObject(immich.get("/api/people?size=40")).getJSONArray("people")
                (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("isHidden") && it.optString("name").isNotBlank() }
                    .map { it.getString("id") to it.getString("name") }
            }
        }.getOrDefault(emptyList())
    }
    val places by produceState(emptyList<Pair<String, String>>()) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val arr = JSONArray(immich.get("/api/search/explore"))
                val city = (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optString("fieldName").contains("city") }
                val items = city?.getJSONArray("items") ?: JSONArray()
                (0 until items.length()).map { items.getJSONObject(it) }.map { it.getString("value") to it.getJSONObject("data").getString("id") }
            }
        }.getOrDefault(emptyList())
    }
    val search = {
        val q = query.trim()
        if (q.isNotEmpty()) push(Overlay.Results("“$q”") { smartSearch(immich, q) })
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TabHeader("Search", onSettings = { push(Overlay.Settings) }, sub = "Words, people and places")
        OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            placeholder = { Text("beach at sunset, birthday cake, red car…") },
            leadingIcon = { Icon(Icons.Default.Search, null) }, shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
        Text("Describe it in your own words, in any language. Finds text in photos too.", fontSize = 12.sp, color = Palette.muted,
            modifier = Modifier.padding(horizontal = 18.dp))
        Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.material3.OutlinedButton(onClick = { push(Overlay.People) }) { Text("All people") }
            androidx.compose.material3.OutlinedButton(onClick = { push(Overlay.Map) }) { Text("Places on the map") }
        }
        if (people.isNotEmpty()) {
            Section("People")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                people.forEach { (id, name) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(64.dp).clickable {
                        push(Overlay.Results(name) { metadataSearch(immich, JSONObject().put("personIds", JSONArray().put(id))) })
                    }) {
                        ServerImage({ Images.face(context, id) }, Modifier.size(60.dp).clip(CircleShape))
                        Text(name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        if (places.isNotEmpty()) {
            Section("Places")
            places.take(12).chunked(2).forEach { row ->
                Row(Modifier.padding(horizontal = 18.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (city, assetId) ->
                        Box(Modifier.weight(1f).height(84.dp).clip(RoundedCornerShape(14.dp)).clickable {
                            push(Overlay.Results(city) { metadataSearch(immich, JSONObject().put("city", city)) })
                        }) {
                            ServerImage({ Images.thumbnail(context, assetId) }, Modifier.fillMaxSize())
                            Text(city, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.align(Alignment.BottomStart)
                                .fillMaxWidth().background(Color(0x66000000)).padding(8.dp))
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------- Memories ----------

@Composable
fun MemoriesScreen(push: (Overlay) -> Unit) {
    val context = LocalContext.current
    val immich = remember { Immich.get(context) }
    val memories by produceState<List<Pair<String, List<Item>>>?>(null) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val arr = JSONArray(immich.get("/api/memories?for=${LocalDate.now()}"))
                val thisYear = LocalDate.now().year
                (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { m ->
                    val a = m.getJSONArray("assets")
                    val items = (0 until a.length()).map { itemOf(a.getJSONObject(it)) }
                    if (items.isEmpty()) null else {
                        val year = m.optJSONObject("data")?.optInt("year") ?: 0
                        val ago = thisYear - year
                        (if (year > 0) (if (ago == 1) "1 year ago today" else "$ago years ago today") else "Memory") to items
                    }
                }
            }
        }.getOrDefault(emptyList())
    }
    val places by produceState(emptyList<Pair<String, Int>>()) {
        value = withContext(Dispatchers.IO) {
            LibraryDb.get(context).remote().mapNotNull { it.city }.groupingBy { it }.eachCount().entries
                .sortedByDescending { it.value }.take(8).map { it.key to it.value }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TabHeader("Memories", onSettings = { push(Overlay.Settings) }, sub = "On this day, and the places you've been")
        val list = memories
        when {
            list == null -> CircularProgressIndicator(Modifier.padding(24.dp))
            list.isEmpty() -> Text("No memories for today yet. They appear as your library grows.", color = Palette.muted,
                modifier = Modifier.padding(18.dp))
            else -> {
                val (title, items) = list.first()
                Box(Modifier.padding(18.dp).fillMaxWidth().height(300.dp).clip(RoundedCornerShape(22.dp))
                    .clickable { push(Overlay.Slideshow(items, 0)) }) {
                    ServerImage({ items.first().assetId?.let { Images.preview(context, items.first()) } }, Modifier.fillMaxSize())
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x61000000)).padding(18.dp)) {
                        Text(title.uppercase(), color = Palette.amber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("${items.size} photos and videos", color = Color.White, fontSize = 13.sp)
                    }
                    Box(Modifier.align(Alignment.TopEnd).padding(16.dp).size(48.dp).clip(CircleShape).background(Color(0xE6FFFFFF)),
                        contentAlignment = Alignment.Center) { Icon(Icons.Default.PlayArrow, "Play", tint = Palette.ground) }
                }
                list.drop(1).forEach { (t, its) ->
                    Row(Modifier.fillMaxWidth().clickable { push(Overlay.Viewer(its, 0)) }.padding(horizontal = 18.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Thumb(its.first(), Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)))
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(t, fontWeight = FontWeight.SemiBold); Text("${its.size} items", fontSize = 12.sp, color = Palette.muted)
                        }
                    }
                }
            }
        }
        if (places.isNotEmpty()) {
            Section("Places you've been")
            Text("See them on the map", color = Palette.blue, modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                .clickable { push(Overlay.Map) })
            places.forEach { (city, n) ->
                Row(Modifier.fillMaxWidth().clickable {
                    push(Overlay.Results(city) { metadataSearch(immich, JSONObject().put("city", city)) })
                }.padding(horizontal = 18.dp, vertical = 10.dp)) {
                    Text(city, Modifier.weight(1f)); Text("$n", color = Palette.muted)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------- Albums and Sharing ----------

@Composable
fun AlbumsScreen(push: (Overlay) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TabHeader("Albums", onSettings = { push(Overlay.Settings) }, sub = "Yours and the ones shared with you")
        Row(Modifier.padding(18.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF14201A))
            .clickable { push(Overlay.Vault) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1F3A2C)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Lock, null, tint = Palette.green)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text("Private vault", fontWeight = FontWeight.SemiBold)
                Text("End-to-end encrypted · only your phones can open it", fontSize = 12.sp, color = Color(0xFFA9C4B6))
            }
            Icon(Icons.Default.ChevronRight, null, tint = Color(0xFFA9C4B6))
        }
        AlbumGrid(push, shared = false)
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The album cards, two per row: all albums, or only the shared ones ([shared], on the Family tab).
 * Tap opens it; long-press keeps it off the family TV.
 */
@Composable
fun AlbumGrid(push: (Overlay) -> Unit, shared: Boolean) {
    val context = LocalContext.current
    val immich = remember { Immich.get(context) }
    var neverOnTv by remember { mutableStateOf<Pair<String, String>?>(null) }
    var tvMessage by remember { mutableStateOf<String?>(null) }
    val tvScope = androidx.compose.runtime.rememberCoroutineScope()
    neverOnTv?.let { (id, name) ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { neverOnTv = null },
            title = { Text("Never show “$name” on the TV?") },
            text = { Text("Its photos, and the ones you add later, stay off the family TV. You can undo it in Settings.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    neverOnTv = null
                    tvScope.launch {
                        tvMessage = runCatching {
                            withContext(Dispatchers.IO) {
                                app.bippic.immich.FamilyTv.hide(context,
                                    app.bippic.immich.FamilyTv.idsOf(context, "album", id), "album", id, name)
                            }
                        }.fold({ "“$name” won't appear on the family TV" }, { it.message })
                    }
                }) { Text("Never on TV") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { neverOnTv = null }) { Text("Cancel") } },
        )
    }
    val albums by produceState<List<JSONObject>?>(null, shared) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val arr = JSONArray(immich.get("/api/albums" + if (shared) "?isShared=true" else ""))
                (0 until arr.length()).map { arr.getJSONObject(it) }
            }
        }.getOrDefault(emptyList())
    }
    Column {
        tvMessage?.let { Text(it, color = Palette.blue, modifier = Modifier.padding(horizontal = 18.dp)) }
        val list = albums
        when {
            list == null -> CircularProgressIndicator(Modifier.padding(24.dp))
            list.isEmpty() -> Text(if (shared) "No shared albums yet." else "No albums yet.", color = Palette.muted, modifier = Modifier.padding(18.dp))
            else -> list.chunked(2).forEach { row ->
                Row(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { a ->
                        val id = a.getString("id")
                        val name = a.optString("albumName", "Album")
                        val cover = a.optString("albumThumbnailAssetId").takeIf { it.isNotBlank() && it != "null" }
                        Column(Modifier.weight(1f).combinedClickable(
                            onClick = { push(Overlay.Results(name, album = true, albumId = id) { metadataSearch(immich, JSONObject().put("albumIds", JSONArray().put(id))) }) },
                            onLongClick = { neverOnTv = id to name },
                        )) {
                            ServerImage({ cover?.let { Images.thumbnail(context, it) } },
                                Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(14.dp)))
                            Text(name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text("${a.optInt("assetCount")} items" + if (a.optBoolean("shared")) " · shared" else "", fontSize = 12.sp, color = Palette.muted)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
