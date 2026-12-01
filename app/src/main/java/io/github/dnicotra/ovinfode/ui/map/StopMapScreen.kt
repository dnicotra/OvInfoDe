@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package io.github.dnicotra.ovinfode.ui.map

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dnicotra.ovinfode.R
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.ui.components.LineBadge
import io.github.dnicotra.ovinfode.ui.components.icon
import io.github.dnicotra.ovinfode.ui.components.platformText
import io.github.dnicotra.ovinfode.util.PlatformPlace
import io.github.dnicotra.ovinfode.util.distanceMeters
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

/**
 * A stop on the map, with the platforms and bays its departures leave from where the timetable
 * places them (German stations do, platform by platform) and the other stops of the same place.
 * "Directions" hands the selected place to a maps or navigation app. The user's position shows too,
 * when the app may use it.
 */
@Composable
fun StopMapScreen(viewModel: StopMapViewModel, onBack: () -> Unit, onOpenStop: (Stop) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    StopMapContent(state, onBack, onSelect = viewModel::select, onOpenStop = onOpenStop)
}

/** Stateless map screen, also used by the screenshot tests. */
@Composable
fun StopMapContent(state: StopMapUiState, onBack: () -> Unit, onSelect: (MapTarget) -> Unit, onOpenStop: (Stop) -> Unit) {
    val context = LocalContext.current
    val selectedName = targetName(state.selected)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.stop.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) }
                },
                actions = {
                    IconButton(onClick = { openDirections(context, state.selected.location, selectedName) }) {
                        Icon(Icons.Filled.Directions, contentDescription = stringResource(R.string.directions))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                StopMap(state, onSelect = onSelect)
                Text(
                    stringResource(R.string.map_attribution),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.DarkGray,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp),
                )
            }
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            TargetList(state, onSelect = onSelect, onOpenStop = onOpenStop)
        }
    }
}

@Composable
private fun targetName(target: MapTarget): String = when (target) {
    is MapTarget.WholeStop -> target.stop.name
    is MapTarget.Platform -> target.place.stopName + (target.place.platforms.firstOrNull()?.let { " · " + platformText(it, target.place.mode) } ?: "")
    is MapTarget.OtherStop -> target.nearby.stop.name
}

