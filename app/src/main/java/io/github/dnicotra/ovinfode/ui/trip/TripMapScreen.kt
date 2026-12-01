@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package io.github.dnicotra.ovinfode.ui.trip

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dnicotra.ovinfode.R
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.Trip
import io.github.dnicotra.ovinfode.ui.components.ErrorMessage
import io.github.dnicotra.ovinfode.ui.components.LineBadge
import io.github.dnicotra.ovinfode.ui.components.LoadingIndicator
import io.github.dnicotra.ovinfode.ui.components.clock
import io.github.dnicotra.ovinfode.ui.components.icon
import io.github.dnicotra.ovinfode.ui.components.lineColor
import io.github.dnicotra.ovinfode.ui.components.rememberNow
import io.github.dnicotra.ovinfode.ui.map.UserLocationDot
import io.github.dnicotra.ovinfode.ui.map.UserLocationOverlay
import io.github.dnicotra.ovinfode.ui.map.rememberLocationPermitted
import io.github.dnicotra.ovinfode.ui.theme.PositionColors
import io.github.dnicotra.ovinfode.util.MapVehicle
import io.github.dnicotra.ovinfode.util.PositionSource
import io.github.dnicotra.ovinfode.util.TripRoute
import io.github.dnicotra.ovinfode.util.mapVehicle
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import java.time.Duration
import java.time.Instant
import kotlin.math.hypot

/**
 * A trip on the map: where it runs, its stops, and where its vehicle is, measured by GPS (blue)
 * or estimated from real-time times (green) or from the timetable (grey); see [mapVehicle].
 * The user's position shows too, when the app may use it.
 */
@Composable
fun TripMapScreen(viewModel: TripMapViewModel, onBack: () -> Unit, onOpenStop: (Stop) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val now by rememberNow(periodMillis = 5_000)
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { viewModel.onPause() }
    }
    TripMapContent(state, now, onBack = onBack, onRetry = viewModel::retry, onOpenStop = onOpenStop)
}

/** Stateless trip map, also used by the screenshot tests. */
@Composable
fun TripMapContent(state: TripMapUiState, now: Instant, onBack: () -> Unit, onRetry: () -> Unit, onOpenStop: (Stop) -> Unit) {
    val trip = state.trip
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) }
                },
                title = {
                    if (trip != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LineBadge(trip.line)
                            Spacer(Modifier.width(12.dp))
                            Text(trip.headsign, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                trip != null -> TripMapBody(trip, state, now, onOpenStop)
                state.error != null -> ErrorMessage(state.error, onRetry = onRetry)
                else -> LoadingIndicator()
            }
        }
    }
}

@Composable
private fun TripMapBody(trip: Trip, state: TripMapUiState, now: Instant, onOpenStop: (Stop) -> Unit) {
    val route = remember(trip) { TripRoute(trip) }
    val vehicle = mapVehicle(trip, state.fix, now, route)
    var selected by remember(trip.id) { mutableIntStateOf(-1) }
    val camera = remember { MapCamera() }
    val context = LocalContext.current
    val locationPermitted = rememberLocationPermitted()
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            TripMap(trip, route, vehicle, state.highlightIndex, selected, camera, onSelectStop = { selected = it })
            Column(
                Modifier.align(Alignment.TopEnd).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (vehicle != null) {
                    SmallFloatingActionButton(onClick = { camera.showVehicle(vehicle) }) {
                        Icon(trip.line.mode.icon(), contentDescription = stringResource(R.string.trip_map_show_vehicle))
                    }
                }
                SmallFloatingActionButton(onClick = { camera.showRoute(route) }) {
                    Icon(Icons.Filled.ZoomOutMap, contentDescription = stringResource(R.string.trip_map_show_trip))
                }
                if (locationPermitted) {
                    SmallFloatingActionButton(onClick = { if (!camera.showUser()) Toast.makeText(context, R.string.map_finding_you, Toast.LENGTH_SHORT).show() }) {
                        Icon(Icons.Filled.MyLocation, contentDescription = stringResource(R.string.map_show_you))
                    }
                }
            }
            Text(
                stringResource(R.string.map_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = Color.DarkGray,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
            )
        }
        TripMapPanel(trip, state, vehicle, now, selected, showUser = locationPermitted, onOpenStop)
    }
}

