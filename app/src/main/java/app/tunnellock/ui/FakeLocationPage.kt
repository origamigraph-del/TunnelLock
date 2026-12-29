package app.tunnellock.ui

import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.TunnelLockApp
import app.tunnellock.core.geo.CoordinateParser
import app.tunnellock.core.geo.Coordinates
import app.tunnellock.core.geo.Countries
import app.tunnellock.core.geo.LocationMatch
import app.tunnellock.data.SavedLocation
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.LocationCheck
import app.tunnellock.vpn.MockLocationService
import app.tunnellock.vpn.MockLocationState
import app.tunnellock.vpn.MockStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** The device-wide fake location. Only the personal copy can set it. */
@Composable
fun FakeLocationPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = (context.applicationContext as TunnelLockApp).store
    val current by store.mockLocation.collectAsStateWithLifecycle()
    val status by MockLocationState.status.collectAsStateWithLifecycle()
    val saved by store.savedLocations.collectAsStateWithLifecycle()
    // Start from the last point so re-enabling after a turn-off needs no re-entry.
    var text by remember { mutableStateOf(current.ifBlank { store.lastMockLocation }) }
    val parsed = CoordinateParser.parse(text)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var showMap by remember { mutableStateOf(false) }
    var showSave by remember { mutableStateOf(false) }

    if (showMap) {
        MapPickerDialog(
            initial = parsed,
            onCancel = { showMap = false },
            onConfirm = { lat, lng ->
                text = point(lat, lng, 6)
                showMap = false
            },
        )
    }
    if (showSave && parsed != null) {
        SavePlaceDialog(onDismiss = { showSave = false }) { name ->
            store.saveLocation(name, parsed.latitude, parsed.longitude)
            showSave = false
        }
    }

    // Looked up inside the app: the chosen place is not sent anywhere.
    val countries by produceState(emptyList<String>(), parsed) {
        value = parsed?.let { withContext(Dispatchers.Default) { Countries.at(it) } }.orEmpty()
    }
    var zone by remember { mutableStateOf(LocationCheck.timeZoneCountry()) }
    LifecycleResumeEffect(Unit) {
        // Back from the clock settings.
        zone = LocationCheck.timeZoneCountry()
        onPauseOrDispose { }
    }
    val natural by store.naturalLocation.collectAsStateWithLifecycle()

    FakeLocationContent(
        text = text,
        parsed = parsed,
        on = current.isNotBlank(),
        status = status,
        saved = saved,
        natural = natural,
        otherZone = LocationMatch(countries, server = null, timeZone = zone).takeIf { it.placeAndTimeZone == false },
        onNatural = store::setNaturalLocation,
        onClock = { runCatching { context.startActivity(Intent(Settings.ACTION_DATE_SETTINGS)) } },
        onText = { text = it },
        onBack = onBack,
        onMap = { showMap = true },
        onSave = { showSave = true },
        onRemove = { store.removeSavedLocation(it.name) },
        onDeveloperOptions = {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) } }
        },
        onStart = {
            permission.launch(android.Manifest.permission.ACCESS_FINE_LOCATION)
            store.setMockLocation(it.format())
            MockLocationService.start(context)
        },
        onStop = {
            store.setMockLocation("")
            MockLocationService.stop(context)
        },
    )
}

