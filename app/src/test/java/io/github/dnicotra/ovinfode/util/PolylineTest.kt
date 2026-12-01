package io.github.dnicotra.ovinfode.util

import io.github.dnicotra.ovinfode.data.model.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolylineTest {
    @Test
    fun `decodes Google's example with precision 5`() {
        val points = decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@", precision = 5)
        assertEquals(listOf(LatLon(38.5, -120.2), LatLon(40.7, -120.95), LatLon(43.252, -126.453)), points)
    }

    @Test
    fun `precision 6 and broken input`() {
        // The same points at precision 6 come out ten times smaller at precision 5's scale.
        val six = decodePolyline("_p~iF~ps|U", precision = 6)
        assertEquals(3.85, six.single().lat, 1e-9)
        assertEquals(-12.02, six.single().lon, 1e-9)
        assertTrue(decodePolyline("").isEmpty())
        // A cut-off point is dropped, the ones before stay.
        assertEquals(1, decodePolyline("_p~iF~ps|U_ulL", precision = 5).size)
    }
}