/** What the vehicle is doing, the next stop, the stop tapped on the map and the colours' meaning ([showUser]: the user's dot's too). */
@Composable
private fun TripMapPanel(
    trip: Trip,
    state: TripMapUiState,
    vehicle: MapVehicle?,
    now: Instant,
    selected: Int,
    showUser: Boolean,
    onOpenStop: (Stop) -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(vehicle?.source?.let(::positionColor) ?: muted)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(vehicleText(trip, vehicle, now), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                gpsNote(state, vehicle)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            }
        }
        vehicle?.nextStop?.let { trip.stops.getOrNull(it) }?.let { next ->
            val time = next.effectiveArrival ?: next.effectiveDeparture
            Text(
                stringResource(R.string.trip_map_next_stop, next.name) + (time?.let { " · ${it.clock()}" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trip.stops.getOrNull(selected)?.let { stop ->
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stop.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val times = listOfNotNull(stop.effectiveArrival, stop.effectiveDeparture).distinct().joinToString(" – ") { it.clock() }
                    if (times.isNotEmpty()) Text(times, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                stop.place.toStopOrNull()?.let { target ->
                    TextButton(onClick = { onOpenStop(target) }) { Text(stringResource(R.string.open_departures)) }
                }
            }
        }
        HorizontalDivider()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LegendItem(PositionColors.gps, stringResource(R.string.trip_map_legend_gps))
            LegendItem(PositionColors.realtime, stringResource(R.string.trip_map_legend_realtime))
            LegendItem(PositionColors.timetable, stringResource(R.string.trip_map_legend_timetable))
            if (showUser) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    UserLocationDot(size = 10)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.map_legend_you), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun vehicleText(trip: Trip, vehicle: MapVehicle?, now: Instant): String = when {
    vehicle?.source == PositionSource.GPS -> {
        val age = Duration.between(vehicle.measured ?: now, now).seconds.coerceAtLeast(0)
        if (age < 90) stringResource(R.string.trip_map_gps_seconds, age.toInt()) else stringResource(R.string.trip_map_gps_minutes, (age / 60).toInt())
    }
    vehicle?.source == PositionSource.REALTIME -> stringResource(R.string.trip_map_estimated_realtime)
    vehicle?.source == PositionSource.TIMETABLE -> stringResource(R.string.trip_map_estimated_timetable)
    trip.cancelled -> stringResource(R.string.trip_cancelled)
    trip.stops.firstNotNullOfOrNull { it.effectiveDeparture }?.isAfter(now) == true ->
        stringResource(R.string.trip_map_departs, trip.stops.firstNotNullOf { it.effectiveDeparture }.clock())
    else -> stringResource(R.string.vehicle_finished)
}

/** Why there is no GPS position, when the vehicle is shown by an estimate. */
@Composable
private fun gpsNote(state: TripMapUiState, vehicle: MapVehicle?): String? = when {
    vehicle == null || vehicle.source == PositionSource.GPS -> null
    !state.gpsCovered -> stringResource(R.string.trip_map_no_gps_operator)
    else -> stringResource(R.string.trip_map_no_gps_now)
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color, size = 10)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Dot(color: Color, size: Int = 14) {
    Box(Modifier.size(size.dp).background(color, CircleShape))
}

fun positionColor(source: PositionSource): Color = when (source) {
    PositionSource.GPS -> PositionColors.gps
    PositionSource.REALTIME -> PositionColors.realtime
    PositionSource.TIMETABLE -> PositionColors.timetable
}

/** Moves the map on request; the map and the user's position register themselves once they exist. */
private class MapCamera {
    var map: MapView? = null
    var user: UserLocationOverlay? = null
    var centered = false

    fun showVehicle(vehicle: MapVehicle) {
        val map = map ?: return
        user?.mapMoved()
        if (map.zoomLevelDouble < VEHICLE_ZOOM) map.controller.setZoom(VEHICLE_ZOOM)
        map.controller.animateTo(vehicle.location.toGeoPoint())
    }

    /** False while the user's position is not known yet (the map moves once it is). */
    fun showUser(): Boolean = user?.showUser() ?: false

    /** [byUser]: on request, rather than as the first view. */
    fun showRoute(route: TripRoute, byUser: Boolean = true) {
        val map = map ?: return
        if (byUser) user?.mapMoved()
        val points = route.points.map { it.toGeoPoint() }
        if (points.size < 2) return
        val fit = { map.zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(points).increaseByScale(1.15f), false) }
        if (map.width > 0 && map.height > 0) fit() else map.addOnFirstLayoutListener { _, _, _, _, _ -> fit() }
    }

    companion object {
        const val VEHICLE_ZOOM = 14.0
        const val ROUTE_MAX_ZOOM = 18.0

        /** The first view zooms out up to this many levels to show the user too: near the vehicle, or along the route. */
        const val VEHICLE_ZOOM_OUT = 2.0
        const val ROUTE_ZOOM_OUT = 1.0
    }
}

@Composable
private fun TripMap(
    trip: Trip,
    route: TripRoute,
    vehicle: MapVehicle?,
    highlightIndex: Int,
    selected: Int,
    camera: MapCamera,
    onSelectStop: (Int) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnSelect by rememberUpdatedState(onSelectStop)
    val mapView = remember {
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            controller.setZoom(12.0)
        }
    }
    val user = remember { UserLocationOverlay(context, mapView).also { mapView.overlays += it } }
    val lineColor = lineColor(trip.line).toArgb()
    val path = remember(route) {
        Polyline(mapView).apply {
            setPoints(route.points.map { it.toGeoPoint() })
            outlinePaint.color = lineColor
            outlinePaint.strokeWidth = mapView.dp(5f)
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
            infoWindow = null
            setOnClickListener { _, _, _ -> false }
        }
    }
    val stops = remember(trip) { StopsOverlay(context, trip, lineColor) { currentOnSelect(it) } }
    val vehicleOverlay = remember { VehicleOverlay(context) }
    DisposableEffect(lifecycle, mapView) {
        camera.map = mapView
        camera.user = user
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
            camera.map = null
            camera.user = null
            mapView.onDetach()
        }
    }
    AndroidView(
        factory = { mapView },
        modifier = Modifier.fillMaxSize(),
        update = { map ->
            map.overlays.clear()
            map.overlays += path
            stops.highlight = highlightIndex
            stops.selected = selected
            map.overlays += stops
            map.overlays += user
            vehicleOverlay.vehicle = vehicle
            vehicleOverlay.color = vehicle?.source?.let { positionColor(it).toArgb() } ?: 0
            vehicleOverlay.label = trip.line.name
            map.overlays += vehicleOverlay
            if (!camera.centered) {
                camera.centered = true
                // The vehicle if it is on its way, else the whole trip; and the user, if near.
                if (vehicle != null) {
                    map.controller.setZoom(MapCamera.VEHICLE_ZOOM)
                    map.controller.setCenter(vehicle.location.toGeoPoint())
                    user.includeInFirstView(listOf(vehicle.location.toGeoPoint()), MapCamera.VEHICLE_ZOOM, MapCamera.VEHICLE_ZOOM_OUT)
                } else {
                    map.controller.setCenter(route.points.first().toGeoPoint())
                    camera.showRoute(route, byUser = false)
                    user.includeInFirstView(route.points.map { it.toGeoPoint() }, MapCamera.ROUTE_MAX_ZOOM, MapCamera.ROUTE_ZOOM_OUT)
                }
            }
            map.invalidate()
        },
    )
}

