package io.github.dnicotra.ovinfode.data.realtime

import io.github.dnicotra.ovinfode.data.api.ApiException
import io.github.dnicotra.ovinfode.data.model.TransportMode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * GPS positions of vehicles, from the operators' public GTFS-Realtime feeds (see [VEHICLE_FEEDS]):
 * Transitous has none. A feed holds every vehicle of a network (the Dutch one 180 KB), so it is
 * loaded at most every [MIN_INTERVAL_MILLIS], and again only if it changed (ETag).
 */
class VehicleTracker(
    userAgent: String,
    client: OkHttpClient = OkHttpClient(),
    private val feeds: Map<String, String> = VEHICLE_FEEDS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val http: OkHttpClient = client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .apply {
            interceptors().add(0) { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build()) }
        }
        .build()

    private class LoadedFeed(val loaded: Long, val etag: String?, val lastModified: String?, val byTrip: Map<String, List<VehicleFix>>)

    private val loaded = ConcurrentHashMap<String, LoadedFeed>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /**
     * True when the operator of trip [tripId] (a Transitous trip id) publishes vehicle positions,
     * for vehicles of [mode] if known.
     */
    fun covers(tripId: String, mode: TransportMode? = null): Boolean {
        val feed = parseTripId(tripId)?.feed ?: return false
        if (mode in TRAINS && feed in FEEDS_WITHOUT_TRAINS) return false
        return feed in feeds
    }

    /** Where the vehicle of trip [tripId] (a Transitous trip id) is, if its operator says. */
    suspend fun position(tripId: String): VehicleFix? {
        val trip = parseTripId(tripId) ?: return null
        val url = feeds[trip.feed] ?: return null
        val vehicles = load(url).byTrip[trip.gtfsTripId].orEmpty()
        // The same trip id runs on other days too.
        return vehicles.firstOrNull { it.startDate == trip.date } ?: vehicles.firstOrNull { it.startDate == null }
    }

    private suspend fun load(url: String): LoadedFeed = locks.getOrPut(url) { Mutex() }.withLock {
        val previous = loaded[url]
        if (previous != null && clock() - previous.loaded < MIN_INTERVAL_MILLIS) return previous
        val request = Request.Builder().url(url).apply {
            previous?.etag?.let { header("If-None-Match", it) }
            previous?.lastModified?.let { header("If-Modified-Since", it) }
        }.build()
        val feed = http.newCall(request).await { response ->
            when {
                response.code == 304 && previous != null -> LoadedFeed(clock(), previous.etag, previous.lastModified, previous.byTrip)
                response.isSuccessful -> {
                    val fixes = GtfsRealtime.vehiclePositions(response.body.bytes())
                    LoadedFeed(clock(), response.header("ETag"), response.header("Last-Modified"), fixes.groupBy { it.tripId })
                }
                else -> throw ApiException(response.code, "vehicle positions: HTTP ${response.code}")
            }
        }
        loaded[url] = feed
        feed
    }

    /** A Transitous trip id: "20261201_10:01_nl-OpenOV_397435579" is trip 397435579 of feed nl-OpenOV on 2026-12-01. */
    internal data class TripRef(val date: String, val feed: String, val gtfsTripId: String)

    internal companion object {
        const val MIN_INTERVAL_MILLIS = 20_000L

        /** Feeds whose timetable has trains but whose positions are of buses, trams and metros only: OpenOV's (no NS train on 2026-12-01). */
        private val FEEDS_WITHOUT_TRAINS = setOf("nl-OpenOV")
        private val TRAINS = setOf(TransportMode.LONG_DISTANCE, TransportMode.REGIONAL, TransportMode.SUBURBAN)

        private val tripIdPattern = Regex("""^(\d{8})_\d{1,2}:\d{2}_([^_]+)_(.+)$""")

        fun parseTripId(tripId: String): TripRef? =
            tripIdPattern.find(tripId)?.destructured?.let { (date, feed, id) -> TripRef(date, feed, id) }
    }
}

/** Runs the call and hands the response to [read] off the main thread. */
private suspend fun <T> Call.await(read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)

        override fun onResponse(call: Call, response: Response) {
            try {
                cont.resume(response.use(read))
            } catch (e: Exception) {
                cont.resumeWithException(e)
            }
        }
    })
}
