package app.tunnellock.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.CrossProfileApps
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tunnellock.R
import app.tunnellock.TunnelLockApp
import app.tunnellock.core.amnezia.AmneziaKeyException
import app.tunnellock.core.amnezia.AmneziaQr
import app.tunnellock.core.amnezia.WireGuardConfig
import app.tunnellock.core.geo.LocationMatch
import app.tunnellock.core.model.Protocol
import app.tunnellock.core.model.ServerProfile
import app.tunnellock.core.openvpn.OpenVpnConfig
import app.tunnellock.core.parser.LinkParser
import app.tunnellock.core.parser.ParseException
import app.tunnellock.core.parser.ParsedServer
import app.tunnellock.core.parser.SshLink
import app.tunnellock.core.xray.CoreOptions
import app.tunnellock.core.xray.XrayConfigBuilder
import app.tunnellock.data.AppLog
import app.tunnellock.data.SpaceLocation
import app.tunnellock.data.StoredServer
import app.tunnellock.data.Subscription
import app.tunnellock.data.SubscriptionUpdater
import app.tunnellock.data.UpdateChecker
import app.tunnellock.strict.AppGate
import app.tunnellock.strict.Policy
import app.tunnellock.vpn.AwgTunnel
import app.tunnellock.vpn.LocationCheck
import app.tunnellock.vpn.TunnelState
import app.tunnellock.vpn.TunnelVpnService
import app.tunnellock.vpn.XrayCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TunnelLockApp
    val store = app.store
    val status = TunnelState.status

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages

    private val _protectedApps = MutableStateFlow<List<ProtectedApp>?>(null)
    val protectedApps: StateFlow<List<ProtectedApp>?> = _protectedApps

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing

    val updating: StateFlow<Set<String>> = SubscriptionUpdater.updating

    private val _sshForm = MutableStateFlow<SshForm?>(null)

    /** The SSH server form while it is open. */
    val sshForm: StateFlow<SshForm?> = _sshForm

    private val _loginRequest = MutableStateFlow<LoginRequest?>(null)

    /** An OpenVPN server waiting for its login (new import or edit). */
    val loginRequest: StateFlow<LoginRequest?> = _loginRequest

    init {
        // Opening the app is a good moment to refresh subscriptions older than 12 hours (if turned on).
        viewModelScope.launch { SubscriptionUpdater.updateStale(store) }
    }

    private fun say(res: Int, vararg args: Any) {
        _messages.tryEmit(app.getString(res, *args))
    }

    // ---- tunnel ------------------------------------------------------------

    fun toggleConnection() {
        val action = if (status.value.phase.isActive) TunnelVpnService.ACTION_DISCONNECT else TunnelVpnService.ACTION_CONNECT
        TunnelVpnService.send(app, action, "the user tapped the button")
    }

    fun ensureGuard() {
        TunnelVpnService.send(app, TunnelVpnService.ACTION_GUARD)
    }

    // ---- servers -----------------------------------------------------------

    fun importText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            say(R.string.msg_nothing_to_import)
            return
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            addSubscription(app.getString(R.string.subscription_default_name), trimmed)
            return
        }
        if (OpenVpnConfig.looksLikeOvpn(trimmed)) {
            importOvpn(trimmed, null)
            return
        }
        val report = runCatching { LinkParser.parseReport(trimmed) }.getOrNull()
        if (report == null || report.servers.isEmpty()) {
            val problem = runCatching { LinkParser.parse(trimmed) }.exceptionOrNull()
            if (problem is AmneziaKeyException) {
                AppLog.w("Import", "AmneziaVPN key not usable: ${problem.reason}")
                say(
                    when (problem.reason) {
                        AmneziaKeyException.Reason.SUBSCRIPTION -> R.string.msg_amnezia_subscription
                        AmneziaKeyException.Reason.ADMIN -> R.string.msg_amnezia_admin
                        AmneziaKeyException.Reason.PROTOCOL -> R.string.msg_amnezia_protocol
                    },
                )
                return
            }
            val unsupported = report?.skipped?.filterKeys { it != "other" }
            val reason = if (!unsupported.isNullOrEmpty()) {
                "unsupported: " + unsupported.entries.joinToString { "${it.key}×${it.value}" }
            } else {
                problem?.message.orEmpty()
            }
            AppLog.w("Import", "nothing imported: $reason")
            say(R.string.msg_import_failed, reason)
            return
        }
        val count = store.addServers(report.servers)
        say(R.string.msg_imported, count)
    }

    private val qrSeries = AmneziaQr()

    /** The user opened the scanner: codes read before belong to something else. */
    fun startQr() = qrSeries.reset()

    /**
     * A scanned code. An AmneziaVPN key takes several: returns what to tell the user while
     * more are needed, else null.
     */
    fun importQr(text: String): String? = when (val result = qrSeries.add(text)) {
        AmneziaQr.Result.NotPart -> null.also { importText(text) }
        is AmneziaQr.Result.Complete -> null.also { importText(result.key) }
        is AmneziaQr.Result.Incomplete -> app.getString(R.string.servers_scan_more, result.scanned, result.total)
    }

    /** Opens a config file picked by the user: .ovpn, .conf (WireGuard, AmneziaWG), .vpn (AmneziaVPN) or links. */
    fun importFile(uri: Uri) {
        viewModelScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    val text = app.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (out.size() > MAX_CONFIG_BYTES) throw IOException("the file is too large for a config")
                        }
                        out.toString(Charsets.UTF_8.name())
                    } ?: throw IOException("cannot open the file")
                    name to text
                }
            }
            file.onSuccess { (fileName, text) ->
                val name = fileName?.substringBeforeLast('.')
                when {
                    OpenVpnConfig.looksLikeOvpn(text) || fileName?.endsWith(".ovpn", ignoreCase = true) == true -> importOvpn(text, name)
                    WireGuardConfig.looksLikeConf(text) -> importConf(text, name)
                    else -> importText(text)
                }
            }
                .onFailure { say(R.string.msg_file_read_failed, it.message.orEmpty()) }
        }
    }

    private fun importConf(text: String, name: String?) {
        val parsed = try {
            ParsedServer(WireGuardConfig.parse(text, name), text.trim())
        } catch (e: ParseException) {
            AppLog.w("Import", "WireGuard config not usable: ${e.message}")
            say(R.string.msg_import_failed, e.message.orEmpty())
            return
        }
        say(R.string.msg_imported, store.addServers(listOf(parsed)))
    }

    private fun importOvpn(text: String, name: String?) {
        val parsed = try {
            ParsedServer(OpenVpnConfig.parse(text, name), text.trim())
        } catch (e: ParseException) {
            AppLog.w("Import", "OpenVPN config not usable: ${e.message}")
            say(R.string.msg_import_failed, e.message.orEmpty())
            return
        }
        val needs = OpenVpnConfig.needs(text)
        if (needs.credentials || needs.keyPassword) {
            _loginRequest.value = LoginRequest(parsed.profile.name, needs.credentials, needs.keyPassword, parsed = parsed)
        } else {
            val stored = store.addOpenVpn(parsed, name, null, null, null)
            say(R.string.msg_ovpn_imported, stored.name)
        }
    }

    fun editLogin(server: StoredServer) {
        val needs = runCatching { OpenVpnConfig.needs(server.link) }.getOrNull() ?: return
        _loginRequest.value = LoginRequest(
            name = server.name,
            needsUser = needs.credentials || !needs.keyPassword,
            needsKey = needs.keyPassword,
            server = server,
        )
    }

    fun submitLogin(request: LoginRequest, name: String, username: String, password: String, keyPassword: String) {
        _loginRequest.value = null
        if (request.parsed != null) {
            val stored = store.addOpenVpn(request.parsed, name, username.trim(), password, keyPassword)
            say(R.string.msg_ovpn_imported, stored.name)
        } else if (request.server != null) {
            store.setLogin(request.server.id, username.trim(), password, keyPassword)
            say(R.string.msg_login_saved, request.server.name)
            // A running connection picks up the new login by reconnecting.
            if (store.selectedId.value == request.server.id && status.value.phase.isActive) {
                TunnelVpnService.send(app, TunnelVpnService.ACTION_CONNECT, "the server's login changed")
            }
        }
    }

    fun newSsh() {
        _sshForm.value = SshForm()
    }

    fun editSsh(server: StoredServer) {
        val p = store.profileOf(server) ?: return
        _sshForm.value = SshForm(
            serverId = server.id,
            name = server.name,
            host = p.address,
            port = p.port.toString(),
            username = server.username ?: p.username.orEmpty(),
            password = server.password ?: p.secret,
            privateKey = server.privateKey.orEmpty(),
            keyPassphrase = server.keyPassword.orEmpty(),
            transport = p.stream.network,
            sni = p.stream.sni.orEmpty(),
            wsHost = p.stream.host.orEmpty(),
            path = p.stream.path.orEmpty(),
            hostKey = p.hostKey.orEmpty(),
        )
    }

    fun dismissSsh() {
        _sshForm.value = null
    }

    fun saveSsh(form: SshForm) {
        val port = form.port.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return say(R.string.msg_ssh_invalid)
        val host = form.host.trim().removePrefix("[").removeSuffix("]")
        val name = form.name.trim().ifEmpty { host }
        val link = runCatching {
            SshLink.build(name, host, port, form.username, form.transport, form.sni, form.wsHost, form.path, form.hostKey)
                .also { LinkParser.parse(it) }
        }.getOrElse { return say(R.string.msg_import_failed, it.message.orEmpty()) }
        val address = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        val login = StoredServer(
            id = "", name = name, link = link, protocol = "SSH", address = address,
            username = form.username.trim(), password = form.password, keyPassword = form.keyPassphrase, privateKey = form.privateKey,
        )
        val saved = store.saveSsh(link, name, address, login, replaceId = form.serverId)
        _sshForm.value = null
        say(R.string.msg_ssh_saved, saved.name)
        AppLog.i("Servers", "SSH server saved (${form.transport})")
        // A running connection to this server picks up the change by reconnecting.
        if (store.selectedId.value == saved.id && status.value.phase.isActive) {
            TunnelVpnService.send(app, TunnelVpnService.ACTION_CONNECT, "the SSH server was edited")
        }
    }

    fun dismissLogin() {
        _loginRequest.value = null
    }

    fun select(server: StoredServer) {
        val changed = store.selectedId.value != server.id
        store.select(server.id)
        // Switching servers while connected reconnects to the new one.
        if (changed && status.value.phase.isActive) TunnelVpnService.send(app, TunnelVpnService.ACTION_CONNECT, "another server was selected")
    }

    fun delete(server: StoredServer) = store.removeServer(server.id)

    fun testAll() = test(store.servers.value)

    fun test(servers: List<StoredServer>) {
        if (servers.isEmpty() || _testing.value) return
        _testing.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val gate = Semaphore(3)
            servers.map { server ->
                async {
                    gate.withPermit {
                        val profile = store.profileOf(server)
                        val delay = when {
                            profile == null -> -1L
                            // OpenVPN cannot be tested through Xray: a TCP server is at least reachable or not.
                            profile.protocol == Protocol.OPENVPN -> if (profile.method == "tcp") tcpDelay(profile.address, profile.port) else null
                            // SSH runs outside Xray: the server answering on its port is what can be measured.
                            profile.protocol == Protocol.SSH -> tcpDelay(profile.address, profile.port)
                            profile.protocol == Protocol.AMNEZIAWG -> awgDelay(server, profile)
                            else -> {
                                val config = XrayConfigBuilder.build(profile, CoreOptions(useTun = false))
                                XrayCore.testServer(app, config, "https://www.gstatic.com/generate_204")
                            }
                        }
                        if (delay != null) store.setLatency(server.id, delay)
                    }
                }
            }.awaitAll()
            _testing.value = false
        }
    }

    fun addSubscription(name: String, url: String) {
        val sub = store.addSubscription(name.ifBlank { app.getString(R.string.subscription_default_name) }, url.trim())
        updateSubscription(sub)
    }

    fun updateSubscription(sub: Subscription) {
        viewModelScope.launch {
            val outcome = SubscriptionUpdater.update(store, sub) ?: return@launch
            outcome.onSuccess { result ->
                val skipped = result.report.skipped.values.sum()
                if (skipped > 0) {
                    say(R.string.msg_subscription_updated_skipped, sub.name, result.report.servers.size, skipped)
                } else {
                    say(R.string.msg_subscription_updated, sub.name, result.report.servers.size)
                }
            }.onFailure { e ->
                say(R.string.msg_subscription_failed, sub.name, e.message.orEmpty())
            }
        }
    }

    fun deleteSubscription(sub: Subscription) = store.removeSubscription(sub.id)

    /** One at a time: each test runs a whole connection of its own. */
    private val awgTest = Mutex()

    /**
     * Connects and measures a request through the server; null when it cannot be measured.
     * Not for the server in use: the server knows a client by its key, so a second
     * connection with the same one would take the first one's place.
     */
    private suspend fun awgDelay(server: StoredServer, profile: ServerProfile): Long? = awgTest.withLock {
        if (store.selectedId.value == server.id && status.value.phase.isActive) return@withLock null
        val tunnel = AwgTunnel(app)
        try {
            val bridge = tunnel.start(profile)
            if (!tunnel.awaitHandshake(AWG_TEST_TIMEOUT_MS)) return@withLock -1L
            val socks = ServerProfile(server.name, Protocol.SOCKS, "127.0.0.1", bridge.port, secret = bridge.password, username = bridge.user)
            XrayCore.testServer(app, XrayConfigBuilder.build(socks, CoreOptions(useTun = false)), "https://www.gstatic.com/generate_204")
        } catch (e: IOException) {
            AppLog.w("Servers", "AmneziaWG test: ${e.message}")
            -1L
        } finally {
            tunnel.stop()
        }
    }

    private fun tcpDelay(host: String, port: Int): Long = runCatching {
        val start = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 5_000) }
        (System.nanoTime() - start) / 1_000_000
    }.getOrDefault(-1L)

    private companion object {
        const val MAX_CONFIG_BYTES = 1_000_000
        const val AWG_TEST_TIMEOUT_MS = 8_000L
    }

    // ---- apps --------------------------------------------------------------

    fun refreshProtectedApps() {
        viewModelScope.launch {
            _protectedApps.value = withContext(Dispatchers.IO) {
                val pm = app.packageManager
                val installed = Policy.protectedApps(app)
                Policy.pruneNeverPause(app, installed.map { it.packageName })
                store.pruneApps(installed.map { it.packageName })
                val neverPause = Policy.neverPausePackages(app)
                val ownServers = store.appServers.value
                installed.map { info ->
                    val own = ownServers[info.packageName]
                    val server = own?.let { store.serverFor(it) }
                    ProtectedApp(
                        packageName = info.packageName,
                        label = info.loadLabel(pm).toString(),
                        info = info,
                        system = Policy.isAddedSystemApp(app, info.packageName),
                        paused = Policy.isSuspended(app, info.packageName),
                        neverPause = info.packageName in neverPause,
                        ownServer = own?.let { server?.name ?: it.name },
                        ownServerId = server?.id,
                        ownServerMissing = own != null && server == null,
                        locationDenied = store.locationDenied(info.packageName),
                    )
                }.sortedBy { it.label.lowercase() }
            }
        }
    }

    fun setNeverPause(item: ProtectedApp, value: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            AppGate.setNeverPause(app, item.packageName, value)
            AppLog.i("Apps", "never-pause ${if (value) "on" else "off"} for one app")
            refreshProtectedApps()
        }
    }

    fun setLocationDenied(item: ProtectedApp, denied: Boolean) {
        store.setLocationDenied(item.packageName, denied)
        AppLog.i("Location", "location ${if (denied) "denied to" else "allowed for"} one app")
        refreshProtectedApps()
    }

    /** Servers an app can have as its own: plain V2Ray servers (OpenVPN and whole JSON configs cannot). */
    fun appServerChoices(): List<StoredServer> =
        store.servers.value.filter { server -> store.profileOf(server)?.let { XrayConfigBuilder.canRouteApps(it) } == true }

    /** While the main server is OpenVPN, apps with their own server are cut off. */
    fun mainIsOpenVpn(): Boolean = store.selectedProfile()?.protocol == Protocol.OPENVPN

    fun setAppServer(item: ProtectedApp, server: StoredServer?) {
        store.setAppServer(item.packageName, server)
        AppLog.i("Apps", if (server == null) "one app back on the main server" else "one app on its own server")
        refreshProtectedApps()
        // A running connection picks up the new routes by reconnecting.
        if (status.value.phase.isActive) TunnelVpnService.send(app, TunnelVpnService.ACTION_CONNECT, "an app's own server changed")
    }

    fun removeApp(context: Context, item: ProtectedApp) {
        if (item.system) {
            Policy.removeSystemApp(app, item.packageName)
            refreshProtectedApps()
        } else {
            context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${item.packageName}")))
        }
    }

    /** Apps are picked in the personal copy of TunnelLock: only it can see the phone's apps. */
    fun openPhoneApps(context: Context) {
        val crossProfile = context.getSystemService(CrossProfileApps::class.java)
        val personal = crossProfile.targetUserProfiles.firstOrNull()
        if (personal == null) {
            say(R.string.msg_personal_app_missing)
            return
        }
        crossProfile.startMainActivity(ComponentName(context, MainActivity::class.java), personal)
    }

    // ---- settings ----------------------------------------------------------

    fun setAutoConnect(enabled: Boolean) = store.setAutoConnect(enabled)

    fun setPauseWhenDisconnected(enabled: Boolean) = store.setPauseWhenDisconnected(enabled)

    fun setFailover(enabled: Boolean) = store.setFailover(enabled)

    fun setBatterySaving(enabled: Boolean) = store.setBatterySaving(enabled)

    /** [mode] is one of [app.tunnellock.data.SpaceLocation]. */
    fun setSpaceLocation(mode: String) {
        store.setMockLocation(mode)
        AppLog.i("Location", "location in the secure space: ${mode.ifEmpty { "the phone's" }}")
    }

    /** Null until asked for. */
    private val _locationMatch = MutableStateFlow<LocationMatch?>(null)
    val locationMatch: StateFlow<LocationMatch?> = _locationMatch
    private val _checkingLocation = MutableStateFlow(false)
    val checkingLocation: StateFlow<Boolean> = _checkingLocation

    fun checkLocation() {
        if (_checkingLocation.value) return
        _checkingLocation.value = true
        viewModelScope.launch {
            _locationMatch.value = LocationCheck.run(app, appsGetLocation = store.mockLocation.value == SpaceLocation.PHONE)
            _checkingLocation.value = false
        }
    }

    /** An old answer would be about another setting or server. */
    fun forgetLocationCheck() {
        _locationMatch.value = null
    }

    fun setAutoUpdateSubscriptions(enabled: Boolean) {
        store.setAutoUpdateSubscriptions(enabled)
        if (enabled) viewModelScope.launch { SubscriptionUpdater.updateStale(store) }
    }

    fun checkUpdates() {
        viewModelScope.launch {
            UpdateChecker.check(app, notify = false)
                .onSuccess { say(R.string.msg_update_checked) }
                .onFailure { say(R.string.msg_update_failed, it.message.orEmpty()) }
        }
    }

    fun reapplyPolicies() {
        Policy.finalizeProfile(app)
        say(if (Policy.isLockdownActive(app)) R.string.msg_lockdown_ok else R.string.msg_lockdown_failed)
    }
}

