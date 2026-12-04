package io.github.dnicotra.ovinfode.ui.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The user's position on a map: a blue dot, with a ring for how accurate it is and a pointer for the
 * direction of travel when moving. It is live while the map is resumed (the map starts and stops the
 * updates); a recent position the phone already knows shows at once. Without location permission
 * nothing is drawn, and a permission granted later takes effect when the map is resumed.
 *
 * Add it to the map's overlays when the map is created, so that it is there when the map resumes.
 */
internal class UserLocationOverlay(context: Context, private val map: MapView) :
    MyLocationNewOverlay(RecentFirstLocationProvider(context.applicationContext), map) {

    /** What the map shows first, to widen to the user's position; see [includeInFirstView]. */
    private class FirstView(val focus: List<GeoPoint>, val maxZoom: Double, val zoomOut: Double)

    private val density = context.resources.displayMetrics.density
    private var firstView: FirstView? = null
    private var firstViewDone = false
    private var moved = false
    private var showWhenFound = false

    init {
        setPersonIcon(dotBitmap(density, pointer = false))
        setPersonAnchor(0.5f, 0.5f)
        setDirectionIcon(dotBitmap(density, pointer = true))
        setDirectionAnchor(0.5f, 0.5f)
        mCirclePaint.color = USER_LOCATION_COLOR // its alpha is set when drawn
        mCirclePaint.strokeWidth = density
        isOptionsMenuEnabled = false
    }

    /**
     * The map first shows [focus], zoomed in to at most [maxZoom]. When the user's position is known,
     * now or once it comes in, and the map has not been moved yet, the view is widened to take it in,
     * as long as that zooms out by no more than [zoomOut] levels: a user farther away is left out.
     */
    fun includeInFirstView(focus: List<GeoPoint>, maxZoom: Double, zoomOut: Double) {
        if (focus.isEmpty()) return
        firstView = FirstView(focus, maxZoom, zoomOut)
        widenFirstView()
    }

    /** The map was moved for the user (a button, a selection); their position no longer changes the view. */
    fun mapMoved() {
        moved = true
    }

    /**
     * Centres the map on the user, zoomed in to at least [SHOW_ZOOM]. False when their position is
     * not known yet: the map then moves once it is.
     */
    fun showUser(): Boolean {
        moved = true
        val here = myLocation
        if (here == null) {
            showWhenFound = true
            return false
        }
        showWhenFound = false
        if (map.zoomLevelDouble < SHOW_ZOOM) map.controller.setZoom(SHOW_ZOOM)
        map.controller.animateTo(here)
        return true
    }

    // On the main thread: both enableMyLocation() and the provider's updates (through a Handler) call it.
    override fun setLocation(location: Location) {
        super.setLocation(location)
        if (showWhenFound) showUser()
        widenFirstView()
    }

    override fun onTouchEvent(event: MotionEvent, mapView: MapView): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) moved = true
        return super.onTouchEvent(event, mapView)
    }

    private fun widenFirstView() {
        val view = firstView ?: return
        val here = myLocation ?: return
        if (firstViewDone || moved) return
        firstViewDone = true
        map.whenLaidOut {
            if (moved) return@whenLaidOut
            val border = (FRAME_BORDER_DP * density).roundToInt()
            val alone = zoomFor(view.focus, border, view.maxZoom)
            val withUser = zoomFor(view.focus + here, border, view.maxZoom)
            if (withUser < alone - view.zoomOut) return@whenLaidOut
            map.controller.setZoom(withUser)
            map.controller.setCenter(BoundingBox.fromGeoPointsSafe(view.focus + here).centerWithDateLine)
        }
    }

    /** The zoom that shows all of [points] with [border] pixels to spare, at most [maxZoom]. */
    private fun zoomFor(points: List<GeoPoint>, border: Int, maxZoom: Double): Double {
        val zoom = MapView.getTileSystem().getBoundingBoxZoom(
            BoundingBox.fromGeoPointsSafe(points), map.width - 2 * border, map.height - 2 * border,
        )
        // A single point (or several at one place) has no size: osmdroid answers Double.MIN_VALUE.
        return if (zoom == Double.MIN_VALUE || !zoom.isFinite()) maxZoom else min(zoom, maxZoom)
    }

    companion object {
        /** How close [showUser] zooms in at least: streets and stops. */
        const val SHOW_ZOOM = 16.0
        private const val FRAME_BORDER_DP = 64f
    }
}