@Composable
fun FakeLocationContent(
    text: String,
    parsed: Coordinates?,
    on: Boolean,
    status: MockStatus,
    saved: List<SavedLocation>,
    natural: Boolean,
    /** Set when the phone's clock is on another country's time than the chosen place. */
    otherZone: LocationMatch?,
    onNatural: (Boolean) -> Unit,
    onClock: () -> Unit,
    onText: (String) -> Unit,
    onBack: () -> Unit,
    onMap: () -> Unit,
    onSave: () -> Unit,
    onRemove: (SavedLocation) -> Unit,
    onDeveloperOptions: () -> Unit,
    onStart: (Coordinates) -> Unit,
    onStop: () -> Unit,
) {
    val margin = Modifier.padding(horizontal = 20.dp)
    Page(
        header = { BackHeader(stringResource(R.string.hub_mock_title), onBack = onBack) },
        bottom = {
            BottomBar {
                if (on) {
                    BigButton(stringResource(R.string.hub_mock_stop), Modifier.weight(1f), onClick = onStop)
                    LineButton(stringResource(R.string.hub_mock_update), enabled = parsed != null) { parsed?.let(onStart) }
                } else {
                    BigButton(stringResource(R.string.hub_mock_start), Modifier.weight(1f), enabled = parsed != null) { parsed?.let(onStart) }
                }
            }
        },
    ) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LocationNotice(on, status, onDeveloperOptions, margin)
            Box(margin.fillMaxWidth().height(if (on) 170.dp else 200.dp).clip(RoundedCornerShape(20.dp))) {
                // A drawing, not a real map: opening this page must not ask a map server about the chosen place.
                Canvas(Modifier.fillMaxSize()) { mapDrawing() }
                MapPin(Modifier.align(Alignment.Center))
                Surface(
                    onClick = onMap,
                    shape = RoundedCornerShape(14.dp),
                    color = tl.surface,
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
                ) {
                    Row(
                        Modifier.heightIn(min = 44.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Icon(TunnelIcons.Pin, contentDescription = null, tint = tl.brand, modifier = Modifier.size(19.dp))
                        Text(stringResource(R.string.mock_pick_map), style = MaterialTheme.typography.titleSmall, color = tl.brand)
                    }
                }
            }
            Row(margin, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = onText,
                    singleLine = true,
                    isError = text.isNotBlank() && parsed == null,
                    label = { Text(stringResource(R.string.mock_coordinates)) },
                    placeholder = { Text("35.6892, 51.3890", style = LtrInput) },
                    textStyle = MaterialTheme.typography.bodyLarge.merge(LtrInput).copy(fontWeight = FontWeight.SemiBold),
                    colors = fieldColors(),
                    modifier = Modifier.weight(1f),
                )
                LineButton(
                    stringResource(R.string.mock_save),
                    Modifier.padding(top = 8.dp),
                    icon = TunnelIcons.Save,
                    enabled = parsed != null,
                    onClick = onSave,
                )
            }
            if (parsed == null && text.isNotBlank()) {
                val why = if (CoordinateParser.looksLikeUrl(text)) R.string.mock_link_no_coords else R.string.mock_bad_coords
                Text(stringResource(why), style = MaterialTheme.typography.bodySmall, color = tl.red, modifier = margin)
            } else if (parsed != null && CoordinateParser.looksLikeUrl(text)) {
                // A link was pasted: show the point that was read from it.
                Text(stringResource(R.string.mock_parsed, ltr(parsed.format())), style = MaterialTheme.typography.bodySmall, modifier = margin)
            }
            val place = otherZone?.place?.firstOrNull()
            val zone = otherZone?.timeZone
            if (place != null && zone != null) {
                NoticeCard(
                    title = stringResource(R.string.mock_zone_title),
                    text = stringResource(R.string.mock_zone_text, countryName(place), countryName(zone)),
                    action = stringResource(R.string.mock_zone_open),
                    onAction = onClock,
                    modifier = margin,
                )
            }
            Group {
                SwitchRow(stringResource(R.string.mock_natural), stringResource(R.string.mock_natural_desc), natural, onChange = onNatural)
            }
            if (saved.isNotEmpty()) {
                Column {
                    SectionTitle(stringResource(R.string.mock_saved_title))
                    Group {
                        saved.forEachIndexed { i, place ->
                            if (i > 0) Line()
                            SavedPlace(place, selected = parsed.isAt(place), onPick = { onText(point(place.lat, place.lng, 6)) }) { onRemove(place) }
                        }
                    }
                }
            }
            Text(stringResource(R.string.hub_mock_hint), style = MaterialTheme.typography.bodySmall, color = tl.muted, modifier = margin)
            Text(stringResource(R.string.mock_flag_note), style = MaterialTheme.typography.bodySmall, color = tl.muted, modifier = margin)
            Text(stringResource(R.string.hub_mock_secure_note), style = MaterialTheme.typography.bodySmall, color = tl.muted, modifier = margin)
        }
    }
}

