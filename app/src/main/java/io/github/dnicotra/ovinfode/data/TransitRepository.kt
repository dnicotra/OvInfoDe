package io.github.dnicotra.ovinfode.data

import io.github.dnicotra.ovinfode.country.Countries
import io.github.dnicotra.ovinfode.country.Country
import io.github.dnicotra.ovinfode.country.StopSource
import io.github.dnicotra.ovinfode.country.country
import io.github.dnicotra.ovinfode.data.api.ApiException
import io.github.dnicotra.ovinfode.data.api.TransitousApi
import io.github.dnicotra.ovinfode.data.model.Departure
import io.github.dnicotra.ovinfode.data.model.ErrorKind
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.NamedPlace
import io.github.dnicotra.ovinfode.data.model.NearbyStop
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.StopDepartures
import io.github.dnicotra.ovinfode.data.model.Trip
import io.github.dnicotra.ovinfode.util.boundingBox
import io.github.dnicotra.ovinfode.util.distanceMeters
import io.github.dnicotra.ovinfode.util.placeKey
import io.github.dnicotra.ovinfode.util.qualifyName
import io.github.dnicotra.ovinfode.util.SIMILAR_STOP_METERS
import io.github.dnicotra.ovinfode.util.shareStationWord
import io.github.dnicotra.ovinfode.util.similarStopNames
import io.github.dnicotra.ovinfode.util.similarStopsNearby
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