/**
 * osmdroid's provider of GPS and network positions, plus the fused one where the platform has it,
 * that starts from a position the phone found in the last few minutes, if any.
 */
private class RecentFirstLocationProvider(context: Context) : GpsMyLocationProvider(context) {
    private val manager = context.getSystemService(LocationManager::class.java)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) addLocationSource(LocationManager.FUSED_PROVIDER)
        locationUpdateMinTime = 1_000
        locationUpdateMinDistance = 1f
    }

    override fun getLastKnownLocation(): Location? = super.getLastKnownLocation() ?: recentFix()

    @SuppressLint("MissingPermission") // without permission getLastKnownLocation throws, which runCatching absorbs
    private fun recentFix(): Location? = runCatching { manager?.allProviders.orEmpty() }.getOrDefault(emptyList())
        .mapNotNull { runCatching { manager?.getLastKnownLocation(it) }.getOrNull() }
        .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < RECENT_NANOS }
        .maxByOrNull { it.elapsedRealtimeNanos }

    private companion object {
        const val RECENT_NANOS = 5 * 60 * 1_000_000_000L
    }
}

/** Runs [action] now if the map has a size, else once it is laid out. */
private fun MapView.whenLaidOut(action: () -> Unit) {
    if (width > 0 && height > 0) action() else addOnFirstLayoutListener { _, _, _, _, _ -> action() }
}

/**
 * The user's dot: blue in a white ring with a soft shadow; with [pointer], a blue wedge above it that
 * osmdroid turns to the direction of travel. The dot is in the middle of the bitmap.
 */
private fun dotBitmap(density: Float, pointer: Boolean): Bitmap {
    val ring = 9f * density
    val dot = 6.5f * density
    val reach = if (pointer) ring + 9f * density else ring + 3f * density
    val size = (2 * reach).roundToInt()
    val c = size / 2f
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = USER_LOCATION_COLOR }
    if (pointer) {
        val wedge = Path().apply {
            moveTo(c, c - reach + density)
            lineTo(c - 7f * density, c - ring + 2f * density)
            lineTo(c + 7f * density, c - ring + 2f * density)
            close()
        }
        canvas.drawPath(wedge, blue)
    }
    val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        setShadowLayer(1.5f * density, 0f, 0.5f * density, 0x66000000)
    }
    canvas.drawCircle(c, c, ring, white)
    canvas.drawCircle(c, c, dot, blue)
    return bitmap
}

/** The user's dot's colour, the blue that maps commonly use for "you are here". */
private const val USER_LOCATION_COLOR = 0xFF1A73E8.toInt()

fun hasLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Whether the app may use the location, checked again whenever the screen resumes (it may have been granted meanwhile). */
@Composable
fun rememberLocationPermitted(): Boolean {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(hasLocationPermission(context)) }
    LifecycleResumeEffect(context) {
        permitted = hasLocationPermission(context)
        onPauseOrDispose { }
    }
    return permitted
}

/** The user's dot as the maps draw it, for a legend. */
@Composable
fun UserLocationDot(size: Int = 14) {
    Box(
        Modifier
            .size(size.dp)
            .shadow(1.dp, CircleShape)
            .background(Color.White, CircleShape)
            .padding((size * 0.15f).dp)
            .background(Color(USER_LOCATION_COLOR), CircleShape),
    )
}