/** The stops as dots on the route; names of the first, last, highlighted and selected ones; a tap selects a stop. */
private class StopsOverlay(context: Context, private val trip: Trip, lineColor: Int, private val onSelect: (Int) -> Unit) : Overlay() {
    var highlight = -1
    var selected = -1
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = lineColor }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF202124.toInt(); textSize = 12f * density; typeface = Typeface.DEFAULT_BOLD
    }
    private val halo = Paint(text).apply { color = android.graphics.Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 3f * density }
    private val point = android.graphics.Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val projection = mapView.projection
        val showAllNames = mapView.zoomLevelDouble >= 15
        trip.stops.forEachIndexed { i, stop ->
            projection.toPixels(GeoPoint(stop.lat, stop.lon), point)
            val important = i == 0 || i == trip.stops.lastIndex || i == highlight || i == selected
            val radius = (if (important) 6.5f else 4.5f) * density
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), radius, if (i == highlight || i == selected) solid else fill)
            canvas.drawCircle(point.x.toFloat(), point.y.toFloat(), radius, ring)
            if (important || showAllNames) {
                val x = point.x + radius + 4 * density
                val y = point.y + text.textSize / 3
                canvas.drawText(stop.name, x, y, halo)
                canvas.drawText(stop.name, x, y, text)
            }
        }
    }

    override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
        val projection = mapView.projection
        var best = -1
        var bestDistance = TAP_RADIUS_DP * density
        trip.stops.forEachIndexed { i, stop ->
            projection.toPixels(GeoPoint(stop.lat, stop.lon), point)
            val distance = hypot(point.x - e.x, point.y - e.y)
            if (distance < bestDistance) {
                best = i
                bestDistance = distance
            }
        }
        if (best < 0) return false
        onSelect(best)
        return true
    }

    private companion object {
        const val TAP_RADIUS_DP = 24f
    }
}

