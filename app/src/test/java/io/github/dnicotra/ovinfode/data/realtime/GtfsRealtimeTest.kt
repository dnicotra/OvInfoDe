package io.github.dnicotra.ovinfode.data.realtime

import io.github.dnicotra.ovinfode.data.model.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Vehicle positions recorded on 2026-12-01 around 10:10 local time: OpenOV's Dutch feed cut down to
 * three buses, a vehicle without position and a trip update (re-encoded), and GTT's Turin feed via
 * BusOne as it came.
 */
class GtfsRealtimeTest {
    private fun bytes(name: String) = requireNotNull(javaClass.getResource("/fixtures/$name")).readBytes()

    @Test
    fun `Dutch buses with trip, service day, position, heading and time`() {
        val fixes = GtfsRealtime.vehiclePositions(bytes("vehicle_positions_nl.pb"))

        assertEquals("only vehicles with a trip and a position", 3, fixes.size)
        val bus = fixes.first()
        assertEquals("403506069", bus.tripId)
        assertEquals("20261201", bus.startDate)
        assertEquals(51.26500, bus.location.lat, 1e-5)
        assertEquals(5.70783, bus.location.lon, 1e-5)
        assertEquals(Instant.parse("2026-12-01T09:11:20Z"), bus.time)
        assertTrue(fixes.all { it.location.lat in 50.7..53.6 && it.location.lon in 3.3..7.3 })
    }

    @Test
    fun `a whole feed of another producer`() {
        val fixes = GtfsRealtime.vehiclePositions(bytes("vehicle_positions_gtt.pb"))

        assertTrue("${fixes.size} vehicles", fixes.size > 300)
        assertTrue(fixes.all { it.tripId.isNotEmpty() && it.time != null })
        // Turin and its surroundings.
        val turin = LatLon(45.07, 7.68)
        assertTrue(fixes.count { kotlin.math.abs(it.location.lat - turin.lat) < 0.6 && kotlin.math.abs(it.location.lon - turin.lon) < 0.8 } > fixes.size * 9 / 10)
    }

    @Test
    fun `broken feeds fail instead of making up vehicles`() {
        val feed = bytes("vehicle_positions_nl.pb")
        assertThrows(IllegalArgumentException::class.java) { GtfsRealtime.vehiclePositions(feed.copyOf(feed.size - 7)) }
        assertTrue(GtfsRealtime.vehiclePositions(ByteArray(0)).isEmpty())
    }
}
