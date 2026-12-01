package io.github.dnicotra.ovinfode.util

import io.github.dnicotra.ovinfode.data.model.LatLon
import kotlin.math.pow

/**
 * Decodes a Google encoded polyline ("_p~iF~ps|U_ulLnnqC…") with [precision] decimal places, as
 * Transitous sends the shape of a trip (precision 6). Stops at the first malformed point.
 */
fun decodePolyline(encoded: String, precision: Int = 6): List<LatLon> {
    val factor = 10.0.pow(precision)
    val points = ArrayList<LatLon>(encoded.length / 4)
    var index = 0
    var lat = 0L
    var lon = 0L
    fun next(): Long? {
        var result = 0L
        var shift = 0
        while (index < encoded.length) {
            val b = encoded[index++].code - 63
            result = result or ((b and 0x1f).toLong() shl shift)
            shift += 5
            if (b < 0x20) return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        return null
    }
    while (index < encoded.length) {
        lat += next() ?: break
        lon += next() ?: break
        points += LatLon(lat / factor, lon / factor)
    }
    return points
}
