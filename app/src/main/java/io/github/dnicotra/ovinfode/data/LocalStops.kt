package io.github.dnicotra.ovinfode.data

import io.github.dnicotra.ovinfode.country.Countries
import io.github.dnicotra.ovinfode.country.StopSource
import io.github.dnicotra.ovinfode.data.api.PlaceDto
import io.github.dnicotra.ovinfode.data.model.Departure
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.TransportMode
import io.github.dnicotra.ovinfode.util.distanceMeters
import io.github.dnicotra.ovinfode.util.shareStationWord
import io.github.dnicotra.ovinfode.util.significantWords
import io.github.dnicotra.ovinfode.util.similarStopNames

/*
 * Stops as the timetable of their own country knows them.
 *
 * Transitous merges the timetables of all countries, and big stations are in several of them
 * (see [StopSource]). Asked for the stops of an area, the API returns one stop per group of
 * stops it considers one place, and it often picks a copy to stand for the group: Maastricht
 * station was "Maastricht (NL)" from SNCB's timetable and "Maastricht" from European Sleeper's,
 * its bus station was FlixBus's "Maastricht (International Bus Station)", 160 m away on the
 * other side of the station; Amsterdam and Utrecht Centraal were the German timetable's copies.
 *
 * The app therefore asks for every stop and platform of every feed and builds the list itself:
 * the national timetable's stops, with its names and positions, and the stations it defines
 * (all platforms of a station as one stop); other countries' copies only where the national
 * timetable has nothing; international operators' stops as stops of their own, as they are.
 */

/** Copies of a stop in other countries' timetables lie this close to it (a few dozen metres; Utrecht Centraal 55 m). */
internal const val COPY_METERS = 80

/** An operator's stop named exactly like a national stop this close by is that stop (European Sleeper's "Maastricht"). */
internal const val SAME_NAME_METERS = 400

/**
 * Departures of operators' coaches farther than this from the stop they are listed with leave
 * from a stop of their own, and the other way round (FlixBus in Maastricht, 160–190 m away).
 */
internal const val OWN_STOP_METERS = 60

/**
 * Stops farther than this from the stop whose board lists them are not part of its place. Those
 * that are lie up to 400 m away (Brussels De Brouckère, Munich Hbf's north side); the API's
 * grouping of stops can be wrong, though: it put two stops in Andorra, 870 km away, on the board
 * of Eppelheim, Jakobsgasse (December 2026).
 */
internal const val MAX_PLACE_METERS = 2_000

/** How far from a search result its national version can lie (the API may show a station by a member 150 m away). */
internal const val RESOLVE_METERS = 300

/**
 * A stop to list, with where its platforms are. [rawName] is its name as the timetable writes it;
 * [isStation]: the platforms of a station (a parent station, or one place of the German stop
 * register) rather than a single stop.
 */
data class LocalStop(
    val stop: Stop,
    val source: StopSource,
    val points: List<LatLon>,
    val rawName: String = stop.name,
    val isStation: Boolean = false,
) {
    /** Distance from [at] to the closest platform. */
    fun distanceTo(at: LatLon): Double = points.minOf { distanceMeters(at, it) }

    /** Distance between the closest platforms of this stop and [other]. */
    fun distanceTo(other: LocalStop): Double = other.points.minOf { distanceTo(it) }

    /** Trains leave from here (not only trams, metros, buses or boats). */
    val hasTrains: Boolean get() = stop.modes.any { it in trainModes }
}

private val trainModes = setOf(TransportMode.LONG_DISTANCE, TransportMode.REGIONAL, TransportMode.SUBURBAN)

private class Candidate(val place: PlaceDto, val stop: Stop, val source: StopSource)

/**
 * The stops to list for [places], every stop and platform of every feed (`map/stops` ungrouped):
 * - the national timetable's stops, the platforms of a station as one stop (its parent station);
 * - stops of other countries' timetables only where the national one has none within
 *   [COPY_METERS]: elsewhere they are copies of it, and the API lists their departures with it;
 * - international operators' coach stops as stops of their own, unless a national stop within
 *   [SAME_NAME_METERS] has the same name; their train stops count as copies.
 */
