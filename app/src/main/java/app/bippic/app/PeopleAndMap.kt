package app.bippic.app

import android.graphics.Color as AColor
import android.graphics.PointF
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.bippic.immich.Immich
import app.bippic.immich.ImmichException
import app.bippic.library.Images
import app.bippic.library.Item
import app.bippic.library.LibraryDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

// ---------------------------------------------------------------- People

private data class Person(val id: String, val name: String, val hidden: Boolean)

/**
 * Everyone Immich recognised in the photos (faces are found on the server). Named people first;
 * tap to see their photos, long-press to name or hide someone.
 */
@Composable
fun PeopleScreen(onBack: () -> Unit, push: (Overlay) -> Unit) {
    val context = LocalContext.current
    val immich = remember { Immich.get(context) }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<Person?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val people by produceState<List<Person>?>(null, tick) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                val a = JSONObject(immich.get("/api/people?size=500&withHidden=false")).getJSONArray("people")
                (0 until a.length()).map { a.getJSONObject(it) }
                    .map { Person(it.getString("id"), it.optString("name"), it.optBoolean("isHidden")) }
            }
        }.getOrDefault(emptyList())
    }
    val named = people.orEmpty().filter { it.name.isNotBlank() }.sortedBy { it.name.lowercase() }
    val unnamed = people.orEmpty().filter { it.name.isBlank() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.statusBarsPadding().padding(start = Gold.s2, top = Gold.s3), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column {
                Text("People", style = MaterialTheme.typography.headlineMedium)
                Text("Faces found by your server · long-press to name", style = MaterialTheme.typography.labelMedium, color = Palette.muted)
            }
        }
        message?.let { Text(it, color = Palette.amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = Gold.s4)) }
        LazyVerticalGrid(GridCells.Adaptive(96.dp()), Modifier.fillMaxSize().padding(horizontal = Gold.s3),
            horizontalArrangement = Arrangement.spacedBy(Gold.s4), verticalArrangement = Arrangement.spacedBy(Gold.s4)) {
            if (named.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Text("Named", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Gold.s3)) }
                items(named, key = { it.id }) { p -> Face(p, onOpen = { open(push, immich, p) }, onEdit = { editing = p }) }
            }
            if (unnamed.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Text("Who are they?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = Gold.s4)) }
                items(unnamed, key = { it.id }) { p -> Face(p, onOpen = { open(push, immich, p) }, onEdit = { editing = p }) }
            }
        }
    }
    editing?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (p.name.isBlank()) "Who is this?" else "Rename ${p.name}") },
            text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, placeholder = { Text("Name") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    editing = null
                    scope.launch { update(immich, p.id, JSONObject().put("name", name.trim()))?.let { message = it }; tick++ }
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        editing = null
                        scope.launch {
                            message = runCatching {
                                withContext(Dispatchers.IO) {
                                    val ids = app.bippic.immich.FamilyTv.idsOf(context, "person", p.id)
                                    app.bippic.immich.FamilyTv.hide(context, ids, "person", p.id, p.name.ifBlank { "Someone" })
                                }
                            }.fold({ "${p.name.ifBlank { "This person" }} won't appear on the family TV" }, { it.message })
                        }
                    }) { Text("Not on TV") }
                    TextButton(onClick = {
                        editing = null
                        scope.launch { update(immich, p.id, JSONObject().put("isHidden", true))?.let { message = it }; tick++ }
                    }) { Text("Hide face") }
                }
            },
        )
    }
}

private fun open(push: (Overlay) -> Unit, immich: Immich, p: Person) {
    push(Overlay.Results(p.name.ifBlank { "Someone" }) {
        val a = JSONObject(immich.post("/api/search/metadata", JSONObject().put("personIds", JSONArray().put(p.id))
            .put("size", 500).put("order", "desc").put("withExif", true))).getJSONObject("assets").getJSONArray("items")
        (0 until a.length()).map { itemOf(a.getJSONObject(it)) }
    })
}

/** Null on success, else a message (an older sign-in may lack the "update people" permission). */
private suspend fun update(immich: Immich, id: String, body: JSONObject): String? = runCatching {
    withContext(Dispatchers.IO) { immich.put("/api/people/$id", body) }; null
}.getOrElse { e ->
    if (e is ImmichException && e.code == 403) "To name people, sign out of BipPic and sign in again once (it asks for one more permission)."
    else e.message ?: "Couldn't reach the server"
}

