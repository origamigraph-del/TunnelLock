package app.tunnellock.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.data.SpaceLocation
import app.tunnellock.data.StoredServer
import app.tunnellock.strict.CloneActivity
import app.tunnellock.strict.CloneQueue
import app.tunnellock.strict.CloneStatus
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.mood
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.Phase

/** Inside the secure space: the protected apps, grouped by the server they go through. New ones are picked on the personal side. */
@Composable
fun AppsScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val apps by vm.protectedApps.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val servers by vm.store.servers.collectAsStateWithLifecycle()
    val selectedId by vm.store.selectedId.collectAsStateWithLifecycle()
    val queue by CloneQueue.items.collectAsStateWithLifecycle()
    var canInstall by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    var toRemove by remember { mutableStateOf<ProtectedApp?>(null) }
    var options by remember { mutableStateOf<String?>(null) }
    var pickServer by remember { mutableStateOf<String?>(null) }
    val testing by vm.testing.collectAsStateWithLifecycle()
    val spaceLocation by vm.store.mockLocation.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        canInstall = context.packageManager.canRequestPackageInstalls()
        vm.refreshProtectedApps()
        onPauseOrDispose { }
    }
    LaunchedEffect(status.appsPaused, status.phase) { vm.refreshProtectedApps() }

    val pending = queue.count { it.status != CloneStatus.DONE && it.status != CloneStatus.FAILED }
    val main = servers.find { it.id == selectedId }
    // Apps with their own server are cut off while the main one is OpenVPN, and always before Android 10.
    val mainIsOpenVpn = remember(main) { vm.mainIsOpenVpn() }
    val ownServersWork = !mainIsOpenVpn && Build.VERSION.SDK_INT >= 29
    val connected = status.phase == Phase.CONNECTED

    Box(Modifier.fillMaxSize().background(tl.bg)) {
        Column(Modifier.fillMaxSize()) {
            val count = stringResource(R.string.apps_count, apps?.size ?: 0)
            TabHeader(
                title = stringResource(R.string.tab_apps),
                subtitle = when {
                    connected -> count + stringResource(R.string.apps_all_vpn)
                    status.appsPaused -> stringResource(R.string.apps_sub_paused)
                    else -> stringResource(R.string.apps_sub_blocked)
                },
                mood = status.phase.mood(),
            )
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 100.dp)) {
                if (pending > 0) {
                    item(key = "pending") {
                        NoticeCard(
                            title = stringResource(R.string.apps_pending, pending),
                            text = stringResource(R.string.apps_pending_hint),
                            icon = TunnelIcons.Download,
                            action = stringResource(R.string.apps_continue),
                            onAction = { context.startActivity(Intent(context, CloneActivity::class.java)) },
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                        )
                    }
                }
                if (!canInstall) {
                    item(key = "install") {
                        InstallPermissionNotice(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp))
                    }
                }
                val list = apps
                when {
                    list == null -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                    list.isEmpty() -> item(key = "empty") { EmptyNote(stringResource(R.string.apps_protected_empty)) }
                    else -> {
                        // An app whose server is gone comes first: it needs a choice.
                        appGroup(
                            "missing",
                            list.filter { it.ownServerMissing },
                            header = { ServerHeader(stringResource(R.string.apps_group_missing), stringResource(R.string.apps_group_missing_desc), bad = true) },
                            state = { stringResource(R.string.apps_no_internet) },
                        ) { pickServer = it.packageName }
                        appGroup(
                            "main",
                            list.filter { it.ownServer == null && !it.ownServerMissing },
                            header = {
                                ServerHeader(
                                    main?.name ?: stringResource(R.string.home_no_server),
                                    stringResource(R.string.apps_group_main),
                                    protocol = main?.protocol,
                                    latency = main?.latencyMs,
                                )
                            },
                            state = { appState(it, connected) },
                        ) { options = it.packageName }
                        // By id: two servers can have the same name.
                        list.filter { it.ownServerId != null }.groupBy { it.ownServerId }.entries.sortedBy { it.value.first().ownServer }
                            .forEach { (id, group) ->
                                val name = group.first().ownServer.orEmpty()
                                appGroup(
                                    "own-$id",
                                    group,
                                    header = {
                                        val server = servers.find { it.id == id }
                                        if (ownServersWork) {
                                            ServerHeader(name, stringResource(R.string.apps_group_own), server?.protocol, server?.latencyMs)
                                        } else {
                                            val why = if (mainIsOpenVpn) R.string.apps_server_openvpn else R.string.apps_server_old_android
                                            ServerHeader(name, stringResource(why), server?.protocol, bad = true)
                                        }
                                    },
                                    state = { appState(it, connected && ownServersWork) },
                                ) { options = it.packageName }
                            }
                    }
                }
            }
        }
        AddButton(stringResource(R.string.apps_add_from_phone), Modifier.align(Alignment.BottomEnd)) { vm.openPhoneApps(context) }
    }

    // Looked up by package so the switch follows the refreshed list.
    apps?.find { it.packageName == options }?.let { app ->
        AppOptionsSheet(
            app = app,
            state = appState(app, connected && (app.ownServer == null || ownServersWork)),
            main = main,
            own = servers.find { it.id == app.ownServerId },
            spaceLocation = spaceLocation,
            onNeverPause = { vm.setNeverPause(app, it) },
            onLocationDenied = { vm.setLocationDenied(app, it) },
            onServer = {
                options = null
                pickServer = app.packageName
            },
            onRemove = {
                options = null
                toRemove = app
            },
            onDismiss = { options = null },
        )
    }

    apps?.find { it.packageName == pickServer }?.let { app ->
        // Follows the list, so that a ping shows up as soon as it is measured.
        val possible = remember(app.packageName, servers.size) { vm.appServerChoices().map { it.id }.toSet() }
        val choices = servers.filter { it.id in possible }
        // Those never tested yet are tested now: without a ping there is nothing to compare.
        LaunchedEffect(app.packageName) { vm.test((listOfNotNull(main) + choices).distinctBy { it.id }.filter { it.latencyMs == null }) }
        ServerPickerSheet(
            app = app,
            choices = choices,
            main = main,
            testing = testing,
            onTest = { vm.test((listOfNotNull(main) + choices).distinctBy { it.id }) },
            mainIsOpenVpn = mainIsOpenVpn,
            onPick = { server ->
                pickServer = null
                vm.setAppServer(app, server)
            },
            onDismiss = { pickServer = null },
        )
    }

    toRemove?.let { app ->
        ConfirmDialog(
            text = stringResource(R.string.apps_remove_confirm, app.label),
            onDismiss = { toRemove = null },
            onConfirm = {
                vm.removeApp(context, app)
                toRemove = null
            },
        )
    }
}