fun localStops(places: List<PlaceDto>): List<LocalStop> {
    val candidates = places.mapNotNull { place ->
        place.stopId ?: return@mapNotNull null
        Candidate(place, place.toStop(), Countries.source(place.stopId, place.lat, place.lon))
    }
    val national = candidates.filter { it.source == StopSource.NATIONAL }
    fun hasNationalStop(c: Candidate, withinMeters: Int, sameName: Boolean) = national.any {
        (!sameName || it.stop.name == c.stop.name) && distanceMeters(it.stop.location, c.stop.location) <= withinMeters
    }
    return candidates
        .filter { c ->
            when (c.source) {
                StopSource.NATIONAL -> true
                StopSource.FOREIGN -> !hasNationalStop(c, COPY_METERS, sameName = false)
                // Operators' trains (Eurostar, FlixTrain, European Sleeper) stop at the station's platforms: copies too.
                StopSource.OPERATOR -> !hasNationalStop(c, SAME_NAME_METERS, sameName = true) &&
                    (c.stop.modes.any { it in coachModes } || !hasNationalStop(c, COPY_METERS, sameName = false))
            }
        }
        .groupBy { c -> c.stationKey() ?: c.stop.id }
        .map { (key, members) -> station(key, members) }
}

/**
 * The station a national stop belongs to: its parent station, else the place of the German stop
 * register its id names. DELFI often sends no parent: Aachen's bus station is the platforms
 * `de:05334:1007:1:1`, `…:2:2`, `…:2:63` and `…:3:3` of place `de:05334:1007`, some named
 * "Aachen, Hbf" like the station (`de:05334:1008`), the others "Aachen, Hauptbahnhof (Bus)", and
 * the regional AVV feed has them once more.
 */
private fun Candidate.stationKey(): String? {
    if (source != StopSource.NATIONAL) return null
    place.parentId?.let { return it }
    return registerPlace(stop.id)?.let { "$REGISTER_KEY$it" }
}

private const val REGISTER_KEY = "place:"

// "de:05334:1007:1:1" → "de:05334:1007": country, municipality and place of the stop register (IFOPT).
private val registerPlacePattern = Regex("""^([a-z]{2}:\d+:\d+)(?::|$)""")

/** The place of the stop register named by [stopId] ("de-DELFI_de:05334:1007:1:1" → "de:05334:1007"), if any. */
internal fun registerPlace(stopId: String?): String? =
    stopId?.substringAfter('_')?.let { registerPlacePattern.find(it)?.groupValues?.get(1) }

/** One stop for the [members] of station [key] (or a stop by itself). */
private fun station(key: String, members: List<Candidate>): LocalStop {
    val points = members.map { it.stop.location }
    val place = key.removePrefix(REGISTER_KEY).takeIf { key.startsWith(REGISTER_KEY) }
    // The place itself if it is a stop of its own (the station "de:05334:1008"), else a parent station's id, else a platform's.
    val self = members.firstOrNull { it.stop.id == key || (place != null && it.stop.id.substringAfter('_') == place) }
    fun mostCommon(name: (Candidate) -> String) = members.groupingBy(name).eachCount().maxBy { it.value }.key
    val name = self?.stop?.name ?: mostCommon { it.stop.name }
    val id = self?.stop?.id ?: if (place == null) key else members.first { it.stop.name == name }.stop.id
    val center = self?.stop?.location ?: LatLon(points.map { it.lat }.average(), points.map { it.lon }.average())
    val stop = Stop(
        id = id,
        name = name,
        lat = center.lat,
        lon = center.lon,
        modes = members.flatMap { it.stop.modes }.toSortedSet(),
    )
    return LocalStop(
        stop = stop,
        source = members.first().source,
        points = points,
        rawName = self?.place?.name ?: mostCommon { it.place.name },
        isStation = key != members.first().stop.id || members.size > 1,
    )
}

/**
 * The national stop among [local] that [stop] (a search result from another feed) stands for:
 * within [RESOLVE_METERS], with a similar name; the same name first, then the one sharing the
 * most words, then the closest. Null when there is none (FlixBus's own stops are kept).
 */
