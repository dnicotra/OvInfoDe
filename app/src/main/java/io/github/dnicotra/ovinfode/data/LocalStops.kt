package io.github.dnicotra.ovinfode.data

import io.github.dnicotra.ovinfode.country.Countries
import io.github.dnicotra.ovinfode.country.StopSource
import io.github.dnicotra.ovinfode.data.api.PlaceDto
import io.github.dnicotra.ovinfode.data.model.Departure
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.TransportMode
import io.github.dnicotra.ovinfode.util.distanceMeters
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

/** How far from a search result its national version can lie (the API may show a station by a member 150 m away). */
internal const val RESOLVE_METERS = 300

/** A stop to list, with where its platforms are. */
data class LocalStop(val stop: Stop, val source: StopSource, val points: List<LatLon>) {
    /** Distance from [at] to the closest platform. */
    fun distanceTo(at: LatLon): Double = points.minOf { distanceMeters(at, it) }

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
        .groupBy { c -> c.place.parentId?.takeIf { c.source == StopSource.NATIONAL } ?: c.stop.id }
        .map { (id, members) -> station(id, members) }
}

/** One stop for the [members] of station [id] (or a stop by itself). */
private fun station(id: String, members: List<Candidate>): LocalStop {
    val points = members.map { it.stop.location }
    val self = members.firstOrNull { it.stop.id == id }
    val name = self?.stop?.name ?: members.groupingBy { it.stop.name }.eachCount().maxBy { it.value }.key
    val center = self?.stop?.location ?: LatLon(points.map { it.lat }.average(), points.map { it.lon }.average())
    val stop = Stop(
        id = id,
        name = name,
        lat = center.lat,
        lon = center.lon,
        modes = members.flatMap { it.stop.modes }.toSortedSet(),
    )
    return LocalStop(stop, members.first().source, points)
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

/**
 * The departures of [board] that leave from [stop] itself. The API lists the departures of
 * nearby stops it considers the same place with it; for operators' coach stops that can be the
 * other side of the station. So coaches of an operator (see [StopSource.OPERATOR]) farther
 * than [OWN_STOP_METERS] from a stop are left out (they are on the board of their own stop),
 * and on an operator's stop, everything else that far away is. Operators' trains stay: their
 * platforms are part of the station.
 */
fun departuresOfStop(board: List<Departure>, stop: Stop): List<Departure> {
    val operatorStop = Countries.source(stop) == StopSource.OPERATOR
    return board.filter { departure ->
        val at = departure.stopLocation ?: return@filter true
        if (distanceMeters(stop.location, at) <= OWN_STOP_METERS) return@filter true
        val fromOperator = Countries.source(departure.stopId, at.lat, at.lon) == StopSource.OPERATOR
        if (operatorStop) fromOperator else !(fromOperator && departure.line.mode in coachModes)
    }
}
