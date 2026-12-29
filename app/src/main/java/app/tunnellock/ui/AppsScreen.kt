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
                                ServerHeader(main?.name ?: stringResource(R.string.home_no_server), stringResource(R.string.apps_group_main), latency = main?.latencyMs)
                            },
                            state = { appState(it, connected) },
                        ) { options = it.packageName }
                        list.filter { it.ownServer != null && !it.ownServerMissing }.groupBy { it.ownServer.orEmpty() }.toSortedMap()
                            .forEach { (name, group) ->
                                appGroup(
                                    "own-$name",
                                    group,
                                    header = {
                                        if (ownServersWork) {
                                            ServerHeader(name, stringResource(R.string.apps_group_own), latency = servers.find { it.name == name }?.latencyMs)
                                        } else {
                                            val why = if (mainIsOpenVpn) R.string.apps_server_openvpn else R.string.apps_server_old_android
                                            ServerHeader(name, stringResource(why), bad = true)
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
            mainName = main?.name,
            onNeverPause = { vm.setNeverPause(app, it) },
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
        ServerPickerSheet(
            app = app,
            choices = remember(app.packageName) { vm.appServerChoices() },
            mainLatency = main?.latencyMs,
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
        modifier = Modifier.background(tl.soft, RoundedCornerShape(9.dp)).padding(horizontal = 9.dp, vertical = 2.dp),
    )
}

@Composable
private fun ServerHeader(name: String, text: String, latency: Long? = null, bad: Boolean = false) {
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
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    mainName: String?,
    onNeverPause: (Boolean) -> Unit,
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
        InfoRow(
            stringResource(R.string.apps_server),
            when {
                app.ownServerMissing -> stringResource(R.string.apps_server_missing)
                app.ownServer != null -> app.ownServer
                mainName != null -> stringResource(R.string.apps_server_main_named, mainName)
                else -> stringResource(R.string.apps_server_main)
            },
            onClick = onServer,
        ) { Chevron() }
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
    mainLatency: Long?,
    mainIsOpenVpn: Boolean,
    onPick: (StoredServer?) -> Unit,
    onDismiss: () -> Unit,
) {
    TunnelSheet(onDismiss) {
        SheetTitle(stringResource(R.string.apps_server_title, app.label), stringResource(R.string.apps_server_desc, app.label))
        if (mainIsOpenVpn) Warning(stringResource(R.string.apps_server_openvpn))
        if (Build.VERSION.SDK_INT < 29) Warning(stringResource(R.string.apps_server_old_android))
        ServerChoice(
            label = stringResource(R.string.apps_server_main),
            latency = mainLatency,
            selected = app.ownServer == null && !app.ownServerMissing,
            onClick = { onPick(null) },
        )
        choices.forEach { server ->
            ServerChoice(
                label = server.name,
                latency = server.latencyMs,
                selected = server.name == app.ownServer && !app.ownServerMissing,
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
private fun ServerChoice(label: String, latency: Long?, selected: Boolean, onClick: () -> Unit) {
    InfoRow(
        label,
        null,
        maxTitleLines = 1,
        background = if (selected) tl.soft else tl.surface,
        titleColor = if (selected) tl.onSoft else tl.ink,
        modifier = Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
        leading = { PickDot(selected) },
    ) { Latency(latency) }
}