@Composable
private fun appState(app: ProtectedApp, online: Boolean): String = stringResource(
    when {
        app.paused -> R.string.apps_paused
        online -> R.string.apps_running
        else -> R.string.apps_blocked
    },
)

private fun LazyListScope.appGroup(
    key: String,
    apps: List<ProtectedApp>,
    header: @Composable () -> Unit,
    state: @Composable (ProtectedApp) -> String,
    onClick: (ProtectedApp) -> Unit,
) {
    if (apps.isEmpty()) return
    item(key = "group-$key") {
        Column(Modifier.background(tl.surface)) {
            Line()
            header()
            Line()
        }
    }
    items(apps, key = { it.packageName }) { app ->
        Column(Modifier.background(tl.surface)) {
            InfoRow(
                app.label,
                state(app),
                maxTitleLines = 1,
                leading = { AppIcon(app.info) },
                onClick = { onClick(app) },
            ) {
                if (app.locationDenied) {
                    Icon(TunnelIcons.PinOff, contentDescription = stringResource(R.string.apps_no_location), tint = tl.muted, modifier = Modifier.size(20.dp))
                }
                if (app.neverPause) Badge(stringResource(R.string.apps_never_pause_badge))
                Chevron()
            }
            Line()
        }
    }
    item(key = "gap-$key") { Spacer(Modifier.height(14.dp)) }
}

@Composable
private fun Badge(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = tl.onSoft,
        maxLines = 1,
        modifier = Modifier.background(tl.soft, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 2.dp),
    )
}

@Composable
private fun ServerHeader(name: String, text: String, protocol: String? = null, latency: Long? = null, bad: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            if (bad) TunnelIcons.Alert else TunnelIcons.Route,
            contentDescription = null,
            tint = if (bad) tl.red else tl.brand,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (protocol != null) Badge(protocol)
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = if (bad) tl.red else tl.muted)
        }
        Latency(latency)
    }
}

