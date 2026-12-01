package io.github.dnicotra.ovinfode.util

import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Trip
import io.github.dnicotra.ovinfode.data.model.TripStop
import io.github.dnicotra.ovinfode.data.realtime.VehicleFix
import java.time.Duration
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sqrt

/** How the position of a vehicle on the map is known; each has a colour of its own. */
enum class PositionSource {
    /** Measured: the vehicle's GPS position, from its operator. */
    GPS,

    /** Estimated between two stops from their real-time times (delays included). */
    REALTIME,

    /** Estimated between two stops from the timetable: no real-time data for the trip. */
    TIMETABLE,
}

/** Where the vehicle of a trip is shown on its map. */
data class MapVehicle(
    val location: LatLon,
    val source: PositionSource,
    /** Heading in degrees clockwise from north, if the GPS says. */
    val bearing: Float? = null,
    /** When a GPS position was measured. */
    val measured: Instant? = null,
    /** Index of the next stop the vehicle calls at, if known. */
    val nextStop: Int? = null,
)

/** GPS positions older than this are no better than an estimate. */
val MAX_GPS_AGE: Duration = Duration.ofMinutes(5)

/**
 * Where to show the vehicle of [trip] at [now]: its GPS position [fix] if there is a recent one,
 * else estimated from the stop times (see [estimatedVehicle]); null before departure and after arrival.
 */
fun mapVehicle(trip: Trip, fix: VehicleFix?, now: Instant, route: TripRoute = TripRoute(trip)): MapVehicle? {
    val estimate = estimatedVehicle(trip, now, route)
    val measured = fix?.time
    if (fix != null && measured != null && Duration.between(measured, now) <= MAX_GPS_AGE) {
        return MapVehicle(fix.location, PositionSource.GPS, fix.bearing, measured, estimate?.nextStop)
    }
    return estimate
}

/**
 * Where the vehicle of [trip] should be at [now], from its stop times: at a stop between arrival
 * and departure, else between two stops in proportion to the time elapsed, along the trip's
 * shape (or straight from stop to stop without one). The times are real-time estimates where
 * the trip has them ([PositionSource.REALTIME]), else the timetable's. Null before the first
 * departure, after the last arrival and for cancelled trips. [route] is the trip's [TripRoute]
 * (worth keeping: placing the stops along a long shape takes a moment).
 */
fun estimatedVehicle(trip: Trip, now: Instant, route: TripRoute = TripRoute(trip)): MapVehicle? {
    if (trip.cancelled) return null
    val calls = trip.stops.withIndex().filter { (_, stop) -> !stop.cancelled && (stop.effectiveArrival != null || stop.effectiveDeparture != null) }
    if (calls.size < 2) return null
    val first = calls.first().value.effectiveDeparture ?: return null
    val last = calls.last().value.effectiveArrival ?: return null
    if (now.isBefore(first) || !now.isBefore(last)) return null
    for (k in calls.indices) {
        val (index, stop) = calls[k]
        val arrival = stop.effectiveArrival ?: stop.effectiveDeparture!!
        val departure = stop.effectiveDeparture ?: arrival
        if (!now.isBefore(arrival) && now.isBefore(departure)) {
            return MapVehicle(route.pointAt(route.stopDistance(index)), sourceOf(trip, stop), nextStop = calls.getOrNull(k + 1)?.index)
        }
        val (nextIndex, next) = calls.getOrNull(k + 1) ?: break
        val nextArrival = next.effectiveArrival ?: next.effectiveDeparture!!
        if (!now.isBefore(departure) && now.isBefore(nextArrival)) {
            val total = Duration.between(departure, nextArrival).toMillis().coerceAtLeast(1)
            val fraction = Duration.between(departure, now).toMillis().toDouble() / total
            val from = route.stopDistance(index)
            val to = route.stopDistance(nextIndex)
            val source = if (sourceOf(trip, stop) == PositionSource.REALTIME && sourceOf(trip, next) == PositionSource.REALTIME) PositionSource.REALTIME else PositionSource.TIMETABLE
            return MapVehicle(route.pointAt(from + (to - from) * fraction), source, nextStop = nextIndex)
        }
    }
    return null
}

