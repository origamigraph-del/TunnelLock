package app.tunnellock.core.geo

import java.util.Random
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * The small wandering of a phone that lies still: a real receiver never reports the same point and
 * the same accuracy twice. The position drifts a few metres around the chosen point and always
 * comes back to it; the accuracy changes slowly. One instance per location provider.
 */
class NaturalFix(
    private val random: Random,
    /** How far it typically strays, in metres. */
    private val spreadM: Double,
    private val accuracyM: ClosedFloatingPointRange<Double>,
) {
    data class Fix(val latitude: Double, val longitude: Double, val accuracyM: Float, val satellites: Int)

    private var east = random.nextGaussian() * spreadM / 2
    private var north = random.nextGaussian() * spreadM / 2

    /** Below zero good reception, above it bad. */
    private var reception = random.nextGaussian() * 0.6

    /** The next fix, a second after the last. */
    fun next(at: Coordinates): Fix {
        east = drift(east, spreadM)
        north = drift(north, spreadM)
        val limit = spreadM * MAX_SPREADS
        val far = hypot(east, north)
        if (far > limit) {
            east *= limit / far
            north *= limit / far
        }
        reception = drift(reception, 0.6)
        // From 0 to 1 without ever sticking to either end.
        val worse = (tanh(reception) + 1) / 2
        val metresPerLon = METRES_PER_DEGREE * cos(Math.toRadians(at.latitude)).coerceAtLeast(0.01)
        val longitude = at.longitude + east / metresPerLon
        return Fix(
            latitude = (at.latitude + north / METRES_PER_DEGREE).coerceIn(-90.0, 90.0),
            longitude = if (longitude > 180) longitude - 360 else if (longitude < -180) longitude + 360 else longitude,
            accuracyM = (accuracyM.start + worse * (accuracyM.endInclusive - accuracyM.start)).toFloat(),
            satellites = (22 - worse * 12).toInt(),
        )
    }

    /** One step that forgets the past within about [MEMORY_S] seconds and stays around zero. */
    private fun drift(value: Double, spread: Double): Double {
        val keep = exp(-1.0 / MEMORY_S)
        return value * keep + random.nextGaussian() * spread * sqrt(1 - keep * keep)
    }

    companion object {
        private const val METRES_PER_DEGREE = 111_200.0
        private const val MEMORY_S = 60.0
        private const val MAX_SPREADS = 3.0

        /** GPS: a few metres around the point. */
        fun gps(random: Random) = NaturalFix(random, 1.6, 3.5..9.0)

        /** Wi-Fi and cell towers: rougher. */
        fun network(random: Random) = NaturalFix(random, 5.0, 14.0..32.0)
    }
}
