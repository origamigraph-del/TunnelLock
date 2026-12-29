package app.tunnellock.vpn

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import app.tunnellock.core.geo.Coordinates
import app.tunnellock.core.geo.Countries
import app.tunnellock.core.geo.LocationMatch
import app.tunnellock.data.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.TimeZone

/** Whether the location the apps get, the server and the phone's clock tell the same story. */
object LocationCheck {
    private const val TAG = "Location"
    private const val FIX_TIMEOUT_MS = 10_000L
    private const val FRESH_MS = 2 * 60_000L

    /** The country the phone's time zone belongs to; null for one of no country, such as GMT+3. */
    fun timeZoneCountry(): String? =
        runCatching { android.icu.util.TimeZone.getRegion(TimeZone.getDefault().id) }.getOrNull()
            ?.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } }

    fun countryName(code: String, locale: Locale): String = Locale("", code).getDisplayCountry(locale).ifEmpty { code }

    /** Inside the secure space. [appsGetLocation] is false when none reaches the apps anyway. */
    suspend fun run(context: Context, appsGetLocation: Boolean): LocationMatch = coroutineScope {
        val server = async(Dispatchers.IO) { XrayCore.exitCountry(context) }
        val here = if (appsGetLocation) fix(context) else null
        val place = here?.let { withContext(Dispatchers.Default) { Countries.at(Coordinates(it.latitude, it.longitude)) } }
        LocationMatch(place, server.await(), timeZoneCountry()).also {
            AppLog.i(TAG, "check: place ${it.place?.joinToString("/") ?: "unknown"}, server ${it.server ?: "unknown"}, time zone ${it.timeZone ?: "unknown"}")
        }
    }

    /** The location as an app in this profile reads it, faked or real; null without permission or a fix. */
    private suspend fun fix(context: Context): Location? {
        val manager = context.getSystemService(LocationManager::class.java)
        val providers = buildList {
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        }
        fun age(it: Location) = SystemClock.elapsedRealtime() - it.elapsedRealtimeNanos / 1_000_000
        providers.mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .filter { age(it) < FRESH_MS }
            .minByOrNull { age(it) }
            ?.let { return it }
        val first = CompletableDeferred<Location>()
        // Every method: before Android 11 the system calls the others too, and they have no default there.
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                first.complete(location)
            }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        providers.forEach { provider ->
            runCatching { manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper()) }
        }
        return try {
            withTimeoutOrNull(FIX_TIMEOUT_MS) { first.await() }
        } finally {
            manager.removeUpdates(listener)
        }
    }
}
