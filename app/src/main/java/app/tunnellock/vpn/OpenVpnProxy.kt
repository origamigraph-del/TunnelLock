package app.tunnellock.vpn

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import app.tunnellock.core.model.ServerProfile
import app.tunnellock.data.AppLog
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * An OpenVPN server as one of several ways out. The phone has a single VPN interface,
 * and Xray reads that one; so this OpenVPN gets a socket in place of an interface, and
 * [ProxyProcess] turns the packets in it into the SOCKS5 proxy that Xray sends to.
 *
 * OpenVPN reconnects by itself, and is started again if it ends, except after a refused
 * login. While it is away the proxy has no way out: nothing gets anywhere else.
 */
class OpenVpnProxy(
    private val context: Context,
    /** Different for each one that runs at the same time: it names their files. */
    private val name: String,
    private val protectSocket: (Int) -> Boolean,
    private val onEvent: (OpenVpnEngine.Event) -> Unit,
) {
    private companion object {
        const val TAG = "OpenVPN"
        const val FIRST_RESTART_MS = 2_000L
        const val MAX_RESTART_MS = 30_000L
        const val SOCKET_PATIENCE_MS = 3_000L
    }

    private val lock = Any()
    private val process = ProxyProcess(context, "OpenVPN proxy")
    private val socketFile = File(context.noBackupFilesDir, "$name.sock")
    private var config = ""
    private var login = OpenVpnLogin(null, null, null)
    @Volatile private var closed = true
    @Volatile private var restartMs = FIRST_RESTART_MS

    private val engine = OpenVpnEngine(
        context,
        object : OpenVpnEngine.Host {
            override val keepsTun = false
            override fun openTun(tun: OpenVpnTun): ParcelFileDescriptor? = connect(tun)
            override fun protect(fd: Int): Boolean = protectSocket(fd)
            override fun onEvent(runId: Int, event: OpenVpnEngine.Event) = follow(event)
        },
        name,
    )

    /** Starts it and returns where its proxy is; the connection to the server comes later, see [onEvent]. */
    fun start(profile: ServerProfile, login: OpenVpnLogin): ProxyProcess.Bridge {
        stop()
        synchronized(lock) {
            config = requireNotNull(profile.rawConfig) { "OpenVPN profile without a config" }
            this.login = login
            restartMs = FIRST_RESTART_MS
            closed = false
        }
        try {
            // A new proxy knows nothing of the connection: OpenVPN starts over with it.
            val bridge = process.start(onRestart = { startEngine() }) { listen, user, password ->
                "listen=$listen\nuser=$user\npassword=$password\npackets=${socketFile.absolutePath}\nstart\n"
            }
            synchronized(lock) { engine.start(config, login) }
            return bridge
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        synchronized(lock) { closed = true }
        engine.stop()
        process.stop()
        socketFile.delete()
    }

    /** Ends it without waiting, for good. */
    fun kill() {
        closed = true
        engine.kill()
        process.stop()
    }

    private fun startEngine() {
        runCatching { synchronized(lock) { if (!closed) engine.start(config, login) } }
            .onFailure { AppLog.w(TAG, "not started again: ${it.message}") }
    }

    private fun follow(event: OpenVpnEngine.Event) {
        if (closed) return
        if (event is OpenVpnEngine.Event.Connected) restartMs = FIRST_RESTART_MS
        onEvent(event)
        if (event is OpenVpnEngine.Event.Stopped && !event.loginRejected) {
            val wait = restartMs
            restartMs = (wait * 2).coerceAtMost(MAX_RESTART_MS)
            thread(name = "openvpn-restart", isDaemon = true) {
                Thread.sleep(wait)
                if (!engine.running) startEngine()
            }
        }
    }

    /** OpenVPN has its addresses: the proxy gets them, and OpenVPN the other end of the proxy's socket. */
    private fun connect(tun: OpenVpnTun): ParcelFileDescriptor? {
        val addresses = listOfNotNull(tun.ipv4, tun.ipv6)
        if (addresses.isEmpty()) return null
        process.send("open mtu=${tun.mtu.coerceIn(576, 9000)} " + addresses.joinToString(" ") { "address=$it" } +
            tun.dns.ifEmpty { listOf("1.1.1.1") }.joinToString("") { " dns=$it" })
        val until = System.nanoTime() + SOCKET_PATIENCE_MS * 1_000_000
        while (true) {
            try {
                // One message is one packet, as on an interface.
                return LocalSocket(LocalSocket.SOCKET_SEQPACKET).use { socket ->
                    socket.connect(LocalSocketAddress(socketFile.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
                    ParcelFileDescriptor.dup(socket.fileDescriptor)
                }
            } catch (e: IOException) {
                if (closed || System.nanoTime() > until) throw e
                Thread.sleep(100)
            }
        }
    }
}