@Composable
private fun LocationNotice(on: Boolean, status: MockStatus, onDeveloperOptions: () -> Unit, modifier: Modifier) {
    if (!on) return
    when (status) {
        MockStatus.ACTIVE -> NoticeCard(
            title = stringResource(R.string.mock_active_title),
            text = stringResource(R.string.mock_active),
            kind = NoticeKind.OK,
            modifier = modifier,
        )
        MockStatus.NEEDS_DEVELOPER_OPTION -> NoticeCard(
            title = stringResource(R.string.mock_needs_dev_title),
            text = stringResource(R.string.mock_needs_dev),
            kind = NoticeKind.RED,
            action = stringResource(R.string.mock_open_dev),
            onAction = onDeveloperOptions,
            modifier = modifier,
        )
        else -> Unit
    }
}

private fun Coordinates?.isAt(place: SavedLocation) =
    this != null && point(latitude, longitude, 4) == point(place.lat, place.lng, 4)

/** "41.0082, 28.9784": always with Latin digits, it is parsed again. */
private fun point(lat: Double, lng: Double, digits: Int) = String.format(Locale.US, "%.${digits}f, %.${digits}f", lat, lng)

@Composable
private fun SavedPlace(place: SavedLocation, selected: Boolean, onPick: () -> Unit, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(if (selected) tl.soft else tl.surface), verticalAlignment = Alignment.CenterVertically) {
        InfoRow(
            place.name,
            ltr(point(place.lat, place.lng, 4)),
            maxTitleLines = 1,
            titleColor = if (selected) tl.onSoft else tl.ink,
            subtitleColor = if (selected) tl.onSoft else tl.muted,
            onClick = onPick,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove, modifier = Modifier.padding(end = 8.dp)) {
            Icon(TunnelIcons.Close, contentDescription = stringResource(R.string.mock_remove_saved, place.name), tint = tl.muted)
        }
    }
}

@Composable
private fun SavePlaceDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mock_save)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.mock_save_name)) },
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name) }) { Text(stringResource(R.string.mock_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mock_map_cancel)) } },
    )
}

/** Streets, a park and a river; stretched to the area, the same in light and dark like a real map tile. */
private fun DrawScope.mapDrawing() {
    val w = size.width
    val h = size.height
    fun at(x: Float, y: Float) = Offset(x * w, y * h)
    drawRect(Color(0xFFE3EAE4))
    val river = Path().apply {
        moveTo(0.62f * w, 0f)
        cubicTo(0.56f * w, 0.35f * h, 0.70f * w, 0.45f * h, 0.60f * w, h)
        lineTo(0.86f * w, h)
        cubicTo(0.82f * w, 0.6f * h, 0.96f * w, 0.4f * h, 0.88f * w, 0f)
        close()
    }
    drawPath(river, Color(0xFFB4D3DC))
    drawRect(Color(0xFFC9DDC6), at(0.17f, 0.16f), Size(0.13f * w, 0.24f * h))
    drawCircle(Color(0xFFC9DDC6), 0.13f * h, at(0.95f, 0.5f))
    val street = 7.dp.toPx()
    val lane = 3.5.dp.toPx()
    fun road(width: Float, x1: Float, y1: Float, cx: Float, cy: Float, x2: Float, y2: Float) = drawPath(
        Path().apply {
            moveTo(x1 * w, y1 * h)
            quadraticTo(cx * w, cy * h, x2 * w, y2 * h)
        },
        Color.White,
        style = Stroke(width, cap = StrokeCap.Round),
    )
    road(street, -0.02f, 0.10f, 0.35f, 0.20f, 0.62f, 0.06f)
    road(street, -0.02f, 0.62f, 0.30f, 0.52f, 0.62f, 0.66f)
    road(street, 0.12f, -0.05f, 0.09f, 0.5f, 0.16f, 1.05f)
    road(street, 0.38f, -0.05f, 0.44f, 0.5f, 0.35f, 1.05f)
    road(street, 0.88f, 0.24f, 0.95f, 0.20f, 1.02f, 0.22f)
    road(street, 0.86f, 0.80f, 0.94f, 0.74f, 1.02f, 0.76f)
    road(lane, -0.02f, 0.36f, 0.05f, 0.36f, 0.11f, 0.35f)
    road(lane, 0.16f, 0.80f, 0.26f, 0.76f, 0.37f, 0.78f)
    road(lane, 0.41f, 0.40f, 0.50f, 0.36f, 0.61f, 0.40f)
}

