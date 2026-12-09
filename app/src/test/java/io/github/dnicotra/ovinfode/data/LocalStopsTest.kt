package io.github.dnicotra.ovinfode.data

import io.github.dnicotra.ovinfode.FakeTransitous
import io.github.dnicotra.ovinfode.Fixtures
import io.github.dnicotra.ovinfode.country.Countries
import io.github.dnicotra.ovinfode.country.StopSource
import io.github.dnicotra.ovinfode.data.api.PlaceDto
import io.github.dnicotra.ovinfode.data.api.TransitousApi
import io.github.dnicotra.ovinfode.data.model.Departure
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Line
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.TransportMode
import io.github.dnicotra.ovinfode.util.distanceMeters
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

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

    private val aachen = LatLon(50.7678, 6.0912)

    @Test
    fun `the platforms of Aachen's bus station are one stop, whatever DELFI and AVV call them`() {
        val places = TransitousApi.json.decodeFromString<List<PlaceDto>>(Fixtures.text("mapstops_aachen_ungrouped.json"))
        val hbf = localStops(places).filter { it.stop.name.startsWith("Aachen Hbf") && it.distanceTo(aachen) < 200 }

        assertEquals(hbf.joinToString { "${it.stop.name} ${it.stop.id}" }, 2, hbf.size)
        val station = hbf.single { it.stop.name == "Aachen Hbf" }
        assertEquals("de-DELFI_de:05334:1008", station.stop.id)
        assertTrue(station.hasTrains)
        // Platforms "Aachen, Hbf" and "Aachen, Hauptbahnhof (Bus)" of place de:05334:1007, from DELFI and AVV.
        val buses = hbf.single { it.stop.name == "Aachen Hbf (Bus)" }
        assertEquals("de:05334:1007", registerPlace(buses.stop.id))
        assertTrue("${buses.points.size} platforms", buses.points.size >= 8)
        assertFalse(buses.hasTrains)
    }

    @Test
    fun `Aachen Hbf is listed once, the bus station shares its board`() = runBlocking {
        // Every stop of Aachen Hbf gets the same board: the trains and the buses.
        val (fake, repository) = repository(
            "/api/v6/map/stops" to "mapstops_aachen_ungrouped.json",
            "/api/v6/stoptimes" to "stoptimes_aachen_hbf.json",
        )
        val nearby = repository.nearbyStops(aachen)
        println(nearby.joinToString { "${it.stop.name} ${it.distanceMeters} m" })

        val hbf = nearby.filter { it.stop.name.startsWith("Aachen Hbf") }
        assertEquals(listOf("de-DELFI_de:05334:1008"), hbf.map { it.stop.id })
        assertTrue("stops named otherwise stay", nearby.any { it.stop.name == "Aachen, Normaluhr" })
        assertTrue(nearby.none { it.stop.id.startsWith("be-sncb_") || it.stop.id.startsWith("nl-OpenOV_") })

        // The home screen's previews use the boards just loaded.
        val loaded = fake.requestsTo("/api/v6/stoptimes").size
        assertTrue("$loaded boards compared", loaded in 2..8)
        repository.departures(hbf.single().stop, count = 8)
        assertEquals(loaded, fake.requestsTo("/api/v6/stoptimes").size)

        // "Also here" does not offer the bus station: its board is the one shown.
        assertTrue(repository.similarStops(hbf.single().stop).none { it.stop.name.startsWith("Aachen Hbf") })
    }

    @Test
    fun `Aachen Hbf's bus station shows its buses, not the station's trains`() = runBlocking {
        val (_, repository) = repository("/api/v6/stoptimes" to "stoptimes_aachen_hbf.json")
        val busStation = Stop("de-DELFI_de:05334:1007:1:1_G", "Aachen Hbf (Bus)", 50.76812, 6.08999, modes = sortedSetOf(TransportMode.BUS, TransportMode.ON_DEMAND))
        val departures = repository.departures(busStation, count = 30).departures

        assertTrue(departures.isNotEmpty())
        assertTrue(departures.joinToString { "${it.line.name} ${it.line.mode}" }, departures.all { it.line.mode == TransportMode.BUS || it.line.mode == TransportMode.ON_DEMAND })
        // Without modes (a stop saved by an older version), the board is the API's.
        val unknown = repository.departures(busStation.copy(id = "de-DELFI_de:05334:1007:2:2", modes = sortedSetOf()), count = 30).departures
        assertTrue(unknown.any { it.line.mode.isRail })
    }

    /** Recorded on 2026-12-04: the API put Andorra Bus's stops "Aina - 117" and "Aina - 118", 870 km away, on this board. */
    @Test
    fun `a board leaves out stops far from its own that the API grouped with it`() = runBlocking {
        val (_, repository) = repository("/api/v6/stoptimes" to "stoptimes_eppelheim_jakobsgasse.json")
        val jakobsgasse = Stop("de-DELFI_de:08226:695:0:RiW", "Eppelheim, Jakobsgasse", 49.401012, 8.632936)
        val recorded = Fixtures.stopTimes("stoptimes_eppelheim_jakobsgasse.json").departures
        assertTrue(recorded.any { it.stopId.orEmpty().startsWith("ad-Andorra-Bus") })

        val departures = repository.departures(jakobsgasse, count = 40).departures

        assertTrue(departures.none { it.stopId.orEmpty().startsWith("ad-Andorra-Bus") })
        assertTrue(departures.all { distanceMeters(jakobsgasse.location, it.stopLocation ?: jakobsgasse.location) < MAX_PLACE_METERS })
        // The stop's own tram 22 and buses 713 and 732 all stay.
        assertEquals(recorded.count { it.stopId == jakobsgasse.id }, departures.count { it.stopId == jakobsgasse.id })
    }

    /** Recorded on 2026-12-09: the API put all of Heidelberg Hbf, 330–500 m away, and Bahnstadt, Hauptbahnhof Süd on this board. */
    @Test
    fun `a board leaves out other stops of the stop register that the API grouped with it`() = runBlocking {
        val (_, repository) = repository("/api/v6/stoptimes" to "stoptimes_heidelberg_betriebshof.json")
        val betriebshof = Stop(
            "de-DELFI_de:08221:1144:2:RiN/O", "Heidelberg, Betriebshof", 49.40787, 8.676405,
            modes = sortedSetOf(TransportMode.TRAM, TransportMode.BUS),
        )
        val recorded = Fixtures.stopTimes("stoptimes_heidelberg_betriebshof.json").departures
        assertTrue(recorded.any { it.line.mode.isRail })

        val departures = repository.departures(betriebshof, count = 60).departures

        assertTrue(departures.joinToString { "${it.line.name} ${it.line.mode}" }, departures.none { it.line.mode.isRail })
        assertEquals(setOf("Heidelberg, Betriebshof"), departures.map { it.stopName }.toSet())
        // Every platform of Betriebshof stays, the bus stop 120 m away too.
        assertEquals(recorded.count { registerPlace(it.stopId) == "de:08221:1144" }, departures.size)
        assertTrue("each trip once", departures.groupBy { it.tripId }.values.all { it.size == 1 })
    }

    @Test
    fun `stops of the stop register named like the board's stop are part of it`() {
        assertTrue(sameStationNames("Aachen Hbf", "Aachen, Hauptbahnhof (Bus)"))
        assertTrue(sameStationNames("Köln Hbf", "Köln Breslauer Platz/Hbf"))
        assertTrue(sameStationNames("Heidelberg Hbf", "Bahnstadt, Hauptbahnhof Süd"))
        assertFalse(sameStationNames("Heidelberg, Betriebshof", "Heidelberg, Hauptbahnhof"))
        assertFalse(sameStationNames("Eppelheim, Jakobsgasse", "Eppelheim, Hildastraße"))
    }

    @Test
    fun `stops with boards of their own stay apart`() = runBlocking {
        val boards = mapOf(
            "nl-OpenOV_stoparea:17969" to "stoptimes_maastricht_station.json",
            "nl-OpenOV_NL:S:66590640" to "stoptimes_maastricht_buses_morning.json",
        )
        val fake = FakeTransitous(mapOf("/api/v6/map/stops" to "mapstops_maastricht_ungrouped.json")) { request ->
            if (request.url.encodedPath != "/api/v6/stoptimes") return@FakeTransitous null
            val stopId = request.url.queryParameter("stopId").orEmpty()
            val fixture = boards[stopId] ?: if ("flixbus" in stopId) "stoptimes_maastricht_bus_station.json" else null
            fixture?.let { 200 to Fixtures.text(it) } ?: (404 to """{"error":"no fixture"}""")
        }
        val names = TransitRepository(fake.api, userLanguage = { "nl" }).nearbyStops(maastricht).map { it.stop.name }

        assertTrue(names.toString(), names.containsAll(listOf("Maastricht", "Maastricht, Station Maastricht", "Maastricht (International Bus Station)")))
    }

    private fun departure(trip: String, minute: Long) = Departure(
        tripId = trip, line = Line("1", TransportMode.BUS), headsign = "X",
        scheduled = Instant.parse("2026-12-01T08:00:00Z").plusSeconds(minute * 60), estimated = null,
        platform = null, scheduledPlatform = null, cancelled = false, operator = null, stopId = null, stopName = "S", tripNumber = null,
    )

    @Test
    fun `a board covers another when it holds its departures, up to the time both reach`() {
        val busy = (0L..9L).map { departure("t$it", it) } // every minute until 08:09
        val quiet = listOf(0L, 4L, 8L, 30L).map { departure("t$it", it) } // until 08:30
        assertTrue(boardCovers(busy, busy))
        assertTrue("later departures are not compared", boardCovers(busy, quiet))
        assertFalse(boardCovers(quiet, busy))
        assertFalse(boardCovers(busy, listOf(0L, 4L, 8L).map { departure("other$it", it) }))
        assertFalse("too few to tell", boardCovers(busy, quiet.take(2)))
        assertFalse(boardCovers(emptyList(), busy))
    }

    @Test
    fun `places of the German stop register`() {
        assertEquals("de:05334:1007", registerPlace("de-DELFI_de:05334:1007:1:1_G"))
        assertEquals("de:05334:1007", registerPlace("de-AVV-Aachen_de:05334:1007:2:2"))
        assertEquals("de:05334:1008", registerPlace("de-DELFI_de:05334:1008"))
        assertEquals("de:09162:6", registerPlace("de-DELFI_de:09162:6:40"))
        assertEquals(null, registerPlace("nl-OpenOV_NL:S:66590640"))
        assertEquals(null, registerPlace("be-tec_gs:tec:LaAhaup2"))
        assertEquals(null, registerPlace("nl-OpenOV_2860697"))
    }
}
