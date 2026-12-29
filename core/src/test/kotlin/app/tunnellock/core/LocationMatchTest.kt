package app.tunnellock.core

import app.tunnellock.core.geo.Coordinates
import app.tunnellock.core.geo.Countries
import app.tunnellock.core.geo.LocationMatch
import app.tunnellock.core.geo.NaturalFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos

class LocationMatchTest {
    private fun country(lat: Double, lon: Double) = Countries.at(Coordinates(lat, lon)).firstOrNull()

    @Test
    fun `cities are in their countries`() {
        val cities = mapOf(
            (35.6892 to 51.389) to "IR", (41.0082 to 28.9784) to "TR", (52.52 to 13.405) to "DE", (48.8566 to 2.3522) to "FR",
            (59.9139 to 10.7522) to "NO", (40.7128 to -74.006) to "US", (-33.8688 to 151.2093) to "AU", (35.6762 to 139.6503) to "JP",
            (25.2048 to 55.2708) to "AE", (1.3521 to 103.8198) to "SG", (51.5074 to -0.1278) to "GB", (-23.55 to -46.63) to "BR",
            (52.3676 to 4.9041) to "NL", (60.1699 to 24.9384) to "FI", (55.7558 to 37.6173) to "RU", (22.3193 to 114.1694) to "HK",
            (25.033 to 121.5654) to "TW", (-18.1416 to 178.4419) to "FJ", (64.1466 to -21.9426) to "IS",
        )
        cities.forEach { (at, code) -> assertEquals("$at", code, country(at.first, at.second)) }
    }

    @Test
    fun `an enclave belongs to itself`() {
        assertEquals("LS", country(-29.6, 28.2))
        assertFalse("ZA" in Countries.at(Coordinates(-29.6, 28.2)))
        assertEquals("VA", Countries.at(Coordinates(41.9029, 12.4534)).first { it == "VA" })
    }

    @Test
    fun `near a border both countries fit, far from it only one`() {
        // Basel lies where three countries meet.
        val basel = Countries.at(Coordinates(47.5596, 7.5886))
        assertTrue("$basel", basel.containsAll(listOf("CH", "DE", "FR")))
        assertEquals(listOf("IR"), Countries.at(Coordinates(32.6546, 51.668)))
    }

    @Test
    fun `the open sea is in no country`() {
        assertEquals(emptyList<String>(), Countries.at(Coordinates(30.0, -40.0)))
        assertEquals(emptyList<String>(), Countries.at(Coordinates(0.0, 0.0)))
    }

    @Test
    fun `what disagrees is found`() {
        val good = LocationMatch(listOf("DE"), "DE", "DE")
        assertEquals(true, good.agrees)
        val otherZone = LocationMatch(listOf("DE"), "DE", "IR")
        assertEquals(true, otherZone.placeAndServer)
        assertEquals(false, otherZone.placeAndTimeZone)
        assertEquals(false, otherZone.agrees)
        // On a border either side will do.
        assertEquals(true, LocationMatch(listOf("CH", "DE", "FR"), "DE", "FR").placeAndServer)
    }

    @Test
    fun `what is not known is not a mismatch`() {
        assertNull(LocationMatch(null, "DE", null).agrees)
        assertNull(LocationMatch(emptyList(), "DE", null).agrees)
        assertNull(LocationMatch(emptyList(), "DE", "DE").placeAndServer)
        assertEquals(true, LocationMatch(null, "DE", "DE").agrees)
    }

    @Test
    fun `the exit country is read from the trace`() {
        assertEquals("DE", LocationMatch.countryFromTrace("fl=1\nip=203.0.113.9\nloc=DE\ntls=off\n"))
        assertEquals("DE", LocationMatch.countryFromTrace("ip=203.0.113.9\r\nloc=DE\r\n"))
        assertNull(LocationMatch.countryFromTrace("loc=XX"))
        assertNull(LocationMatch.countryFromTrace("loc=T1"))
        assertNull(LocationMatch.countryFromTrace("<html>blocked</html>"))
    }

    @Test
    fun `a natural fix moves a little and never far`() {
        val at = Coordinates(35.6892, 51.389)
        listOf(NaturalFix.gps(Random(7)) to 5.0, NaturalFix.network(Random(7)) to 15.1).forEach { (fixes, limitM) ->
            val seen = List(20_000) { fixes.next(at) }
            assertTrue("never the same twice in a row", seen.zipWithNext().all { (a, b) -> a.latitude != b.latitude && a.accuracyM != b.accuracyM })
            val north = seen.map { (it.latitude - at.latitude) * 111_200 }
            val east = seen.map { (it.longitude - at.longitude) * 111_200 * cos(Math.toRadians(at.latitude)) }
            assertTrue(north.zip(east).all { (n, e) -> n * n + e * e <= limitM * limitM })
            // It stays around the chosen point.
            assertTrue("${north.average()}", abs(north.average()) < limitM / 10)
            // No jumps: a still phone does not leap.
            assertTrue(north.zipWithNext().all { (a, b) -> abs(a - b) < limitM / 3 })
            assertTrue(seen.all { it.satellites in 10..22 })
        }
    }

    @Test
    fun `a natural fix stays valid at the edge of the map`() {
        listOf(Coordinates(90.0, 0.0), Coordinates(-90.0, 180.0), Coordinates(0.0, -180.0)).forEach { at ->
            val fixes = NaturalFix.network(Random(1))
            repeat(500) {
                val fix = fixes.next(at)
                assertTrue(fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0)
            }
        }
    }
}
