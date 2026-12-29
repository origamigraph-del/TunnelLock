package app.tunnellock.core.geo

import kotlin.math.cos
import kotlin.math.hypot

/**
 * Which country a point is in, from outlines inside the app (Natural Earth, public domain; made by
 * core/tools/countries.py). Nothing is asked over the network: the chosen place stays on the phone.
 */
object Countries {
    /** The outlines are simplified: this close to a border, the country behind it may be the right one. */
    private const val NEAR_KM = 15.0
    private const val KM_PER_DEGREE = 111.2

    private val outlines: ByteArray by lazy {
        Countries::class.java.getResourceAsStream("/app/tunnellock/core/geo/countries.bin")?.use { it.readBytes() } ?: ByteArray(0)
    }

    /** ISO codes, the most likely first: the country around [at], then those within a few kilometres. Empty at sea. */
    fun at(at: Coordinates): List<String> {
        val data = outlines
        val kmPerLon = KM_PER_DEGREE * cos(Math.toRadians(at.latitude))
        var i = 0
        fun varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val b = data[i++].toInt()
                value = value or ((b and 127) shl shift)
                if (b >= 0) return value
                shift += 7
            }
        }
        fun signed(): Int = varint().let { (it ushr 1) xor -(it and 1) }

        val inside = mutableMapOf<String, Boolean>()
        val distance = mutableMapOf<String, Double>()
        while (i < data.size) {
            val code = "${data[i++].toInt().toChar()}${data[i++].toInt().toChar()}"
            var x = 0
            var y = 0
            // The last point seen, relative to the place, in degrees.
            var px = 0.0
            var py = 0.0
            repeat(varint()) { n ->
                x += signed()
                y += signed()
                val cx = x / 100.0 - at.longitude
                val cy = y / 100.0 - at.latitude
                if (n > 0) {
                    // Even-odd over all of a country's rings, so a lake or an enclave is outside.
                    if ((py > 0) != (cy > 0) && px + (cx - px) * -py / (cy - py) > 0) inside[code] = !(inside[code] ?: false)
                    val km = toSegment(px * kmPerLon, py * KM_PER_DEGREE, cx * kmPerLon, cy * KM_PER_DEGREE)
                    if (km < (distance[code] ?: NEAR_KM)) distance[code] = km
                }
                px = cx
                py = cy
            }
        }
        return (inside.filterValues { it }.keys + distance.entries.sortedBy { it.value }.map { it.key }).distinct()
    }

    /** Distance from the origin to the line between two points. */
    private fun toSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val length = dx * dx + dy * dy
        val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy)
    }
}

/**
 * The three things an app can compare to see that a location does not add up: the place, the
 * country its traffic comes out in, and the phone's time zone. Each is null when it is not known.
 */
data class LocationMatch(
    /** From [Countries.at]; null when the apps get no location, empty when the place is in no country. */
    val place: List<String>?,
    /** Country codes. */
    val server: String?,
    val timeZone: String?,
) {
    val placeAndServer: Boolean? get() = if (place.isNullOrEmpty() || server == null) null else server in place
    val placeAndTimeZone: Boolean? get() = if (place.isNullOrEmpty() || timeZone == null) null else timeZone in place
    val serverAndTimeZone: Boolean? get() = if (server == null || timeZone == null) null else server == timeZone

    /** False when anything known disagrees, null when there was nothing to compare. */
    val agrees: Boolean?
        get() = listOfNotNull(placeAndServer, placeAndTimeZone, serverAndTimeZone).takeIf { it.isNotEmpty() }?.all { it }

    companion object {
        /** The country in Cloudflare's /cdn-cgi/trace answer ("loc=DE"); null when it does not know one. */
        fun countryFromTrace(body: String): String? =
            body.lineSequence().firstOrNull { it.startsWith("loc=") }?.substring(4)?.trim()
                ?.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } && code != "XX" }
    }
}
