package app.tunnellock

import android.app.Application
import app.tunnellock.data.AppLog
import app.tunnellock.data.AppStore
import app.tunnellock.data.UpdateChecker
import app.tunnellock.strict.Policy
import app.tunnellock.vpn.MockLocation
import app.tunnellock.vpn.Notifications
import kotlin.concurrent.thread

class TunnelLockApp : Application() {
    lateinit var store: AppStore
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        // A new process means the previous one ended (force stop, crash, update, or the system).
        AppLog.i("App", "process started")
        store = AppStore(this)
        Notifications.createChannel(this)
        UpdateChecker.load(this)
        // The personal profile only: it is the one that fakes the location.
        if (store.mockLocation.value.isBlank() && !Policy.isProfileOwner(this)) {
            thread(name = "mock-cleanup") { MockLocation.removeLeftovers(this) }
        }
    }
}