/** A pin whose tip is at the middle of its box. */
@Composable
private fun MapPin(modifier: Modifier = Modifier) {
    Canvas(modifier.size(44.dp, 108.dp)) {
        val cx = size.width / 2
        val tip = size.height / 2
        val r = 19.dp.toPx()
        val cy = tip - 36.dp.toPx()
        drawOval(Color.Black.copy(alpha = 0.25f), Offset(cx - 9.dp.toPx(), tip - 3.dp.toPx()), Size(18.dp.toPx(), 7.dp.toPx()))
        val pin = Path().apply {
            moveTo(cx, tip)
            cubicTo(cx - 5.dp.toPx(), tip - 9.dp.toPx(), cx - r, cy + 14.dp.toPx(), cx - r, cy)
            arcTo(androidx.compose.ui.geometry.Rect(Offset(cx, cy), r), 180f, 180f, false)
            cubicTo(cx + r, cy + 14.dp.toPx(), cx + 5.dp.toPx(), tip - 9.dp.toPx(), cx, tip)
            close()
        }
        drawPath(pin, Color(0xFF0B5D54))
        drawCircle(Color.White, 7.5.dp.toPx(), Offset(cx, cy))
    }
}

/**
 * A full-screen OpenStreetMap picker for the fake-location point. The map pans and zooms under a
 * fixed pin, and "Use this point" returns the coordinates at its tip. No Google dependency and no
 * API key -- tiles come from OpenStreetMap. Only the personal copy opens this (the device-wide
 * fake is set there).
 */
@Composable
private fun MapPickerDialog(initial: Coordinates?, onCancel: () -> Unit, onConfirm: (Double, Double) -> Unit) {
    val context = LocalContext.current
    val start = GeoPoint(initial?.latitude ?: 35.6892, initial?.longitude ?: 51.389)
    var center by remember { mutableStateOf(start) }
    val mapView = remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            val base = File(context.cacheDir, "osmdroid")
            osmdroidBasePath = base
            osmdroidTileCache = File(base, "tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            // The app draws its own zoom buttons.
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(if (initial != null) 15.0 else 5.0)
            controller.setCenter(start)
            addMapListener(
                object : MapListener {
                    override fun onScroll(event: ScrollEvent?) = moved()
                    override fun onZoom(event: ZoomEvent?) = moved()
                    private fun moved(): Boolean {
                        center = GeoPoint(mapCenter.latitude, mapCenter.longitude)
                        return false
                    }
                },
            )
        }
    }
    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose {
            mapView.onPause()
            mapView.onDetach()
        }
    }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var notFound by remember { mutableStateOf(false) }
    val runSearch: () -> Unit = {
        if (query.isNotBlank() && !searching) {
            searching = true
            notFound = false
            scope.launch {
                val found = geocode(context, query.trim())
                if (found != null) {
                    // Land at street level, centred exactly on the result (no animation, so
                    // the pin stays on the point).
                    mapView.controller.setZoom(16.0)
                    mapView.controller.setCenter(found)
                } else {
                    notFound = true
                }
                searching = false
            }
        }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MapPickerContent(
            query = query,
            searching = searching,
            notFound = notFound,
            coordinates = point(center.latitude, center.longitude, 5),
            onQuery = {
                query = it
                notFound = false
            },
            onSearch = runSearch,
            onZoomIn = { mapView.controller.zoomIn() },
            onZoomOut = { mapView.controller.zoomOut() },
            onCancel = onCancel,
            onConfirm = { mapView.mapCenter.let { onConfirm(it.latitude, it.longitude) } },
        ) { AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize().clipToBounds()) }
    }
}