@Composable
private fun Face(p: Person, onOpen: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    val file by produceState<java.io.File?>(null, p.id) { value = Images.face(context, p.id) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.combinedClickable(onClick = onOpen, onLongClick = onEdit)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape).background(Palette.tile)) {
            file?.let { coil3.compose.AsyncImage(it, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Text(p.name.ifBlank { "Add a name" }, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (p.name.isBlank()) Palette.blue else Palette.text, modifier = Modifier.padding(top = Gold.s2))
    }
}

private fun Int.dp() = androidx.compose.ui.unit.Dp(this.toFloat())

// ---------------------------------------------------------------- Map

/**
 * Where the photos were taken, on an open map (MapLibre + OpenFreeMap: no Google, no key, no
 * tracking). Nearby photos gather into glowing bubbles with their count; tap one to see them.
 */
@Composable
fun MapScreen(onBack: () -> Unit, push: (Overlay) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var count by remember { mutableIntStateOf(-1) }
    var problem by remember { mutableStateOf<String?>(null) }
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        mapView.onStart(); mapView.onResume()
        onDispose { lifecycle.removeObserver(obs); mapView.onPause(); mapView.onStop(); mapView.onDestroy() }
    }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize().background(Palette.ground)) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        Row(Modifier.statusBarsPadding().padding(Gold.s3).clip(Gold.pill).background(Color(0xCC0B0F14))
            .padding(end = Gold.s4), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(problem?.let { "Map · $it" } ?: if (count < 0) "Map · loading your photos…" else "Map · %,d photos".format(count),
                style = MaterialTheme.typography.titleSmall)
        }
    }
    DisposableEffect(mapView) {
        mapView.getMapAsync { map ->
            map.setStyle(Style.Builder().fromUri(STYLE)) { style ->
                scope.launch {
                    val markers = runCatching {
                        withContext(Dispatchers.IO) { JSONArray(Immich.get(context).get("/api/map/markers")) }
                    }.onFailure { e ->
                        android.util.Log.w("BipPicMap", "markers failed", e)
                        problem = if (e is ImmichException && e.code == 403) "sign out and in again to allow the map"
                                  else "couldn't load photos: ${e.message}"
                    }.getOrNull() ?: JSONArray()
                    val features = (0 until markers.length()).map { markers.getJSONObject(it) }.mapNotNull { m ->
                        val lat = m.optDouble("lat", Double.NaN); val lon = m.optDouble("lon", Double.NaN)
                        if (lat.isNaN() || lon.isNaN()) null
                        else Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply { addStringProperty("id", m.optString("id")) }
                    }
                    android.util.Log.i("BipPicMap", "markers: ${markers.length()}, placed: ${features.size}")
                    count = features.size
                    val source = GeoJsonSource("photos", FeatureCollection.fromFeatures(features),
                        GeoJsonOptions().withCluster(true).withClusterRadius(48).withClusterMaxZoom(15))
                    style.addSource(source)
                    style.addLayer(CircleLayer("clusters", "photos").withProperties(
                        PropertyFactory.circleColor(Expression.step(Expression.get("point_count"), Expression.color(AColor.parseColor("#8AB4FF")),
                            Expression.stop(10, Expression.color(AColor.parseColor("#F2B35B"))),
                            Expression.stop(100, Expression.color(AColor.parseColor("#FF6B8B"))))),
                        PropertyFactory.circleRadius(Expression.step(Expression.get("point_count"), Expression.literal(16f),
                            Expression.stop(10, 21f), Expression.stop(100, 27f), Expression.stop(1000, 34f))),
                        PropertyFactory.circleOpacity(0.9f),
                        PropertyFactory.circleStrokeColor(AColor.WHITE), PropertyFactory.circleStrokeWidth(2f),
                    ).withFilter(Expression.has("point_count")))
                    style.addLayer(SymbolLayer("cluster-count", "photos").withProperties(
                        PropertyFactory.textField(Expression.toString(Expression.get("point_count"))),
                        PropertyFactory.textSize(13f), PropertyFactory.textColor(AColor.parseColor("#0B0F14")),
                        PropertyFactory.textFont(arrayOf("Noto Sans Bold")),          // a font OpenFreeMap serves
                        PropertyFactory.textAllowOverlap(true),
                    ).withFilter(Expression.has("point_count")))
                    style.addLayer(CircleLayer("single", "photos").withProperties(
                        PropertyFactory.circleColor(AColor.parseColor("#7DD3A8")), PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleStrokeColor(AColor.WHITE), PropertyFactory.circleStrokeWidth(2f),
                    ).withFilter(Expression.not(Expression.has("point_count"))))
                    if (features.isNotEmpty()) {
                        val pts = features.map { (it.geometry() as Point).let { p -> LatLng(p.latitude(), p.longitude()) } }
                        runCatching {
                            if (pts.size == 1) map.moveCamera(CameraUpdateFactory.newLatLngZoom(pts[0], 10.0))
                            else map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(pts).build(), 80))
                        }.onFailure { android.util.Log.w("BipPicMap", "camera", it); map.moveCamera(CameraUpdateFactory.newLatLngZoom(pts[0], 4.0)) }
                    }
                    map.addOnMapClickListener { at ->
                        val px: PointF = map.projection.toScreenLocation(at)
                        val hit = map.queryRenderedFeatures(px, "clusters", "single").firstOrNull() ?: return@addOnMapClickListener false
                        val ids = if (hit.hasProperty("point_count")) {
                            source.getClusterLeaves(hit, 2000, 0).features()?.mapNotNull { it.getStringProperty("id") }.orEmpty()
                        } else listOfNotNull(hit.getStringProperty("id"))
                        if (ids.isNotEmpty()) push(Overlay.Results("${ids.size} here") { itemsFor(context, ids) })
                        true
                    }
                }
            }
        }
        onDispose { }
    }
}

/** Server items for asset ids (from this phone's copy of the timeline, newest first). */
private fun itemsFor(context: android.content.Context, ids: List<String>): List<Item> {
    val db = LibraryDb.get(context)
    val offline = db.offline()
    return ids.chunked(500).flatMap { chunk ->
        db.remote("id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
    }.sortedByDescending { it.taken }.map { r ->
        Item("r:${r.id}", r.id, null, r.taken, r.isVideo, r.durationMs, r.favourite, r.city, offline[r.id], r.ratio.takeIf { it > 0f } ?: 1f)
    }
}

private const val STYLE = "https://tiles.openfreemap.org/styles/liberty"
