package io.github.dnicotra.ovinfode.util

import io.github.dnicotra.ovinfode.Fixtures
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Line
import io.github.dnicotra.ovinfode.data.model.TransportMode
import io.github.dnicotra.ovinfode.data.model.Trip
import io.github.dnicotra.ovinfode.data.model.TripStop
import io.github.dnicotra.ovinfode.data.realtime.VehicleFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TripPositionTest {
    private val t0: Instant = Instant.parse("2026-12-01T09:00:00Z")
    private fun at(minutes: Double): Instant = t0.plusMillis((minutes * 60_000).toLong())

    /** Three stops on a meridian 1.11 km apart: arrive and leave at [times] (minutes after 09:00). */
    private fun trip(realtime: Boolean = false, shape: List<LatLon> = emptyList(), vararg times: Pair<Double, Double>): Trip {
        val stops = times.mapIndexed { i, (arrival, departure) ->
            TripStop(
                id = "s$i", name = "Stop $i", lat = 52.0 + i * 0.01, lon = 5.0,
                scheduledArrival = at(arrival), arrival = if (realtime) at(arrival + 2) else null,
                scheduledDeparture = at(departure), departure = if (realtime) at(departure + 2) else null,
                platform = null, scheduledPlatform = null, cancelled = false,
            )
        }
        return Trip("t", Line("1", TransportMode.BUS), "Stop 2", null, null, realtime, false, stops, emptyList(), shape)
    }

    private val plain = trip(false, emptyList(), 0.0 to 0.0, 10.0 to 11.0, 20.0 to 20.0)

    @Test
    fun `between two stops in proportion to the time, from the timetable`() {
        val vehicle = estimatedVehicle(plain, at(5.0))!!
        assertEquals(PositionSource.TIMETABLE, vehicle.source)
        assertEquals(52.005, vehicle.location.lat, 1e-6)
        assertEquals(1, vehicle.nextStop)
        // At the stop while it waits there.
        assertEquals(52.01, estimatedVehicle(plain, at(10.5))!!.location.lat, 1e-6)
        assertEquals(2, estimatedVehicle(plain, at(10.5))!!.nextStop)
    }

    @Test
    fun `none before departure, after arrival or for a cancelled trip`() {
        assertNull(estimatedVehicle(plain, at(-1.0)))
        assertNull(estimatedVehicle(plain, at(20.0)))
        assertNull(estimatedVehicle(plain.copy(cancelled = true), at(5.0)))
    }

    @Test
    fun `real-time times move the vehicle and say so`() {
        val late = trip(true, emptyList(), 0.0 to 0.0, 10.0 to 11.0, 20.0 to 20.0)
        // Two minutes late: at 09:05 it is where the timetable has it at 09:03.
        val vehicle = estimatedVehicle(late, at(5.0))!!
        assertEquals(PositionSource.REALTIME, vehicle.source)
        assertEquals(52.003, vehicle.location.lat, 1e-6)
        assertNotNull("still on its way after the timetable's arrival", estimatedVehicle(late, at(21.0)))
    }

    @Test
    fun `along the shape, not straight from stop to stop`() {
        // A detour east between the first two stops doubles the distance there.
        val shape = listOf(LatLon(52.0, 5.0), LatLon(52.0, 5.0 + 0.01 / 0.6157), LatLon(52.01, 5.0 + 0.01 / 0.6157), LatLon(52.01, 5.0), LatLon(52.02, 5.0))
        val detour = trip(false, shape, 0.0 to 0.0, 10.0 to 10.0, 20.0 to 20.0)
        val route = TripRoute(detour)
        assertEquals(0.0, route.stopDistance(0), 1.0)
        assertEquals(3 * 1113.0, route.stopDistance(1), 15.0)
        // Half-way in time is the far corner of the detour.
        val halfway = estimatedVehicle(detour, at(5.0), route)!!.location
        assertEquals(52.005, halfway.lat, 1e-4)
        assertTrue(halfway.lon > 5.015)
    }

    @Test
    fun `a line passing a stop twice keeps the stops in order`() {
        // Out and back: the first and the last stop are the same place.
        val shape = listOf(LatLon(52.0, 5.0), LatLon(52.02, 5.0), LatLon(52.0, 5.0))
        val stops = trip(false, shape, 0.0 to 0.0, 10.0 to 10.0, 20.0 to 20.0).let { t ->
            t.copy(stops = listOf(t.stops[0], t.stops[2], t.stops[0].copy(id = "back")))
        }
        val route = TripRoute(stops)
        assertEquals(0.0, route.stopDistance(0), 1.0)
        assertEquals(route.length / 2, route.stopDistance(1), 5.0)
        assertEquals(route.length, route.stopDistance(2), 5.0)
    }

    @Test
    fun `a recent GPS position wins, an old one gives way to the estimate`() {
        val fix = VehicleFix("t", null, LatLon(52.004, 5.0001), 10f, at(4.5))
        val gps = mapVehicle(plain, fix, at(5.0))!!
        assertEquals(PositionSource.GPS, gps.source)
        assertEquals(fix.location, gps.location)
        assertEquals(1, gps.nextStop)
        assertEquals(PositionSource.TIMETABLE, mapVehicle(plain, fix.copy(time = at(-1.0)), at(5.0))!!.source)
        // Also before the timetable's departure: the bus is there.
        assertEquals(PositionSource.GPS, mapVehicle(plain, fix.copy(time = at(-1.0)), at(-0.5))!!.source)
    }

    @Test
    fun `the recorded Dutch bus between Kroonwiel and Molenakkerdreef`() {
        // Bus 2 from Weert station to Laar on 2026-12-01, with real-time data and its shape.
        val trip = Fixtures.trip("trip_nl_bus_shape.json", "20261201_10:04_nl-OpenOV_403506069", "nl")
        assertTrue(trip.shape.size > 100)
        val vehicle = estimatedVehicle(trip, Instant.parse("2026-12-01T09:11:30Z"))!!
        assertEquals(PositionSource.REALTIME, vehicle.source)
        assertEquals("Weert, Molenakkerdreef", trip.stops[vehicle.nextStop!!].name)
        val kroonwiel = trip.stops[5].let { LatLon(it.lat, it.lon) }
        val molenakkerdreef = trip.stops[6].let { LatLon(it.lat, it.lon) }
        val apart = distanceMeters(kroonwiel, molenakkerdreef)
        assertTrue(distanceMeters(vehicle.location, kroonwiel) < apart && distanceMeters(vehicle.location, molenakkerdreef) < apart)
        // The GPS said it was at Molenakkerdreef at 09:11:20, 200 m further.
        val gps = LatLon(51.265, 5.70783)
        assertTrue(distanceMeters(vehicle.location, gps) < 400)
    }
}