/** The vehicle: a badge with the line's name in the colour of how its position is known; a halo and its heading for GPS. */
private class VehicleOverlay(context: Context) : Overlay() {
    var vehicle: MapVehicle? = null
    var color: Int = 0
    var label: String = ""
    private val density = context.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.5f * density
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE; textSize = 12f * density; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val point = android.graphics.Point()
    private val box = RectF()
    private val arrow = Path()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        val vehicle = vehicle ?: return
        if (shadow) return
        mapView.projection.toPixels(vehicle.location.toGeoPoint(), point)
        val x = point.x.toFloat()
        val y = point.y.toFloat()
        fill.color = color
        if (vehicle.source == PositionSource.GPS) {
            fill.alpha = 60
            canvas.drawCircle(x, y, 26 * density, fill)
            fill.alpha = 255
            vehicle.bearing?.let { bearing ->
                canvas.save()
                canvas.rotate(bearing, x, y)
                arrow.reset()
                arrow.moveTo(x, y - 24 * density)
                arrow.lineTo(x - 7 * density, y - 14 * density)
                arrow.lineTo(x + 7 * density, y - 14 * density)
                arrow.close()
                canvas.drawPath(arrow, fill)
                canvas.restore()
            }
        }
        val name = label.take(MAX_LABEL)
        val width = maxOf(text.measureText(name) + 14 * density, 26 * density)
        val height = 22 * density
        box.set(x - width / 2, y - height / 2, x + width / 2, y + height / 2)
        canvas.drawRoundRect(box, height / 2, height / 2, fill)
        canvas.drawRoundRect(box, height / 2, height / 2, border)
        canvas.drawText(name, x, y + text.textSize / 3, text)
    }

    private companion object {
        const val MAX_LABEL = 7
    }
}

private fun LatLon.toGeoPoint() = GeoPoint(lat, lon)

private fun MapView.dp(value: Float) = value * resources.displayMetrics.density