fun nationalVersionOf(stop: Stop, local: List<LocalStop>): Stop? {
    val words = significantWords(stop.name)
    return local
        .asSequence()
        .filter { it.source == StopSource.NATIONAL }
        .map { it to it.distanceTo(stop.location) }
        .filter { (candidate, distance) ->
            distance <= RESOLVE_METERS && (candidate.stop.name == stop.name || similarStopNames(candidate.stop.name, stop.name))
        }
        .sortedWith(
            compareByDescending<Pair<LocalStop, Double>> { (candidate, _) -> significantWords(candidate.stop.name) == words }
                .thenByDescending { (candidate, _) -> (significantWords(candidate.stop.name) intersect words).size }
                .thenBy { (_, distance) -> distance },
        )
        .firstOrNull()
        ?.first?.stop
}

private val coachModes = setOf(TransportMode.COACH, TransportMode.BUS)
private val busModes = setOf(TransportMode.BUS, TransportMode.COACH, TransportMode.ON_DEMAND)

/**
 * The departures of [board] that leave from [stop] itself. The API lists the departures of
 * nearby stops it considers the same place with it: for operators' coach stops that can be the
 * other side of the station, and a bus station named like its station gets the trains. So,
 * of the departures farther than [OWN_STOP_METERS] from [stop]:
 * - those farther than [MAX_PLACE_METERS] are left out: the API grouped them with [stop] by mistake;
 * - those of another place of the German stop register are left out unless named like [stop]
 *   (see [sameStationNames]): the API can group a whole neighbourhood, and put Heidelberg Hbf's
 *   trains, trams and buses, 330–500 m away, on the board of the tram stop Heidelberg, Betriebshof
 *   (December 2026); the bus station of Aachen Hbf, a place of its own, stays on the station's board;
 * - coaches of an operator (see [StopSource.OPERATOR]) are left out (they are on the board of
 *   their own stop), and on an operator's stop, everything else is;
 * - on a stop that serves only buses (Aachen Hbf's bus station), everything but buses is.
 * Operators' trains stay: their platforms are part of the station.
 */
fun departuresOfStop(board: List<Departure>, stop: Stop): List<Departure> {
    val operatorStop = Countries.source(stop) == StopSource.OPERATOR
    val busStop = stop.modes.isNotEmpty() && stop.modes.all { it in busModes }
    val ownPlace = registerPlace(stop.id)
    return board.filter { departure ->
        val at = departure.stopLocation ?: return@filter true
        val distance = distanceMeters(stop.location, at)
        if (distance <= OWN_STOP_METERS) return@filter true
        if (distance > MAX_PLACE_METERS) return@filter false
        if (ownPlace != null) {
            val place = registerPlace(departure.stopId)
            if (place != null && place != ownPlace && !sameStationNames(stop.name, departure.stopName)) return@filter false
        }
        if (busStop && departure.line.mode !in busModes) return@filter false
        val fromOperator = Countries.source(departure.stopId, at.lat, at.lon) == StopSource.OPERATOR
        if (operatorStop) fromOperator else !(fromOperator && departure.line.mode in coachModes)
    }
}

/**
 * True when [a] and [b] may name one station: the same name, similar names ("Köln Hbf" and "Köln
 * Breslauer Platz/Hbf") or the same station word ("Aachen Hbf" and "Aachen, Hauptbahnhof (Bus)").
 */
internal fun sameStationNames(a: String, b: String): Boolean =
    a == b || similarStopNames(a, b) || shareStationWord(a, b)

/** Departures on boards compared to tell whether stops share their board (see [boardCovers]). */
internal const val MIN_COMPARED_DEPARTURES = 3

/**
 * True when [board] already holds the departures of [other], the board of another stop. The API
 * puts a stop's departures and those of stops it considers the same place on one board: every
 * stop of Aachen Hbf, the station and the bus station, gets the same board. Compared up to the
 * time both boards reach, by trip and time; at least [MIN_COMPARED_DEPARTURES] of [other]'s.
 */
fun boardCovers(board: List<Departure>, other: List<Departure>): Boolean {
    if (board.isEmpty()) return false
    val end = minOf(board.maxOf { it.scheduled }, other.maxOfOrNull { it.scheduled } ?: return false)
    val keys = board.mapTo(HashSet()) { it.tripId to it.scheduled }
    val compared = other.filter { !it.scheduled.isAfter(end) }
    if (compared.size < MIN_COMPARED_DEPARTURES) return false
    return compared.count { (it.tripId to it.scheduled) in keys } * 10 >= compared.size * 9
}