private fun sourceOf(trip: Trip, stop: TripStop): PositionSource =
    if (trip.isRealtime && (stop.arrival != null || stop.departure != null)) PositionSource.REALTIME else PositionSource.TIMETABLE

/**
 * The line a trip runs along: its shape, or its stops joined by straight lines, with the
 * distance of every stop along it. Distances are in metres on a flat projection around the
 * first point, accurate enough to place a vehicle between two stops.
 */
class TripRoute(trip: Trip) {
    val points: List<LatLon> = trip.shape.takeIf { it.size >= 2 } ?: trip.stops.map { LatLon(it.lat, it.lon) }
    private val origin = points.firstOrNull() ?: LatLon(0.0, 0.0)
    private val kx = METRES_PER_DEGREE * cos(Math.toRadians(origin.lat))
    private val xs = DoubleArray(points.size) { (points[it].lon - origin.lon) * kx }
    private val ys = DoubleArray(points.size) { (points[it].lat - origin.lat) * METRES_PER_DEGREE }

    /** Distance along the line from its start to each point. */
    private val along = DoubleArray(points.size).also { d ->
        for (i in 1 until points.size) d[i] = d[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
    }

    val length: Double get() = along.lastOrNull() ?: 0.0

    /** Distance of each stop along the line: where the line passes closest, never before the previous stop. */
    private val stopDistances: DoubleArray = DoubleArray(trip.stops.size).also { result ->
        var segment = 0
        var minT = 0.0
        trip.stops.forEachIndexed { i, stop ->
            if (points.size < 2) return@forEachIndexed
            val x = (stop.lon - origin.lon) * kx
            val y = (stop.lat - origin.lat) * METRES_PER_DEGREE
            // On the previous stop's segment, only the part after it.
            fun projection(s: Int) = project(s, x, y, if (s == segment) minT else 0.0)
            var best = Double.MAX_VALUE
            for (s in segment until points.size - 1) best = minOf(best, projection(s).second)
            // The first segment almost as close as the closest: a line that comes back past a stop
            // (a loop, an out-and-back) must not send the stop to its second passage, nor back to its first.
            var chosen = segment
            while (chosen < points.size - 2 && projection(chosen).second > best + LOOP_TOLERANCE_METRES) chosen++
            val (offset, _) = projection(chosen)
            val segmentLength = along[chosen + 1] - along[chosen]
            minT = if (segmentLength > 0) (offset / segmentLength).coerceIn(0.0, 1.0) else 0.0
            segment = chosen
            result[i] = along[chosen] + offset
        }
    }

    fun stopDistance(index: Int): Double = stopDistances.getOrElse(index) { 0.0 }

    /** The point [distance] metres along the line (clamped to its ends). */
    fun pointAt(distance: Double): LatLon {
        if (points.size < 2) return points.firstOrNull() ?: origin
        if (distance <= 0) return points.first()
        if (distance >= length) return points.last()
        var low = 0
        var high = along.size - 1
        while (high - low > 1) {
            val mid = (low + high) / 2
            if (along[mid] <= distance) low = mid else high = mid
        }
        val span = along[high] - along[low]
        val t = if (span <= 0) 0.0 else (distance - along[low]) / span
        val a = points[low]
        val b = points[high]
        return LatLon(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    /**
     * Projection of (x, y) on segment [s], not before the fraction [minT] of it: (distance from the
     * segment's start, distance from the segment).
     */
    private fun project(s: Int, x: Double, y: Double, minT: Double = 0.0): Pair<Double, Double> {
        val dx = xs[s + 1] - xs[s]
        val dy = ys[s + 1] - ys[s]
        val lengthSquared = dx * dx + dy * dy
        val t = if (lengthSquared == 0.0) minT else (((x - xs[s]) * dx + (y - ys[s]) * dy) / lengthSquared).coerceIn(minT, 1.0)
        val px = xs[s] + t * dx
        val py = ys[s] + t * dy
        return t * sqrt(lengthSquared) to hypot(x - px, y - py)
    }

    private companion object {
        const val METRES_PER_DEGREE = 111_320.0
        const val LOOP_TOLERANCE_METRES = 30.0

        fun hypot(a: Double, b: Double) = sqrt(a * a + b * b)
    }
}
