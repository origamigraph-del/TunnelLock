package app.tunnellock.vpn

import android.content.Context
import app.tunnellock.core.amnezia.WireGuardConfig
import app.tunnellock.core.model.ServerProfile

/** An AmneziaWG or plain WireGuard server as the tunnel: [ProxyProcess] holds the connection itself. */
class AwgTunnel(context: Context) {
    private val process = ProxyProcess(context, "AmneziaWG")

    fun start(profile: ServerProfile): ProxyProcess.Bridge =
        process.start { listen, user, password -> WireGuardConfig.runtimeConfig(profile, listen, user, password) }

    fun awaitHandshake(timeoutMs: Long): Boolean = process.awaitHandshake(timeoutMs)

    fun stop() = process.stop()
}