class TransitRepository(
    private val api: TransitousApi,
    private val towns: TownResolver = TownResolver(api),
    /** The language the user reads (for tests; the app follows the device). */
    private val userLanguage: () -> String = TransitousApi::defaultLanguage,
    /** Milliseconds, for how fresh a board is (for tests). */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * Where the departure boards were that listed a stop id: trips opened from a board are
     * asked for in that board's language (see [Country.requestLanguage]).
     */
    private val boardLocations = ConcurrentHashMap<String, LatLon>()

    /** The language to ask for places [at] this position, in country [country]. */
    private fun languageAt(at: LatLon, country: Country = Countries.at(at)): String =
        country.requestLanguage(userLanguage(), at)

    /**
     * Stops matching [query]. The geocoder answers with the name in the language that matched,
     * so the user's language is fine everywhere. Stops of one name a few steps apart
     * (platforms of De Lijn, the same station in two feeds) share their departures: kept once.
     */
    suspend fun searchStops(query: String, near: LatLon?): List<Stop> {
        val found = api.geocode(query, near, language = userLanguage())
            .filter { it.type == "STOP" }
            .map { it.toStop() }
            .distinctBy { it.id }
        return nationalVersions(found)
            .distinctBy { it.id }
            .fold(mutableListOf()) { kept, stop ->
                if (kept.none { it.name == stop.name && distanceMeters(it.location, stop.location) < SAME_STOP_METERS }) kept += stop
                kept
            }
    }

    /** National versions of stops found in other feeds, by stop id; a stop maps to itself when there is none. */
    private val nationalVersions = ConcurrentHashMap<String, Stop>()

    /**
     * [stops] with those of other feeds replaced by the national stop they stand for (see
     * [nationalVersionOf]): the geocoder, like the map, often answers with a copy, e.g. with
     * DELFI's "Amsterdam-Centraal" or with FlixBus's stop for Maastricht's bus station. The
     * copies of one station lie close together, so one request covers each area; areas that
     * cannot be checked keep their stops as found.
     */
    private suspend fun nationalVersions(stops: List<Stop>): List<Stop> {
        val unknown = stops.take(MAX_RESOLVED_RESULTS)
            .filter { Countries.source(it) != StopSource.NATIONAL && !nationalVersions.containsKey(it.id) }
        val areas = mutableListOf<MutableList<Stop>>()
        unknown.forEach { stop ->
            areas.firstOrNull { distanceMeters(it.first().location, stop.location) <= RESOLVE_AREA_METERS }?.add(stop)
                ?: areas.add(mutableListOf(stop))
        }
        coroutineScope {
            areas.take(MAX_RESOLVED_AREAS).map { area ->
                async {
                    val (min, max) = boundingBox(area.first().location, RESOLVE_AREA_METERS + RESOLVE_METERS)
                    val local = safeCall { localStops(api.mapStops(min, max, language = languageAt(area.first().location), grouped = false)) }
                        .getOrNull() ?: return@async
                    if (nationalVersions.size > MAX_BOARD_LOCATIONS) nationalVersions.clear()
                    area.forEach { stop -> nationalVersions[stop.id] = nationalVersionOf(stop, local)?.copy(area = stop.area) ?: stop }
                }
            }.awaitAll()
        }
        return stops.map { nationalVersions[it.id] ?: it }
    }

    /**
     * Stops around [center], closest first, as the national timetable knows them (see
     * [localStops]). Starts with a small radius and widens it in rural areas until a few stops
     * are found.
     */
    suspend fun nearbyStops(center: LatLon, limit: Int = 15): List<NearbyStop> {
        var radius = 500
        var found: List<Located> = emptyList()
        while (radius <= 4000) {
            val (min, max) = boundingBox(center, radius)
            found = localStops(api.mapStops(min, max, language = languageAt(center), grouped = false))
                .map { local -> Located(local, local.distanceTo(center).toInt()) }
                .filter { it.distance <= radius }
                .let(::sameNameOnce)
                .sortedBy { it.distance }
            if (found.size >= 5) break
            radius *= 2
        }
        return withoutSharedBoards(found).take(limit).map { NearbyStop(it.local.stop, it.distance) }
    }

    /** A stop to list and its distance. */
    private class Located(val local: LocalStop, val distance: Int)

    /**
     * Stops of one name kept once (both sides of a street; GVB's eight areas at Amsterdam
     * Centraal): the national one with the most platforms, at the distance of the closest.
     * Stations named alike by different names stay apart for [withoutSharedBoards] to decide:
     * Rotterdam Centraal's trains and RET's "Rotterdam, Rotterdam Centraal" have boards of their own.
     */
    private fun sameNameOnce(stops: List<Located>): List<Located> =
        stops.groupBy { if (it.local.isStation) "${it.local.stop.name}|${it.local.rawName}" else it.local.stop.name }
            .map { (_, same) ->
                val kept = same.minWith(compareBy({ it.local.source != StopSource.NATIONAL }, { -it.local.points.size }, { it.distance }))
                Located(kept.local, same.minOf { it.distance })
            }

    /** True when [a] and [b] may be one place, with one board: close together and named alike. */
    private fun mayShareBoard(a: LocalStop, b: LocalStop): Boolean =
        a.distanceTo(b) <= SHARED_BOARD_METERS &&
            (a.stop.name == b.stop.name || similarStopNames(a.stop.name, b.stop.name) || shareStationWord(a.stop.name, b.stop.name))

    /**
     * [stops] without those whose departures are all on the board of another stop listed, like
     * Aachen Hbf's bus station, whose board is the station's (see [boardCovers]). Only stops that
     * may be one place are compared, the closest ones; the one kept is the national one with
     * trains and the most platforms, at the distance of the closest. Stops whose boards cannot
     * be loaded stay.
     */
    private suspend fun withoutSharedBoards(stops: List<Located>): List<Located> {
        val checked = stops.take(MAX_SHARED_BOARD_CHECKS)
        val candidates = checked.filter { a -> checked.any { b -> b !== a && mayShareBoard(a.local, b.local) } }
        if (candidates.size < 2) return stops
        val boards = boardsOf(candidates.map { it.local.stop })
        val kept = mutableListOf<Located>()
        val mergedInto = HashMap<Located, Located>()
        candidates
            .sortedWith(compareBy({ it.local.source != StopSource.NATIONAL }, { !it.local.hasTrains }, { -it.local.points.size }, { it.distance }))
            .forEach { stop ->
                val board = boards[stop.local.stop.id]
                val keeper = board?.let { kept.firstOrNull { k -> mayShareBoard(k.local, stop.local) && boards[k.local.stop.id]?.let { boardCovers(it, board) } == true } }
                if (keeper == null) kept += stop else mergedInto[stop] = keeper
            }
        if (mergedInto.isEmpty()) return stops
        val closest = mergedInto.entries.groupBy({ it.value }, { it.key.distance })
        return stops.filter { it !in mergedInto }
            .map { stop -> closest[stop]?.let { Located(stop.local, minOf(stop.distance, it.min())) } ?: stop }
            .sortedBy { it.distance }
    }

    /** The first departures of [stops] by stop id, loaded together; stops whose board cannot be loaded are missing. */
    private suspend fun boardsOf(stops: List<Stop>): Map<String, List<Departure>> = coroutineScope {
        stops.distinctBy { it.id }
            .map { stop -> async { safeCall { departures(stop, SHARED_BOARD_DEPARTURES) }.getOrNull()?.let { stop.id to it.departures } } }
            .awaitAll()
            .filterNotNull()
            .toMap()
    }

    /** Boards loaded in the last few seconds, by stop id, with the number of departures asked for. */
    private class FreshBoard(val loaded: Long, val count: Int, val board: StopDepartures)

    private val freshBoards = ConcurrentHashMap<String, FreshBoard>()

    /**
     * The departures of [stop], [count] at most: from now on, or from [from] on (departures that
     * have left), or the page that [pageCursor] points to.
     */
    suspend fun departures(stop: Stop, count: Int, pageCursor: String? = null, from: Instant? = null): StopDepartures {
        // Boards just loaded to compare stops are shown again as previews on the home screen.
        val fromNow = pageCursor == null && from == null
        if (fromNow) {
            freshBoards[stop.id]?.takeIf { clock() - it.loaded < FRESH_BOARD_MILLIS && it.count >= count }?.let { fresh ->
                if (fresh.count == count) return fresh.board
                return fresh.board.copy(departures = fresh.board.departures.take(count), nextPageCursor = null)
            }
        }
        val board = loadDepartures(stop, count, pageCursor, from)
        if (fromNow) {
            if (freshBoards.size > MAX_RECENT_BOARDS * 4) freshBoards.clear()
            freshBoards[stop.id] = FreshBoard(clock(), count, board)
        }
        return board
    }

    private suspend fun loadDepartures(stop: Stop, count: Int, pageCursor: String?, from: Instant?): StopDepartures {
        val language = languageAt(stop.location, stop.country())
        val result = api.stopTimes(stop.id, stop.location, count, pageCursor, language, from).toStopDepartures(userLanguage())
            .let { it.copy(departures = departuresOfStop(it.departures, stop)) }
        if (boardLocations.size > MAX_BOARD_LOCATIONS) boardLocations.clear()
        boardLocations[stop.id] = stop.location
        result.departures.forEach { departure -> departure.stopId?.let { boardLocations[it] = stop.location } }
        val board = result.copy(departures = withTowns(result.departures, contextStopId = stop.id))
        if (pageCursor == null) synchronized(recentBoards) { recentBoards[stop.id] = board }
        return board
    }

    /** Recently loaded first pages of departure boards, by stop id: the map shows their platforms without asking again. */
    private val recentBoards = object : LinkedHashMap<String, StopDepartures>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StopDepartures>) = size > MAX_RECENT_BOARDS
    }

    /** The departures of [stop] for its map: the board loaded last, else asked for now. */
    suspend fun departuresForMap(stop: Stop): StopDepartures =
        synchronized(recentBoards) { recentBoards[stop.id] } ?: departures(stop, MAP_DEPARTURES)

    private val similarStopsCache = ConcurrentHashMap<String, List<NearbyStop>>()

    /**
     * Stops of the same place as [stop] that the timetables keep apart: close by and with a
     * similar name ("Gare de Lyon" for the Paris metro and RER, "Paris Gare de Lyon" for SNCF).
     * See [similarStopsNearby].
     */
    suspend fun similarStops(stop: Stop): List<NearbyStop> {
        similarStopsCache[stop.id]?.let { return it }
        val (min, max) = boundingBox(stop.location, SIMILAR_STOP_METERS)
        val candidates = localStops(api.mapStops(min, max, language = languageAt(stop.location, stop.country()), grouped = false))
            .map { it.stop }
        val result = withoutBoardsOf(stop, similarStopsNearby(stop, candidates))
        if (similarStopsCache.size > MAX_BOARD_LOCATIONS) similarStopsCache.clear()
        similarStopsCache[stop.id] = result
        return result
    }

    /**
     * [similar] without the stops whose departures are on [stop]'s board or on that of a stop
     * listed before them: offering them would show the same board again (Aachen Hbf's bus station).
     */
    private suspend fun withoutBoardsOf(stop: Stop, similar: List<NearbyStop>): List<NearbyStop> {
        if (similar.isEmpty()) return similar
        val checked = similar.take(MAX_SHARED_BOARD_CHECKS)
        val boards = boardsOf(listOf(stop) + checked.map { it.stop })
        val shown = listOfNotNull(boards[stop.id]).toMutableList()
        return similar.filter { other ->
            val board = boards[other.stop.id] ?: return@filter true
            if (shown.any { boardCovers(it, board) }) return@filter false
            shown += board
            true
        }
    }

    /**
     * A trip with all its stops; [contextStopId] is the stop the user came from. [withShape]: also
     * where the trip runs, for its map.
     */
    suspend fun trip(tripId: String, contextStopId: String? = null, withShape: Boolean = false): Trip {
        // The trip's feed decides; without a board to go by (e.g. after the app was restarted), the country's default.
        val board = contextStopId?.let { boardLocations[it] }
        val country = Countries.ofTrip(tripId) ?: board?.let { Countries.at(it) }
        val language = country?.requestLanguage(userLanguage(), board) ?: userLanguage()
        val trip = api.trip(tripId, language, withShape).toTrip(tripId, userLanguage())
        val context = contextStopId ?: trip.stops.firstOrNull()?.id
        val candidates = trip.stops.map { it.place }.filter { it.country().needsTown(it, context) }
        if (candidates.isEmpty()) return trip
        val known = towns.towns(candidates)
        if (known.isEmpty()) return trip
        val stops = trip.stops.map { stop ->
            known[placeKey(stop.place)]?.let { town -> stop.copy(name = stop.place.country().stopName(qualifyName(stop.name, town), Countries.ofFeed(stop.id), stop.id)) } ?: stop
        }
        val headsign = if (trip.headsign == trip.stops.lastOrNull()?.name) stops.last().name else trip.headsign
        return trip.copy(stops = stops, headsign = headsign)
    }

    /** Adds the town to destinations like "Hauptbahnhof" that lie elsewhere (see [io.github.dnicotra.ovinfode.country.Country.needsTown]). */
    private suspend fun withTowns(departures: List<Departure>, contextStopId: String?): List<Departure> {
        // Only when the headsign is the bare name of the final stop; other headsigns are written by the operator.
        fun Departure.candidate(): NamedPlace? = destination?.takeIf { headsign == it.name && it.country().needsTown(it, contextStopId) }
        val candidates = departures.mapNotNull { it.candidate() }
        if (candidates.isEmpty()) return departures
        val known = towns.towns(candidates)
        if (known.isEmpty()) return departures
        return departures.map { departure ->
            val destination = departure.candidate() ?: return@map departure
            val town = known[placeKey(destination)] ?: return@map departure
            val name = destination.country().stopName(qualifyName(departure.headsign, town), Countries.ofTrip(departure.tripId), destination.id)
            departure.copy(headsign = name, destination = departure.destination?.copy(name = name))
        }
    }
}

