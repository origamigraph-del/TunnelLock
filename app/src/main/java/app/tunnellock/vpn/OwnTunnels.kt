package app.tunnellock.vpn

import android.content.Context
import app.tunnellock.R
import app.tunnellock.core.model.Protocol
import app.tunnellock.core.model.ServerProfile
import app.tunnellock.data.AppLog
import app.tunnellock.data.AppStore
import app.tunnellock.data.StoredServer
import java.io.IOException
import kotlin.concurrent.thread

/**
 * The connections to servers that some apps have as their own and that do not run on Xray
 * (SSH, AmneziaWG, OpenVPN). Each is there beside the main connection and serves a local
 * proxy; Xray sends those apps, and only them, to it. If one does not start or drops, its
 * apps have no internet: they never go to another server.
 */
class OwnTunnels(
    private val context: Context,
    private val store: AppStore,
    private val protectSocket: (Int) -> Boolean,
    /** Why a server's apps have no internet, e.g. a refused login; null once it works again. */
    private val onProblem: (server: String, problem: String?) -> Unit,
) {
    private class Running(val stop: () -> Unit, val kill: () -> Unit = stop)

    private val lock = Any()
    private var running = emptyList<Running>()

    /** Starts [servers] in place of the ones before; returns the proxy of each that did, by the server's link. */
    fun start(servers: List<StoredServer>): Map<String, ServerProfile> {
        stop()
        val proxies = mutableMapOf<String, ServerProfile>()
        servers.forEachIndexed { i, server ->
            val profile = store.profileOf(server) ?: return@forEachIndexed
            try {
                proxies[server.link] = open(i, server, profile)
            } catch (e: Exception) {
                AppLog.w(TAG, "an app's own ${profile.protocol.label} server did not start: ${e.message}")
                onProblem(server.name, e.message.orEmpty())
            }
        }
        return proxies
    }

    private fun open(index: Int, server: StoredServer, profile: ServerProfile): ServerProfile = when (profile.protocol) {
        Protocol.SSH -> {
            val ssh = SshTunnel(StoredHostKeys(store)) { onProblem(server.name, sshError(context, it)) }
            keep(Running(ssh::stop))
            val bridge = ssh.start(profile, sshLogin(server, profile))
            // Now rather than with the app's first request, which would have to wait for it.
            thread(name = "ssh-own", isDaemon = true) { runCatching { ssh.connect() } }
            socks(server, bridge.port, bridge.user, bridge.password)
        }
        Protocol.AMNEZIAWG -> {
            val awg = AwgTunnel(context)
            keep(Running(awg::stop))
            awg.start(profile).let { socks(server, it.port, it.user, it.password) }
        }
        Protocol.OPENVPN -> {
            val openVpn = OpenVpnProxy(context, "openvpn-app-$index", protectSocket) { event ->
                when (event) {
                    is OpenVpnEngine.Event.Stopped ->
                        onProblem(server.name, if (event.loginRejected) context.getString(R.string.error_openvpn_login) else event.reason)
                    is OpenVpnEngine.Event.Stalled -> onProblem(
                        server.name,
                        context.getString(if (event.serverAnswered) R.string.error_openvpn_stuck else R.string.error_openvpn_no_answer),
                    )
                    OpenVpnEngine.Event.Connected -> onProblem(server.name, null)
                    is OpenVpnEngine.Event.Reconnecting -> Unit
                }
            }
            keep(Running(openVpn::stop, openVpn::kill))
            openVpn.start(profile, openVpnLogin(server)).let { socks(server, it.port, it.user, it.password) }
        }
        else -> throw IOException("${profile.protocol.label} runs on Xray itself")
    }

    private fun keep(one: Running) = synchronized(lock) { running = running + one }

    private fun take() = synchronized(lock) { running.also { running = emptyList() } }

    fun stop() = take().forEach { one -> runCatching { one.stop() } }

    /** Ends them without waiting, for good. */
    fun kill() = take().forEach { one -> runCatching { one.kill() } }

    private companion object {
        const val TAG = "OwnServers"
    }
}

/** The local proxy of a connection of ours, as the server Xray sends to. */
internal fun socks(server: StoredServer, port: Int, user: String, password: String) =
    ServerProfile(server.name, Protocol.SOCKS, "127.0.0.1", port, secret = password, username = user)

internal fun sshLogin(server: StoredServer, profile: ServerProfile) = SshLogin(
    username = server.username ?: profile.username.orEmpty(),
    password = server.password ?: profile.secret.ifEmpty { null },
    privateKey = server.privateKey,
    keyPassphrase = server.keyPassword,
)

internal fun openVpnLogin(server: StoredServer) = OpenVpnLogin(server.username, server.password, server.keyPassword)

internal fun sshError(context: Context, problem: IOException): String = when (problem) {
    is SshTunnel.LoginException -> context.getString(R.string.error_ssh_login)
    is SshTunnel.HostKeyException -> context.getString(R.string.error_ssh_hostkey)
    else -> context.getString(R.string.error_ssh_start, problem.message.orEmpty())
}

internal class StoredHostKeys(private val store: AppStore) : SshTunnel.HostKeys {
    override fun get(server: String) = store.sshHostKey(server)
    override fun put(server: String, fingerprint: String) = store.setSshHostKey(server, fingerprint)
}
