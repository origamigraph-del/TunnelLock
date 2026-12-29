package app.tunnellock.vpn

import android.app.AppOpsManager
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import app.tunnellock.core.geo.Coordinates
import app.tunnellock.core.geo.NaturalFix
import app.tunnellock.data.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom
import kotlin.concurrent.thread

/** Whether the fake location is running, so the screen can explain what to do. */
enum class MockStatus {
    /** Turned off. */
    OFF,

    /** A location is being fed to the apps. */
    ACTIVE,

    /**
     * Turned on, but Android does not let TunnelLock mock the location yet: the user
     * must pick it as the mock-location app in Developer Options.
     */
    NEEDS_DEVELOPER_OPTION,
}

object MockLocationState {
    val status = MutableStateFlow(MockStatus.OFF)
}

/**
 * An optional fake GPS location for the whole secure space: while on, the chosen
 * coordinates are fed to Android's location providers so the protected apps read
 * that place instead of the real one. Android allows one mock-location app for the
 * whole device, chosen by the user in Developer Options, so this is one location for
 * every protected app, not a separate one per app.
 *
 * This is about the device's GPS/location, which is separate from the exit IP: where
 * an app's traffic leaves is set by its server (see per-app servers).
 */
class MockLocation(private val context: Context) {

    companion object {
        private const val TAG = "Location"
        private const val UPDATE_MS = 1_000L

        /**
         * Android keeps a mock provider after the app that added it dies (force stop, crash, update),
         * and nothing but that app or a reboot removes it: the phone would stay at the fake place
         * although the setting is off. Called when a process starts with the fake location off.
         */
        fun removeLeftovers(context: Context) {
            val ops = context.getSystemService(AppOpsManager::class.java)
            @Suppress("DEPRECATION")
            val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), context.packageName)
            // Only the app picked in Developer Options may touch the mocks.
            if (mode == AppOpsManager.MODE_ALLOWED) MockLocation(context).stop()
        }
    }

    private val manager = context.getSystemService(LocationManager::class.java)

    /**
     * The providers an app can read, mocked the way a working spoofer does it. "fused" matters
     * most: on Android 12+ it is what getLastLocation and Play Services return, so without it the
     * real position leaks even while GPS is faked. The PASSIVE provider is deliberately NOT mocked:
     * mocking it throws before Android 12 and, from 12 on, replacing it breaks passive delivery for
     * the whole device -- and it is unnecessary, because passive listeners receive the fixes from
     * the other mocked providers automatically. Each provider is handled on its own so one it will
     * not accept does not stop the rest.
     */
    private val providers: List<String> = buildList {
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
    }
    private val lock = Any()
    private var target: Coordinates? = null
    private var natural = false

    /** The wandering of each provider while [natural] is on. */
    private val wander = mutableMapOf<String, NaturalFix>()
    private var worker: Thread? = null
    private val added = mutableSetOf<String>()

    val status: StateFlow<MockStatus> get() = MockLocationState.status

    /**
     * Feeds [coordinates], starting if needed; or stops when it is null. With [natural] the
     * location wanders a few metres, as a real receiver's does.
     */
    fun apply(coordinates: Coordinates?, natural: Boolean = false) {
        synchronized(lock) {
            target = coordinates
            this.natural = natural
            if (coordinates == null) {
                stopLocked()
            } else if (worker == null) {
                worker = thread(name = "mock-location", isDaemon = true) { loop() }
            }
        }
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        target = null
        worker = null // the loop sees target == null and exits
        // All of them, not only those added by this process: an earlier one may have died with its mocks in place.
        providers.forEach { provider -> runCatching { manager.removeTestProvider(provider) } }
        added.clear()
        MockLocationState.status.value = MockStatus.OFF
    }

    private fun loop() {
        var reported = false
        while (true) {
            // Under the lock, so that turning it off cannot be followed by one last push that adds the mocks again.
            val (here, ok) = synchronized(lock) {
                val here = target
                if (worker != Thread.currentThread() || here == null) return
                // Every provider, not just up to the first that works: each one left out gives the real place away.
                val ok = providers.map { push(it, here) }.any { it }
                MockLocationState.status.value = if (ok) MockStatus.ACTIVE else MockStatus.NEEDS_DEVELOPER_OPTION
                here to ok
            }
            if (!reported) {
                reported = true
                if (ok) {
                    AppLog.i(TAG, "fake location on: ${here.format()}")
                } else {
                    AppLog.w(TAG, "fake location is on but TunnelLock is not the mock-location app (Developer Options)")
                }
            }
            runCatching { Thread.sleep(UPDATE_MS) }.onFailure { return }
        }
    }

    /** Registers [provider] once and sets the location; false means Android refused (not the mock app). */
    private fun push(provider: String, at: Coordinates): Boolean = runCatching {
        if (provider !in added) {
            runCatching { manager.removeTestProvider(provider) }
            addProvider(provider)
            manager.setTestProviderEnabled(provider, true)
            added += provider
        }
        manager.setTestProviderLocation(provider, location(provider, at))
        true
    }.getOrElse {
        added.remove(provider)
        false
    }

    @Suppress("DEPRECATION")
    private fun addProvider(provider: String) {
        manager.addTestProvider(
            provider,
            false, false, false, false, true, true, true,
            android.location.Criteria.POWER_LOW,
            android.location.Criteria.ACCURACY_FINE,
        )
    }

    private fun location(provider: String, at: Coordinates): Location =
        if (natural) naturalLocation(provider, at) else exactLocation(provider, at)

    /**
     * Like a phone that lies still. No altitude: the true one at that place is not known, and a
     * receiver leaves it out too when it has too few satellites. (A made-up one, or the zero of
     * [exactLocation], would not fit the place.)
     */
    private fun naturalLocation(provider: String, at: Coordinates) = Location(provider).apply {
        val fromNetwork = provider == LocationManager.NETWORK_PROVIDER
        val fix = wander.getOrPut(provider) { SecureRandom().let { if (fromNetwork) NaturalFix.network(it) else NaturalFix.gps(it) } }.next(at)
        latitude = fix.latitude
        longitude = fix.longitude
        accuracy = fix.accuracyM
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        if (provider == LocationManager.GPS_PROVIDER) {
            // Satellites report whole seconds.
            time = time / 1000 * 1000
            speed = 0f
            extras = Bundle().apply { putInt("satellites", fix.satellites) }
        }
    }

    private fun exactLocation(provider: String, at: Coordinates) = Location(provider).apply {
        latitude = at.latitude
        longitude = at.longitude
        accuracy = 5f
        time = System.currentTimeMillis()
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        altitude = 0.0
        if (Build.VERSION.SDK_INT >= 26) {
            verticalAccuracyMeters = 5f
            bearingAccuracyDegrees = 5f
            speedAccuracyMetersPerSecond = 5f
        }
    }
}
