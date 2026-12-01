package io.github.dnicotra.ovinfode.ui.departures

import io.github.dnicotra.ovinfode.Fixtures
import io.github.dnicotra.ovinfode.data.model.Stop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarlierDeparturesTest {
    private val termini = Stop("it-trenitalia_08409:station", "Roma Termini", 41.9005, 12.502)
    private val departures = Fixtures.romaTermini.departures.sortedBy { it.time }

    /** The first departure from the 15th on that leaves after the one before it: boards are split there. */
    private val split = (15 until departures.size).first { departures[it].time.isAfter(departures[it - 1].time) }

    @Test
    fun `a refresh keeps the earlier departures the user loaded and takes the newer times`() {
        val from = departures[split].time
        val earlier = departures.take(split)
        val old = departures.take(split + 10)
        // The refreshed board: from [from] on, with one of the old departures now late.
        val late = departures[split + 5].let { it.copy(estimated = it.time.plusSeconds(240)) }
        val fresh = departures.drop(split).map { if (it.tripId == late.tripId && it.scheduled == late.scheduled) late else it }

        val board = withEarlierKept(old, fresh, from)

        assertEquals(earlier + fresh, board)
        assertTrue(late in board)
    }

    @Test
    fun `a departure that moved to after the refresh is kept once, with its new time`() {
        val from = departures[split].time
        // Left before [from] by the old board, still to come by the new one.
        val moved = departures[split - 1].let { it.copy(estimated = from.plusSeconds(60)) }
        val board = withEarlierKept(departures.take(split), listOf(moved) + departures.drop(split), from)

        assertEquals(1, board.count { it.tripId == moved.tripId && it.scheduled == moved.scheduled })
        assertTrue(moved in board)
    }

    @Test
    fun `pages join without departures twice`() {
        val joined = joinPages(departures.take(split + 5) + departures.drop(split), termini.location)
        assertEquals(departures.size, joined.size)
    }

    @Test
    fun `earlier departures show only once asked for`() {
        val now = departures[split].time.plusSeconds(31)
        val state = DeparturesUiState(termini, loading = false, departures = departures)
        assertFalse(state.boardDepartures(now).containsAll(departures.take(10)))
        assertEquals(departures, state.copy(showEarlier = true).boardDepartures(now))
    }
}