/** The SSH server form; [serverId] is set when an existing server is edited. */
data class SshForm(
    val serverId: String? = null,
    val name: String = "",
    val host: String = "",
    val port: String = "22",
    val username: String = "",
    val password: String = "",
    val privateKey: String = "",
    val keyPassphrase: String = "",
    /** tcp, tls, ws, wss (see SshLink). */
    val transport: String = "tcp",
    val sni: String = "",
    val wsHost: String = "",
    val path: String = "",
    val hostKey: String = "",
) {
    val ready: Boolean
        get() = host.isNotBlank() && port.trim().toIntOrNull() in 1..65535 && username.isNotBlank() &&
            (password.isNotEmpty() || privateKey.isNotBlank())
}

/** The OpenVPN login dialog: for a new server ([parsed]) or an existing one ([server]). */
data class LoginRequest(
    val name: String,
    val needsUser: Boolean,
    val needsKey: Boolean,
    val parsed: ParsedServer? = null,
    val server: StoredServer? = null,
)

data class ProtectedApp(
    val packageName: String,
    val label: String,
    val info: ApplicationInfo,
    /** A system app switched on in the secure space (removed by hiding, not uninstalling). */
    val system: Boolean,
    val paused: Boolean,
    /** Can be opened while disconnected (still no internet). */
    val neverPause: Boolean,
    /** The name of the app's own server; null = the main server. */
    val ownServer: String? = null,
    /** Names can repeat (subscriptions often do that): this tells the servers apart. */
    val ownServerId: String? = null,
    /** Its own server was deleted: it has no internet until another one is chosen. */
    val ownServerMissing: Boolean = false,
    /** Android denies it the location permission. */
    val locationDenied: Boolean = false,
)