@Composable
fun InstallPermissionNotice(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    NoticeCard(
        title = stringResource(R.string.apps_install_title),
        text = stringResource(R.string.apps_install_permission),
        kind = NoticeKind.RED,
        action = stringResource(R.string.apps_open_settings),
        onAction = {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        },
        modifier = modifier,
    )
}

@Composable
private fun AppOptionsSheet(
    app: ProtectedApp,
    state: String,
    main: StoredServer?,
    own: StoredServer?,
    spaceLocation: String,
    onNeverPause: (Boolean) -> Unit,
    onLocationDenied: (Boolean) -> Unit,
    onServer: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    TunnelSheet(onDismiss) {
        Row(
            Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AppIcon(app.info, size = 52.dp)
            Column(Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(state, style = MaterialTheme.typography.bodyMedium, color = tl.muted)
            }
        }
        Line()
        SwitchRow(
            stringResource(R.string.apps_never_pause),
            stringResource(R.string.apps_never_pause_desc),
            checked = app.neverPause,
            onChange = onNeverPause,
        )
        Line()
        if (spaceLocation == SpaceLocation.GPS_OFF) {
            // Nothing to choose: no app gets one.
            InfoRow(stringResource(R.string.apps_no_location), stringResource(R.string.apps_no_location_gps_off))
        } else {
            SwitchRow(
                stringResource(R.string.apps_no_location),
                stringResource(R.string.apps_no_location_desc),
                checked = app.locationDenied,
                onChange = onLocationDenied,
            )
        }
        Line()
        InfoRow(
            stringResource(R.string.apps_server),
            when {
                app.ownServerMissing -> stringResource(R.string.apps_server_missing)
                app.ownServer != null -> app.ownServer
                main != null -> stringResource(R.string.apps_server_main_named, main.name)
                else -> stringResource(R.string.apps_server_main)
            },
            onClick = onServer,
        ) {
            val server = if (app.ownServer != null) own else main
            server?.let { Badge(it.protocol) }
            Chevron()
        }
        Line()
        InfoRow(
            stringResource(R.string.apps_remove_from_space),
            null,
            titleColor = tl.red,
            leading = { RowIcon(TunnelIcons.Trash, tl.red) },
            onClick = onRemove,
        )
    }
}

/** The app's own server: only through it, and no internet when it is down. */
@Composable
private fun ServerPickerSheet(
    app: ProtectedApp,
    choices: List<StoredServer>,
    main: StoredServer?,
    testing: Boolean,
    onTest: () -> Unit,
    mainIsOpenVpn: Boolean,
    onPick: (StoredServer?) -> Unit,
    onDismiss: () -> Unit,
) {
    TunnelSheet(onDismiss) {
        SheetTitle(stringResource(R.string.apps_server_title, app.label), stringResource(R.string.apps_server_desc, app.label))
        Row(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp)) {
            LineButton(stringResource(R.string.servers_test), icon = TunnelIcons.Pulse, enabled = !testing, onClick = onTest)
        }
        if (mainIsOpenVpn) Warning(stringResource(R.string.apps_server_openvpn))
        if (Build.VERSION.SDK_INT < 29) Warning(stringResource(R.string.apps_server_old_android))
        ServerChoice(
            label = main?.let { stringResource(R.string.apps_server_main_named, it.name) } ?: stringResource(R.string.apps_server_main),
            server = main,
            testing = testing,
            selected = app.ownServer == null && !app.ownServerMissing,
            onClick = { onPick(null) },
        )
        choices.forEach { server ->
            ServerChoice(
                label = server.name,
                server = server,
                testing = testing,
                selected = server.id == app.ownServerId,
                onClick = { onPick(server) },
            )
        }
        Text(
            stringResource(if (choices.isEmpty()) R.string.apps_server_none else R.string.apps_server_limits),
            style = MaterialTheme.typography.bodySmall,
            color = tl.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun Warning(text: String) = NoticeCard(
    text = text,
    kind = NoticeKind.RED,
    modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
)

@Composable
private fun ServerChoice(label: String, server: StoredServer?, testing: Boolean, selected: Boolean, onClick: () -> Unit) {
    InfoRow(
        label,
        // Tells servers of the same name apart.
        server?.let { ltr("${it.protocol} · ${it.address}") },
        maxTitleLines = 1,
        background = if (selected) tl.soft else tl.surface,
        titleColor = if (selected) tl.onSoft else tl.ink,
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
        leading = { PickDot(selected) },
    ) {
        if (testing && server != null && server.latencyMs == null) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Latency(server?.latencyMs)
        }
    }
}
