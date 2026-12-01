package io.github.dnicotra.ovinfode.ui.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.dnicotra.ovinfode.AppContainer
import io.github.dnicotra.ovinfode.data.TransitRepository
import io.github.dnicotra.ovinfode.data.model.ErrorKind
import io.github.dnicotra.ovinfode.data.model.Trip
import io.github.dnicotra.ovinfode.data.realtime.VehicleFix
import io.github.dnicotra.ovinfode.data.realtime.VehicleTracker
import io.github.dnicotra.ovinfode.data.safeCall
import io.github.dnicotra.ovinfode.data.toErrorKind
import io.github.dnicotra.ovinfode.util.indexOfStop
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

data class TripMapUiState(
    val loading: Boolean = true,
    val error: ErrorKind? = null,
    /** The trip with its shape. */
    val trip: Trip? = null,
    /** Index of the stop the user came from, -1 if unknown. */
    val highlightIndex: Int = -1,
    /** The operator publishes GPS positions of its vehicles. */
    val gpsCovered: Boolean = false,
    /** The vehicle's last GPS position, if the operator sent one. */
    val fix: VehicleFix? = null,
)

/** The trip on a map: its route, its stops and where the vehicle is (see [io.github.dnicotra.ovinfode.util.mapVehicle]). */
class TripMapViewModel(
    container: AppContainer,
    private val tripId: String,
    private val fromStopId: String?,
    private val fromStopName: String?,
) : ViewModel() {
    private val repository: TransitRepository = container.repository
    private val vehicles: VehicleTracker = container.vehicles
    private val _state = MutableStateFlow(TripMapUiState(gpsCovered = vehicles.covers(tripId)))
    val state: StateFlow<TripMapUiState> = _state.asStateFlow()

    private var refreshJob: Job? = null
    private var lastTripLoad: Instant? = null

    init {
        viewModelScope.launch { loadTrip() }
    }

    fun retry() {
        viewModelScope.launch { loadTrip() }
    }

    private suspend fun loadTrip() {
        if (_state.value.trip == null) _state.update { it.copy(loading = true, error = null) }
        safeCall { repository.trip(tripId, fromStopId, withShape = true) }
            .onSuccess { trip ->
                lastTripLoad = Instant.now()
                _state.update {
                    it.copy(
                        loading = false,
                        error = null,
                        trip = trip,
                        highlightIndex = indexOfStop(trip.stops, fromStopId, fromStopName),
                        gpsCovered = vehicles.covers(tripId, trip.line.mode),
                    )
                }
                loadPosition()
            }
            .onFailure { e -> _state.update { if (it.trip == null) it.copy(loading = false, error = e.toErrorKind()) else it } }
    }

    /** The GPS position, while the trip may be on its way (a feed is not worth loading for a trip of tomorrow). */
    private suspend fun loadPosition() {
        val trip = _state.value.trip ?: return
        if (!_state.value.gpsCovered || !mayBeRunning(trip, Instant.now())) return
        safeCall { vehicles.position(tripId) }.onSuccess { fix -> _state.update { it.copy(fix = fix) } }
    }

    fun onResume() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            while (isActive) {
                val last = lastTripLoad
                if (last != null && Duration.between(last, Instant.now()).seconds >= TRIP_REFRESH_SECONDS) loadTrip() else loadPosition()
                delay(POSITION_REFRESH_SECONDS * 1000)
            }
        }
    }

    fun onPause() {
        refreshJob?.cancel()
        refreshJob = null
    }

    private companion object {
        const val TRIP_REFRESH_SECONDS = 30L
        const val POSITION_REFRESH_SECONDS = 20L
        val MARGIN: Duration = Duration.ofMinutes(15)

        fun mayBeRunning(trip: Trip, now: Instant): Boolean {
            val start = trip.stops.firstNotNullOfOrNull { it.effectiveDeparture } ?: return true
            val end = trip.stops.lastOrNull()?.effectiveArrival ?: return true
            return now.isAfter(start - MARGIN) && now.isBefore(end + MARGIN)
        }
    }
}