private const val MAX_BOARD_LOCATIONS = 2000
private const val SAME_STOP_METERS = 300
private const val MAX_RECENT_BOARDS = 8
private const val MAP_DEPARTURES = 60

/** Stops this close together and named alike may share their board; the closest ones are compared. */
private const val SHARED_BOARD_METERS = 300
private const val MAX_SHARED_BOARD_CHECKS = 8
private const val SHARED_BOARD_DEPARTURES = 12

/** A board loaded this recently is not asked for again (stops compared, then shown as previews). */
private const val FRESH_BOARD_MILLIS = 15_000L

/** Search results checked for a national version: the first ones, in at most a few areas. */
private const val MAX_RESOLVED_RESULTS = 8
private const val MAX_RESOLVED_AREAS = 3
private const val RESOLVE_AREA_METERS = 500

/** Runs [block], turning failures (but not cancellation) into a [Result]. */
suspend fun <T> safeCall(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

fun Throwable.toErrorKind(): ErrorKind = when (this) {
    is ApiException -> if (code == 404) ErrorKind.NOT_FOUND else ErrorKind.SERVER
    is SerializationException, is IllegalArgumentException -> ErrorKind.SERVER
    is IOException -> ErrorKind.NETWORK
    else -> ErrorKind.UNKNOWN
}