@Composable
private fun TargetList(state: StopMapUiState, onSelect: (MapTarget) -> Unit, onOpenStop: (Stop) -> Unit) {
    LazyColumn(Modifier.heightIn(max = 300.dp).background(MaterialTheme.colorScheme.surface)) {
        items(state.targets) { target ->
            TargetRow(
                target = target,
                stop = state.stop,
                selected = target == state.selected,
                onClick = { onSelect(target) },
                onOpenStop = onOpenStop,
            )
            HorizontalDivider()
        }
        if (!state.loading && state.platforms.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.map_no_platforms),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun TargetRow(target: MapTarget, stop: Stop, selected: Boolean, onClick: () -> Unit, onOpenStop: (Stop) -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val icon = when (target) {
            is MapTarget.WholeStop -> Icons.Filled.Place
            is MapTarget.Platform -> target.place.mode.icon()
            is MapTarget.OtherStop -> target.nearby.stop.modes.firstOrNull()?.icon() ?: Icons.Filled.Place
        }
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Column(Modifier.weight(1f)) {
            when (target) {
                is MapTarget.WholeStop -> Text(stringResource(R.string.map_whole_stop), style = MaterialTheme.typography.bodyLarge)
                is MapTarget.Platform -> PlatformText(target.place, stop)
                is MapTarget.OtherStop -> {
                    Text(stringResource(R.string.map_other_stop, target.nearby.stop.name), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${target.nearby.distanceMeters} m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (target is MapTarget.OtherStop) {
            IconButton(onClick = { onOpenStop(target.nearby.stop) }) {
                Icon(Icons.Filled.SwapHoriz, contentDescription = target.nearby.stop.name)
            }
        }
    }
}

@Composable
private fun PlatformText(place: PlatformPlace, stop: Stop) {
    val title = if (place.platforms.isEmpty()) {
        place.stopName
    } else {
        place.platforms.joinToString(", ") { it }.let { platformText(it, place.mode) }
    }
    Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
        place.lines.take(MAX_LINES).forEach { LineBadge(it, compact = true) }
        val distance = distanceMeters(stop.location, place.location).toInt()
        if (distance >= 15) {
            Text("$distance m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private const val MAX_LINES = 8

/**
 * The osmdroid map: the stop's pin, a label per platform and other stop, and the user's position. The
 * selected target is centred; the first view also takes in the user when they are within walking distance.
 */
@Composable
private fun StopMap(state: StopMapUiState, onSelect: (MapTarget) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val texts = state.targets.associateWith { markerLabel(it) }
    val currentOnSelect by rememberUpdatedState(onSelect)
    val mapView = remember {
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            controller.setZoom(STOP_ZOOM)
            controller.setCenter(state.stop.location.toGeoPoint())
        }
    }
    val user = remember { UserLocationOverlay(context, mapView).also { mapView.overlays += it } }
    val mapLabels = remember { MapLabels(context) { currentOnSelect(it) } }
    // The target the map was last centred on; null before the first view.
    val centred = remember { arrayOfNulls<MapTarget>(1) }
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onDetach()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
            update = { map ->
                map.overlays.removeAll { it is Marker || it is MapLabels }
                val pin = Marker(map).apply {
                    position = state.stop.location.toGeoPoint()
                    title = state.stop.name
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerClickListener { _, _ ->
                        onSelect(MapTarget.WholeStop(state.stop))
                        true
                    }
                }
                map.overlays += pin
                // The selected label first: it is laid out first, so it never has to give way.
                val labels = state.targets.filter { it !is MapTarget.WholeStop }.sortedByDescending { it == state.selected }.map { target ->
                    val selected = target == state.selected
                    val (background, text) = labelColors(target)
                    MapLabels.Label(target, labelBitmap(map.context, texts[target].orEmpty(), background, text, selected), background, selected)
                }
                mapLabels.show(labels, pin.position, pin.icon?.intrinsicWidth ?: 0, pin.icon?.intrinsicHeight ?: 0)
                map.overlays += mapLabels
                // Only a new selection moves the map: data arriving later leaves the view as it is.
                when (centred[0]) {
                    null -> {
                        map.controller.setCenter(state.selected.location.toGeoPoint())
                        user.includeInFirstView(listOf(state.selected.location.toGeoPoint()), maxZoom = STOP_ZOOM, zoomOut = WALKING_ZOOM_OUT)
                    }
                    state.selected -> Unit
                    else -> {
                        user.mapMoved()
                        map.controller.animateTo(state.selected.location.toGeoPoint())
                    }
                }
                centred[0] = state.selected
                map.invalidate()
            },
        )
        if (rememberLocationPermitted()) {
            SmallFloatingActionButton(
                onClick = { if (!user.showUser()) Toast.makeText(context, R.string.map_finding_you, Toast.LENGTH_SHORT).show() },
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            ) {
                Icon(Icons.Filled.MyLocation, contentDescription = stringResource(R.string.map_show_you))
            }
        }
    }
}

private const val STOP_ZOOM = 18.0

/** The first view zooms out up to this many levels to show the user too: from 18 to 15, about half a kilometre around. */
private const val WALKING_ZOOM_OUT = 3.0

/** The short text on a marker: the platform ("Gl. 4") or the lines, or the stop's name. */
@Composable
private fun markerLabel(target: MapTarget): String = when (target) {
    is MapTarget.WholeStop -> target.stop.name
    is MapTarget.Platform -> target.place.platforms.firstOrNull()?.let { first ->
        platformText(if (target.place.platforms.size > 1) "$first…" else first, target.place.mode)
    } ?: target.place.lines.take(3).joinToString(" ") { it.name }
    is MapTarget.OtherStop -> target.nearby.stop.name.let { if (it.length > 18) it.take(17) + "…" else it }
}

private fun LatLon.toGeoPoint() = GeoPoint(lat, lon)

/** Hands [place] to a maps or navigation app (geo: URI), else to OpenStreetMap's directions in the browser. */
private fun openDirections(context: Context, place: LatLon, name: String) {
    val coordinates = "%.6f,%.6f".format(java.util.Locale.ROOT, place.lat, place.lon)
    val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$coordinates?q=$coordinates(${Uri.encode(name)})"))
    val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/directions?to=$coordinates"))
    try {
        context.startActivity(geo)
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(web)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_map_app, Toast.LENGTH_SHORT).show()
        }
    }
}