@Composable
fun MapPickerContent(
    query: String,
    searching: Boolean,
    notFound: Boolean,
    coordinates: String,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    map: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(tl.surface)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            map()
            MapPin(Modifier.align(Alignment.Center))
            // Zooming keeps the centre, so the pin stays on the chosen point.
            Column(Modifier.align(Alignment.CenterEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ZoomButton(TunnelIcons.Plus, stringResource(R.string.mock_zoom_in), onZoomIn)
                ZoomButton(TunnelIcons.Minus, stringResource(R.string.mock_zoom_out), onZoomOut)
            }
            // Required attribution for OpenStreetMap tiles.
            Text(
                ltr("© OpenStreetMap contributors"),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Normal,
                color = Color(0xFF2B3A36),
                modifier = Modifier.align(Alignment.BottomEnd).background(Color.White.copy(alpha = 0.88f)).padding(horizontal = 8.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.mock_map_search)) },
                isError = notFound,
                supportingText = if (notFound) {
                    {
                        Text(
                            stringResource(R.string.mock_map_search_none),
                            color = tl.red,
                            modifier = Modifier.background(tl.surface, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp),
                        )
                    }
                } else {
                    null
                },
                trailingIcon = {
                    IconButton(onClick = onSearch) {
                        if (searching) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(TunnelIcons.Search, contentDescription = stringResource(R.string.mock_map_search))
                        }
                    }
                },
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                shape = RoundedCornerShape(16.dp),
                colors = fieldColors(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
        PickerSheet(coordinates, onCancel, onConfirm)
    }
}

@Composable
private fun ColumnScope.PickerSheet(coordinates: String, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text(stringResource(R.string.mock_map_hint), style = MaterialTheme.typography.titleMedium)
        Text(ltr(coordinates), style = MaterialTheme.typography.bodyMedium, color = tl.muted, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(stringResource(R.string.mock_map_confirm), Modifier.weight(1f), onClick = onConfirm)
            LineButton(stringResource(R.string.mock_map_cancel), onClick = onCancel)
        }
    }
}

@Composable
private fun ZoomButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(14.dp), color = tl.surface, shadowElevation = 2.dp) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tl.brand, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * Finds a place by name for the map search. Tries Android's own geocoder first (its OS backend
 * when present), then falls back to OpenStreetMap's Nominatim so search works without Google
 * services. Runs off the main thread. Returns null when nothing is found.
 */
private suspend fun geocode(context: Context, query: String): GeoPoint? = withContext(Dispatchers.IO) {
    runCatching {
        if (Geocoder.isPresent()) {
            @Suppress("DEPRECATION")
            val hit = Geocoder(context).getFromLocationName(query, 1)?.firstOrNull()
            if (hit != null) return@withContext GeoPoint(hit.latitude, hit.longitude)
        }
    }
    runCatching {
        val url = URL("https://nominatim.openstreetmap.org/search?format=json&limit=1&q=" + URLEncoder.encode(query, "UTF-8"))
        val conn = (url.openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", context.packageName)
            connectTimeout = 8000
            readTimeout = 8000
        }
        conn.inputStream.bufferedReader().use { reader ->
            val found = JSONArray(reader.readText())
            if (found.length() > 0) {
                val place = found.getJSONObject(0)
                return@withContext GeoPoint(place.getString("lat").toDouble(), place.getString("lon").toDouble())
            }
        }
    }
    null
}
