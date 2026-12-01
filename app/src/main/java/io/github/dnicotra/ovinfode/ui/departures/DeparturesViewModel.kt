package io.github.dnicotra.ovinfode.ui.departures

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dnicotra.ovinfode.AppContainer
import io.github.dnicotra.ovinfode.country.country
import io.github.dnicotra.ovinfode.data.DepartureViewMode
import io.github.dnicotra.ovinfode.data.model.Alert
import io.github.dnicotra.ovinfode.data.model.Departure
import io.github.dnicotra.ovinfode.data.model.ErrorKind
import io.github.dnicotra.ovinfode.data.model.LatLon
import io.github.dnicotra.ovinfode.data.model.NearbyStop
import io.github.dnicotra.ovinfode.data.model.Stop
import io.github.dnicotra.ovinfode.data.model.TransportMode
import io.github.dnicotra.ovinfode.data.mergeSameTrains
import io.github.dnicotra.ovinfode.data.safeCall
import io.github.dnicotra.ovinfode.data.toErrorKind
import io.github.dnicotra.ovinfode.util.JUST_LEFT_WINDOW
import io.github.dnicotra.ovinfode.util.onBoard
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

data class DeparturesUiState(
    val stop: Stop,
    /** First load, nothing to show yet. */
    val loading: Boolean = true,
    /** User pulled to refresh. */
    val refreshing: Boolean = false,
    /** Error of the first load (no data to show). */
    val error: ErrorKind? = null,
    /** A background refresh failed; [departures] are from [lastUpdated]. */
    val refreshFailed: Boolean = false,
    val departures: List<Departure> = emptyList(),
    val alerts: List<Alert> = emptyList(),
    val nextPageCursor: String? = null,
    val loadingMore: Boolean = false,
    /** The departures before the first one loaded; null at the start of the timetable. */
    val previousPageCursor: String? = null,
    val loadingEarlier: Boolean = false,
    /** The user asked for earlier departures: show every departure loaded, not just those that left a moment ago. */
    val showEarlier: Boolean = false,
    val filter: TransportMode? = null,
    val lastUpdated: Instant? = null,
    /** Other stops of the same place (see [io.github.dnicotra.ovinfode.data.TransitRepository.similarStops]). */
    val similarStops: List<NearbyStop> = emptyList(),
) {
    val availableModes: List<TransportMode> get() = departures.map { it.line.mode }.distinct().sorted()
    val visibleDepartures: List<Departure>
        get() = if (filter == null) departures else departures.filter { it.line.mode == filter }

    /** The rows of the board by time: what has not left, after what left a moment ago (see [onBoard]). */
    fun boardDepartures(now: Instant): List<Departure> = visibleDepartures.onBoard(now, showEarlier)

    /** Say that times are from the timetable where the country has no real-time data at all (Luxembourg). */
    val timetableOnly: Boolean
        get() = departures.isNotEmpty() && departures.none { it.isRealtime } && !stop.country().hasRealtimeData
}

/**
 * Stops opened from a trip come without their transport modes: take them from the departures,
 * so a favourite saved from here still shows its mode icons.
 */
internal fun Stop.withModesFrom(departures: List<Departure>): Stop =
    if (modes.isEmpty() && departures.isNotEmpty()) copy(modes = departures.map { it.line.mode }.toSortedSet()) else this

private fun Departure.key() = Triple(tripId, line.name, scheduled)

/**
 * [fresh] departures from [from] on, after the [old] ones from before [from] that [fresh] lacks:
 * a refresh keeps the earlier departures that the user loaded. Old ones in [fresh] take its newer times.
 */
internal fun withEarlierKept(old: List<Departure>, fresh: List<Departure>, from: Instant): List<Departure> {
    val freshKeys = fresh.mapTo(HashSet()) { it.key() }
    return old.filter { it.time.isBefore(from) && it.key() !in freshKeys } + fresh
}

/** [departures] once each, with trains that two feeds both list merged (a train can straddle two pages). */
internal fun joinPages(departures: List<Departure>, at: LatLon): List<Departure> =
    mergeSameTrains(departures.distinctBy { it.key() }, at)

