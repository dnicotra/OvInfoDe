package io.github.dnicotra.ovinfode.data

import io.github.dnicotra.ovinfode.FakeTransitous
import io.github.dnicotra.ovinfode.country.Countries
import io.github.dnicotra.ovinfode.country.StopSource
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.util.distanceMeters
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stations that are in several feeds, as recorded on 2026-11-30: Maastricht station (OpenOV,
 * DELFI, SNCB, European Sleeper; De Lijn and TEC at the bus station; FlixBus across the station)
 * and Amsterdam Centraal (OpenOV and DELFI, FlixBus at the bus station).
 */
class LocalStopsTest {

    private val maastricht = LatLon(50.8500, 5.7054)
    private val busBays = LatLon(50.8511, 5.7043)
    private val flixBusMaastricht = Stop("eu-flixbus_dcbd7a02-9603-11e6-9066-549f350fcb0c", "Maastricht (International Bus Station)", 50.852543, 5.705562)
    private val busStation = Stop("nl-OpenOV_NL:S:66590640", "Maastricht, Station Maastricht", 50.85112, 5.70429)

    private fun repository(vararg routes: Pair<String, String>) = FakeTransitous(routes.toMap()).let { it to TransitRepository(it.api, userLanguage = { "nl" }) }

    @Test
    fun `stops near Maastricht station are the Dutch ones, FlixBus's stop is one of its own`() = runBlocking {
        val (_, repository) = repository("/api/v6/map/stops" to "mapstops_maastricht_ungrouped.json")
        val nearby = repository.nearbyStops(maastricht)
        val byName = nearby.associateBy { it.stop.name }

        assertEquals("each name once", nearby.size, byName.size)
        // The train station and the bus station, as the Dutch timetable has them, each with all its platforms.
        assertEquals("nl-OpenOV_stoparea:17969", byName.getValue("Maastricht").stop.id)
        val buses = byName.getValue("Maastricht, Station Maastricht").stop
        assertEquals("nl-OpenOV_NL:S:66590640", buses.id)
        assertTrue("bus station where its bays are", distanceMeters(buses.location, busBays) < 40)
        // Not the copies of other timetables: SNCB's "Maastricht (NL)", European Sleeper's "Maastricht", DELFI's, TEC's.
        assertTrue(nearby.none { Countries.source(it.stop) == StopSource.FOREIGN })
        assertFalse(nearby.any { it.stop.id.startsWith("eu-european-sleeper") })
        // FlixBus's stop across the station stays a stop of its own, where it is (FlixBus has it in two feeds: once).
        val flixBus = byName.getValue("Maastricht (International Bus Station)").stop
        assertTrue(flixBus.id, flixBus.id.endsWith("flixbus_dcbd7a02-9603-11e6-9066-549f350fcb0c"))
        assertTrue(distanceMeters(flixBus.location, busBays) > 150)
        assertEquals(nearby.sortedBy { it.distanceMeters }, nearby)
    }

    @Test
    fun `Amsterdam Centraal is the Dutch station, not the German timetable's copy`() = runBlocking {
        val (_, repository) = repository("/api/v6/map/stops" to "mapstops_amsterdam_centraal_ungrouped.json")
        val nearby = repository.nearbyStops(LatLon(52.3784, 4.9003))

        val station = nearby.single { it.stop.name == "Amsterdam Centraal" }.stop
        assertTrue(station.id, station.id.startsWith("nl-OpenOV_"))
        assertTrue(nearby.none { it.stop.id.startsWith("de-DELFI_") })
        // Eurostar's and European Sleeper's platforms are the station's; FlixBus's bus stops are stops of their own.
        assertTrue(nearby.none { it.stop.id.contains("eurostar") || it.stop.id.startsWith("eu-european-sleeper") })
        assertTrue(nearby.any { it.stop.name == "Amsterdam Central Station (Bus stop H)" })
        // GVB's eight areas around the station (metro, trams, buses, ferries) are one stop, not one per area or platform.
        assertEquals(1, nearby.count { it.stop.name == "Amsterdam, Centraal Station" })
    }

    @Test
    fun `the bus station's board leaves out FlixBus from across the station`() = runBlocking {
        val (_, repository) = repository("/api/v6/stoptimes" to "stoptimes_maastricht_bus_station.json")
        val departures = repository.departures(busStation, count = 40).departures

        assertTrue(departures.isNotEmpty())
        assertTrue(departures.none { it.stopId.orEmpty().startsWith("eu-flixbus") })
        // Copies of the bays in other timetables are the bus station: De Lijn's and TEC's buses to Belgium stay.
        assertTrue(departures.any { it.stopId.orEmpty().startsWith("be-delijn") })
        assertTrue(departures.any { it.stopId.orEmpty().startsWith("be-tec") })
    }

    @Test
    fun `FlixBus's stop shows only its coaches`() = runBlocking {
        val (_, repository) = repository("/api/v6/stoptimes" to "stoptimes_maastricht_bus_station.json")
        val departures = repository.departures(flixBusMaastricht, count = 40).departures

        assertTrue(departures.isNotEmpty())
        assertTrue(departures.all { it.stopId.orEmpty().startsWith("eu-flixbus") })
    }

    @Test
    fun `search finds the Dutch stations behind the copies, with one request per area`() = runBlocking {
        val (fake, repository) = repository(
            "/api/v1/geocode" to "geocode_maastricht_station.json",
            "/api/v6/map/stops" to "mapstops_maastricht_ungrouped.json",
        )
        val found = repository.searchStops("Maastricht station", near = null)
        val ids = found.map { it.id }

        // The geocoder answered with FlixBus's stop for the bus station, SNCB's and DELFI's for the station.
        assertTrue(ids.toString(), "nl-OpenOV_NL:S:66590640" in ids)
        assertEquals("Maastricht, Station Maastricht", found.first { it.id == "nl-OpenOV_NL:S:66590640" }.name)
        assertEquals(1, ids.count { it == "nl-OpenOV_stoparea:17969" })
        assertTrue(ids.none { it.startsWith("be-sncb_") || it.startsWith("de-DELFI_") || it.startsWith("eu-") })
        assertEquals("first result stays first", "nl-OpenOV_NL:S:66590640", ids.first())
        val lookups = fake.requestsTo("/api/v6/map/stops")
        assertTrue("${lookups.size} lookups", lookups.size in 1..3)
        assertTrue(lookups.all { it.url.queryParameter("grouped") == "false" })

        repository.searchStops("Maastricht station", near = null)
        assertEquals("answers are kept", lookups.size, fake.requestsTo("/api/v6/map/stops").size)
    }

    @Test
    fun `a stop of another feed without a national stop nearby is kept`() {
        val eindhovenFlixBus = Stop("eu-flixbus_dcc15c7e-9603-11e6-9066-549f350fcb0c", "Eindhoven Station (John F. Kennedylaan)", 51.4443, 5.4790)
        val station = LocalStop(Stop("nl-OpenOV_stoparea:17940", "Eindhoven Centraal", 51.4430, 5.4800), StopSource.NATIONAL, listOf(LatLon(51.4430, 5.4800)))
        assertEquals(null, nationalVersionOf(eindhovenFlixBus, listOf(station)))
    }
}
