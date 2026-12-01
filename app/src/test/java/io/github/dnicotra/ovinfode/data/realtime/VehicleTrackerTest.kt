package io.github.dnicotra.ovinfode.data.realtime

import io.github.dnicotra.ovinfode.data.model.TransportMode
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class VehicleTrackerTest {
    private val feed = requireNotNull(javaClass.getResource("/fixtures/vehicle_positions_nl.pb")).readBytes()
    private val requests = CopyOnWriteArrayList<Request>()
    private var time = 1_000_000L

    private val tracker = VehicleTracker(
        userAgent = "Abfahrten/test",
        client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val unchanged = request.header("If-None-Match") == "\"v1\""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (unchanged) 304 else 200).message("test")
                .header("ETag", "\"v1\"")
                .body((if (unchanged) ByteArray(0) else feed).toResponseBody("application/x-protobuf".toMediaType()))
                .build()
        }.build(),
        feeds = mapOf("nl-OpenOV" to "https://example.org/vehiclePositions.pb"),
        clock = { time },
    )

    @Test
    fun `finds the vehicle of a Transitous trip in its operator's feed`() = runBlocking {
        val fix = tracker.position("20261201_10:04_nl-OpenOV_403506069")
        assertNotNull(fix)
        assertEquals(51.265, fix!!.location.lat, 1e-3)
        assertEquals("Abfahrten/test", requests.single().header("User-Agent"))
        // Another day's run of the same trip has no position.
        assertNull(tracker.position("20261202_10:04_nl-OpenOV_403506069"))
        assertNull(tracker.position("20261201_10:04_nl-OpenOV_1"))
    }

    @Test
    fun `feeds are loaded at most every 20 seconds, and again only when changed`() = runBlocking {
        tracker.position("20261201_10:04_nl-OpenOV_403506069")
        tracker.position("20261201_10:04_nl-OpenOV_403506069")
        assertEquals(1, requests.size)

        time += VehicleTracker.MIN_INTERVAL_MILLIS
        assertNotNull("kept after 304 Not Modified", tracker.position("20261201_10:04_nl-OpenOV_403506069"))
        assertEquals(2, requests.size)
        assertEquals("\"v1\"", requests.last().header("If-None-Match"))
    }

    @Test
    fun `only operators with a feed are asked`() = runBlocking {
        assertTrue(tracker.covers("20261201_10:04_nl-OpenOV_403506069"))
        assertFalse(tracker.covers("20261126_07:03_de-DELFI_3490184955"))
        assertFalse(tracker.covers("not a trip id"))
        // OpenOV's positions are of buses, trams and metros, not of NS trains.
        assertTrue(tracker.covers("20261201_10:04_nl-OpenOV_403506069", TransportMode.BUS))
        assertTrue(tracker.covers("20261201_10:04_nl-OpenOV_403506069", TransportMode.SUBWAY))
        assertFalse(tracker.covers("20261201_10:01_nl-OpenOV_397435579", TransportMode.REGIONAL))
        assertNull(tracker.position("20261126_07:03_de-DELFI_3490184955"))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `trip ids with underscores in the feed's own id`() {
        val ref = VehicleTracker.parseTripId("20261201_09:05_be-tec_gt:tec:56755166-H_2026-H26_P2-Sem-N-3-12-0100000")
        assertEquals("be-tec", ref?.feed)
        assertEquals("gt:tec:56755166-H_2026-H26_P2-Sem-N-3-12-0100000", ref?.gtfsTripId)
        assertEquals("20261201", ref?.date)
    }

    @Test
    fun `every feed in the table is an https URL`() {
        assertTrue(VEHICLE_FEEDS.isNotEmpty())
        assertTrue(VEHICLE_FEEDS.values.all { it.startsWith("https://") })
        assertTrue("nl-OpenOV" in VEHICLE_FEEDS)
    }
}