class DeparturesViewModel(
    private val container: AppContainer,
    stop: Stop,
) : ViewModel() {
    private val repository = container.repository
    private val _state = MutableStateFlow(DeparturesUiState(stop = stop))
    val state: StateFlow<DeparturesUiState> = _state.asStateFlow()

    val isFavorite: StateFlow<Boolean> = container.prefs.isFavorite(stop.id)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val viewMode: StateFlow<DepartureViewMode> = container.prefs.viewMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, DepartureViewMode.BY_TIME)

    private var loadJob: Job? = null
    private var autoRefreshJob: Job? = null

    init {
        load(userInitiated = false)
        viewModelScope.launch {
            safeCall { repository.similarStops(stop) }.onSuccess { similar -> _state.update { it.copy(similarStops = similar) } }
        }
    }

    fun refresh() = load(userInitiated = true)

    private fun load(userInitiated: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val current = _state.value
            if (userInitiated && current.departures.isNotEmpty()) _state.update { it.copy(refreshing = true) }
            if (current.departures.isEmpty()) _state.update { it.copy(loading = true, error = null) }
            // From a few minutes ago, so departures that just left stay on the board.
            val from = Instant.now().minus(JUST_LEFT_WINDOW)
            // Keep the list about as long as it is, so "later departures" are not lost on refresh.
            val count = maxOf(FIRST_PAGE_SIZE, current.departures.count { !it.time.isBefore(from) })
            safeCall { repository.departures(current.stop, count, from = from) }
                .onSuccess { result ->
                    _state.update {
                        it.copy(
                            stop = it.stop.withModesFrom(result.departures),
                            loading = false,
                            refreshing = false,
                            error = null,
                            refreshFailed = false,
                            departures = if (it.showEarlier) {
                                joinPages(withEarlierKept(it.departures, result.departures, from), it.stop.location)
                            } else {
                                result.departures
                            },
                            alerts = result.alerts,
                            nextPageCursor = result.nextPageCursor,
                            // Earlier departures loaded by the user stay; their cursor points before them.
                            previousPageCursor = if (it.showEarlier) it.previousPageCursor else result.previousPageCursor,
                            lastUpdated = Instant.now(),
                            filter = it.filter?.takeIf { f -> result.departures.any { d -> d.line.mode == f } },
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        if (it.departures.isEmpty()) {
                            it.copy(loading = false, refreshing = false, error = e.toErrorKind())
                        } else {
                            it.copy(loading = false, refreshing = false, refreshFailed = true)
                        }
                    }
                }
        }
    }

    fun loadMore() {
        val cursor = _state.value.nextPageCursor ?: return
        if (_state.value.loadingMore) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            safeCall { repository.departures(_state.value.stop, PAGE_SIZE, cursor) }
                .onSuccess { result ->
                    _state.update {
                        it.copy(
                            loadingMore = false,
                            departures = joinPages(it.departures + result.departures, it.stop.location),
                            nextPageCursor = result.nextPageCursor,
                        )
                    }
                }
                .onFailure { _state.update { it.copy(loadingMore = false) } }
        }
    }

    /** Shows every departure loaded, and the page of departures before them. */
    fun loadEarlier() {
        val cursor = _state.value.previousPageCursor ?: return
        if (_state.value.loadingEarlier) return
        viewModelScope.launch {
            _state.update { it.copy(loadingEarlier = true, showEarlier = true) }
            safeCall { repository.departures(_state.value.stop, PAGE_SIZE, cursor) }
                .onSuccess { result ->
                    _state.update {
                        it.copy(
                            loadingEarlier = false,
                            departures = joinPages(result.departures + it.departures, it.stop.location),
                            // An empty page: the timetable starts here.
                            previousPageCursor = if (result.departures.isEmpty()) null else result.previousPageCursor,
                        )
                    }
                }
                .onFailure { _state.update { it.copy(loadingEarlier = false) } }
        }
    }

    fun setFilter(mode: TransportMode?) = _state.update { it.copy(filter = mode) }

    fun setViewMode(mode: DepartureViewMode) {
        viewModelScope.launch { container.prefs.setViewMode(mode) }
    }

    fun toggleFavorite() {
        viewModelScope.launch { container.prefs.toggleFavorite(_state.value.stop) }
    }

    /** Called while the screen is visible: refresh now if stale, then every 30 s. */
    fun onResume() {
        val last = _state.value.lastUpdated
        if (last != null && Duration.between(last, Instant.now()).seconds >= AUTO_REFRESH_SECONDS - 5) load(userInitiated = false)
        autoRefreshJob?.cancel()
        autoRefreshJob = viewModelScope.launch {
            while (isActive) {
                delay(AUTO_REFRESH_SECONDS * 1000)
                load(userInitiated = false)
            }
        }
    }

    fun onPause() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
    }

    private companion object {
        const val PAGE_SIZE = 30
        /** The first page also holds the departures that just left. */
        const val FIRST_PAGE_SIZE = PAGE_SIZE + 10
        const val AUTO_REFRESH_SECONDS = 30L
    }
}
