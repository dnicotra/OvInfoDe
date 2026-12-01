package io.github.dnicotra.ovinfode.data.realtime

import io.github.dnicotra.ovinfode.data.model.LatLon
import java.time.Instant

/** Where a vehicle was, from a GTFS-Realtime feed of vehicle positions. */
data class VehicleFix(
    /** The trip's id in the GTFS timetable it belongs to. */
    val tripId: String,
    /** Service day of the trip ("20261201"), if the feed says. */
    val startDate: String?,
    val location: LatLon,
    /** Heading in degrees clockwise from north, if known. */
    val bearing: Float?,
    /** When the position was measured (else when the feed was made), if known. */
    val time: Instant?,
)

/**
 * Reads the vehicle positions of a GTFS-Realtime feed (a protocol buffer, see
 * https://gtfs.org/documentation/realtime/proto/). Only the few fields the map needs are read, by
 * hand: a protobuf library would make the app several times larger for a dozen lines of parsing.
 */
object GtfsRealtime {
    /** Every vehicle in [feed] that serves a trip and has a position. */
    fun vehiclePositions(feed: ByteArray): List<VehicleFix> {
        val fixes = ArrayList<VehicleFix>()
        var feedTime: Instant? = null
        val message = Proto(feed)
        while (message.hasMore()) {
            when (message.field()) {
                FEED_HEADER -> {
                    val header = message.message()
                    while (header.hasMore()) {
                        if (header.field() == HEADER_TIMESTAMP) feedTime = header.varint().toInstant() else header.skip()
                    }
                }
                FEED_ENTITY -> {
                    val entity = message.message()
                    while (entity.hasMore()) {
                        if (entity.field() == ENTITY_VEHICLE) vehicle(entity.message())?.let(fixes::add) else entity.skip()
                    }
                }
                else -> message.skip()
            }
        }
        return if (feedTime == null) fixes else fixes.map { if (it.time == null) it.copy(time = feedTime) else it }
    }

    private fun vehicle(vehicle: Proto): VehicleFix? {
        var tripId: String? = null
        var startDate: String? = null
        var lat: Float? = null
        var lon: Float? = null
        var bearing: Float? = null
        var time: Instant? = null
        while (vehicle.hasMore()) {
            when (vehicle.field()) {
                VEHICLE_TRIP -> {
                    val trip = vehicle.message()
                    while (trip.hasMore()) {
                        when (trip.field()) {
                            TRIP_ID -> tripId = trip.string()
                            TRIP_START_DATE -> startDate = trip.string()
                            else -> trip.skip()
                        }
                    }
                }
                VEHICLE_POSITION -> {
                    val position = vehicle.message()
                    while (position.hasMore()) {
                        when (position.field()) {
                            POSITION_LATITUDE -> lat = position.float()
                            POSITION_LONGITUDE -> lon = position.float()
                            POSITION_BEARING -> bearing = position.float()
                            else -> position.skip()
                        }
                    }
                }
                VEHICLE_TIMESTAMP -> time = vehicle.varint().toInstant()
                else -> vehicle.skip()
            }
        }
        val latitude = lat?.toDouble() ?: return null
        val longitude = lon?.toDouble() ?: return null
        // Some feeds send 0,0 for vehicles without a position.
        if (tripId.isNullOrEmpty() || (latitude == 0.0 && longitude == 0.0)) return null
        return VehicleFix(tripId, startDate?.takeIf { it.isNotEmpty() }, LatLon(latitude, longitude), bearing, time)
    }

    private fun Long.toInstant(): Instant? = takeIf { it > 0 }?.let(Instant::ofEpochSecond)

    // Field numbers of gtfs-realtime.proto.
    private const val FEED_HEADER = 1
    private const val FEED_ENTITY = 2
    private const val HEADER_TIMESTAMP = 3
    private const val ENTITY_VEHICLE = 4
    private const val VEHICLE_TRIP = 1
    private const val VEHICLE_POSITION = 2
    private const val VEHICLE_TIMESTAMP = 5
    private const val TRIP_ID = 1
    private const val TRIP_START_DATE = 3
    private const val POSITION_LATITUDE = 1
    private const val POSITION_LONGITUDE = 2
    private const val POSITION_BEARING = 3
}

/** A protocol buffer message: [data] from [start] to [end]. Malformed input ends with an exception. */
private class Proto(private val data: ByteArray, start: Int = 0, private val end: Int = data.size) {
    private var pos = start
    private var wireType = 0

    fun hasMore() = pos < end

    /** The number of the next field; its value is read with one of the functions below, or skipped. */
    fun field(): Int {
        val key = varint()
        wireType = (key and 7).toInt()
        return (key ushr 3).toInt()
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < end && shift < 64) { "truncated varint" }
            val b = data[pos++].toInt()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    fun float(): Float {
        require(wireType == FIXED32 && pos + 4 <= end) { "not a float" }
        val bits = (data[pos].toInt() and 0xff) or
            ((data[pos + 1].toInt() and 0xff) shl 8) or
            ((data[pos + 2].toInt() and 0xff) shl 16) or
            ((data[pos + 3].toInt() and 0xff) shl 24)
        pos += 4
        return Float.fromBits(bits)
    }

    fun message(): Proto {
        val length = length()
        return Proto(data, pos, pos + length).also { pos += length }
    }

    fun string(): String {
        val length = length()
        return String(data, pos, length, Charsets.UTF_8).also { pos += length }
    }

    fun skip() {
        when (wireType) {
            VARINT -> varint()
            FIXED64 -> pos += 8
            LENGTH_DELIMITED -> {
                // Not "pos += length()": that would add the length to the position before its varint was read.
                val length = length()
                pos += length
            }
            FIXED32 -> pos += 4
            else -> throw IllegalArgumentException("wire type $wireType")
        }
        require(pos <= end) { "truncated field" }
    }

    private fun length(): Int {
        require(wireType == LENGTH_DELIMITED) { "not length-delimited" }
        val length = varint().toInt()
        require(length >= 0 && pos + length <= end) { "truncated message" }
        return length
    }

    private companion object {
        const val VARINT = 0
        const val FIXED64 = 1
        const val LENGTH_DELIMITED = 2
        const val FIXED32 = 5
    }
}
