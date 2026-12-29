package app.tunnellock.ui

import android.Manifest
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.core.update.UpdatePriority
import app.tunnellock.data.StoredServer
import app.tunnellock.data.UpdateChecker
import app.tunnellock.strict.Policy
import app.tunnellock.ui.theme.Mood
import app.tunnellock.ui.theme.StatusBarIcons
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.mood
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.Phase
import app.tunnellock.vpn.TunnelStatus
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.max

/** Something on the main screen that needs the user. */
class HomeAlert(
    val title: String,
    val text: String?,
    val urgent: Boolean,
    val icon: ImageVector = TunnelIcons.Alert,
    val onClick: (() -> Unit)?,
)

@Composable
fun HomeScreen(vm: MainViewModel, onOpen: (Tab) -> Unit) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val servers by vm.store.servers.collectAsStateWithLifecycle()
    val selectedId by vm.store.selectedId.collectAsStateWithLifecycle()
    val apps by vm.protectedApps.collectAsStateWithLifecycle()
    val selected = servers.find { it.id == selectedId }
    val update by UpdateChecker.info.collectAsStateWithLifecycle()

    var lockdown by remember { mutableStateOf(true) }
    var protectedCount by remember { mutableIntStateOf(0) }
    var needsVpnPermission by remember { mutableStateOf(false) }
    var needsNotificationPermission by remember { mutableStateOf(false) }

    fun refresh() {
        lockdown = Policy.isLockdownActive(context)
        protectedCount = Policy.protectedPackages(context).size
        needsVpnPermission = VpnService.prepare(context) != null
        needsNotificationPermission = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        vm.refreshProtectedApps()
    }

    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }

    val vpnPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh()
        vm.ensureGuard()
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh()
    }

    val alerts = buildList {
        // Stopped: the error takes the place of the state's description. While trying, both matter.
        status.error?.takeIf { status.phase.isActive }?.let { add(HomeAlert(it, null, urgent = true, onClick = null)) }
        if (!lockdown) {
            add(
                HomeAlert(stringResource(R.string.home_killswitch_off), stringResource(R.string.home_fix), urgent = true) {
                    vm.reapplyPolicies()
                    refresh()
                },
            )
        }
        if (needsVpnPermission) {
            add(
                HomeAlert(stringResource(R.string.home_vpn_permission), stringResource(R.string.home_allow_tap), urgent = true) {
                    VpnService.prepare(context)?.let { vpnPermission.launch(it) }
                },
            )
        }
        update?.takeIf { it.worthShowing }?.let { info ->
            val latest = info.status.latest
            val priority = info.priority
            if (latest != null && priority != null) {
                add(
                    HomeAlert(
                        stringResource(R.string.home_update, UpdateChecker.priorityLabel(context, priority)),
                        stringResource(R.string.update_download_personal),
                        urgent = priority >= UpdatePriority.CRITICAL,
                        icon = TunnelIcons.Download,
                    ) { vm.openPhoneApps(context) },
                )
            } else {
                // Nothing to download yet: Settings has the details.
                add(
                    HomeAlert(
                        if (info.unreadable.isNotEmpty()) {
                            stringResource(R.string.update_unreadable_title)
                        } else {
                            stringResource(R.string.home_update_upstream)
                        },
                        stringResource(R.string.home_details),
                        urgent = false,
                        icon = TunnelIcons.Download,
                    ) { onOpen(Tab.SETTINGS) },
                )
            }
        }
        if (needsNotificationPermission) {
            add(
                HomeAlert(stringResource(R.string.home_notifications_title), stringResource(R.string.home_notifications), urgent = false) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
            )
        }
    }

    HomeContent(
        status = status,
        server = selected,
        appCount = protectedCount,
        appIcons = apps.orEmpty().take(4).map { it.info },
        lockdown = lockdown,
        alerts = alerts,
        onToggle = vm::toggleConnection,
        onOpen = onOpen,
    )
}

@Composable
fun HomeContent(
    status: TunnelStatus,
    server: StoredServer?,
    appCount: Int,
    appIcons: List<ApplicationInfo>,
    lockdown: Boolean,
    alerts: List<HomeAlert>,
    onToggle: () -> Unit,
    onOpen: (Tab) -> Unit,
) {
    StatusBarIcons(light = true)
    BoxWithConstraints(Modifier.fillMaxSize().background(tl.surface)) {
        val viewport = maxHeight
        // Alerts and short screens get a smaller door, so the button stays in view.
        val compact = alerts.isNotEmpty() || viewport < 660.dp
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            HeroAndSheet(
                viewport = viewport,
                hero = { Hero(status, hasServer = server != null, compact = compact, onToggle = onToggle, onAddServer = { onOpen(Tab.SERVERS) }) },
                sheet = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                            .background(tl.surface),
                    ) {
                        alerts.forEach { AlertRow(it) }
                        ServerSummary(server, connected = status.phase == Phase.CONNECTED) { onOpen(Tab.SERVERS) }
                        Line()
                        AppsSummary(status, appCount, appIcons) { onOpen(Tab.APPS) }
                        if (lockdown) {
                            Line()
                            InfoRow(
                                stringResource(R.string.home_killswitch_on),
                                stringResource(R.string.home_killswitch_on_desc),
                                leading = { RowIcon(TunnelIcons.Shield) },
                            ) { Tick() }
                        }
                    }
                },
            )
        }
    }
}

private val SheetOverlap = 26.dp

/** The hero takes the height the sheet leaves; both scroll together when there is not enough. */
@Composable
private fun HeroAndSheet(viewport: Dp, hero: @Composable () -> Unit, sheet: @Composable () -> Unit) {
    Layout(contents = listOf(hero, sheet)) { (heroes, sheets), constraints ->
        val width = constraints.maxWidth
        val overlap = SheetOverlap.roundToPx()
        val below = sheets.first().measure(Constraints(minWidth = width, maxWidth = width))
        val height = max(viewport.roundToPx() - below.height + overlap, heroes.first().minIntrinsicHeight(width))
        val above = heroes.first().measure(Constraints.fixed(width, height))
        layout(width, height - overlap + below.height) {
            above.place(0, 0)
            below.place(0, height - overlap)
        }
    }
}

@Composable
private fun Hero(status: TunnelStatus, hasServer: Boolean, compact: Boolean, onToggle: () -> Unit, onAddServer: () -> Unit) {
    val phase = status.phase
    val doorHeight = if (compact) 140.dp else 194.dp
    val density = LocalDensity.current
    var floor by remember { mutableIntStateOf(with(density) { 116.dp.roundToPx() }) }
    // Without a server there is nothing to connect to: the button leads to adding one.
    val connectable = hasServer || phase.isActive
    val action = stringResource(
        when {
            !connectable -> R.string.home_add_server
            phase == Phase.CONNECTED -> R.string.home_disconnect
            phase == Phase.CONNECTING -> R.string.home_cancel
            phase == Phase.RECONNECTING -> R.string.home_stop_trying
            else -> R.string.action_connect
        },
    )
    val onClick = if (connectable) onToggle else onAddServer
    Box {
        GateScene(phase, doorHeight, { floor.toFloat() }, Modifier.matchParentSize())
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = Color.White)
                PlaceChip(inside = true, color = Color.White, border = Color.White.copy(alpha = 0.45f))
            }
            Column(
                Modifier
                    .padding(start = 20.dp, end = 20.dp, top = 6.dp)
                    .heightIn(min = if (compact) 96.dp else 112.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                // "Reconnecting…" is long: one size smaller keeps it on one line.
                val title = stringResource(phase.title)
                val base = MaterialTheme.typography.displayLarge
                Text(
                    title,
                    style = if (title.length > 14) base.copy(fontSize = 31.sp, lineHeight = 46.sp) else base,
                    color = Color.White,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    status.error?.takeIf { !phase.isActive }
                        ?: stringResource(if (connectable) phase.description else R.string.error_no_server),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.widthIn(max = 340.dp),
                )
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .heightIn(min = doorHeight + 36.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                // The door itself can be tapped too.
                Box(
                    Modifier
                        .width(DOOR_WIDTH)
                        .height(doorHeight)
                        .clip(ArchShape)
                        .clickable(onClickLabel = action, role = Role.Button, onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    val since = status.connectedSince
                    if (phase == Phase.CONNECTED && since != null) Uptime(since)
                }
            }
            Box(
                Modifier
                    .onSizeChanged { floor = it.height }
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp + SheetOverlap),
            ) {
                ActionButton(phase, action, onClick)
            }
        }
    }
}

/** White on a closed gate; dark glass while connected, so disconnecting is not the loudest thing. */
@Composable
private fun ActionButton(phase: Phase, text: String, onClick: () -> Unit) {
    val connected = phase == Phase.CONNECTED
    val ink = when (phase.mood()) {
        Mood.ON -> Color.White
        Mood.LOCK -> Color(0xFF16242B)
        Mood.WARN -> Color(0xFF6B3500)
    }
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        border = if (connected) BorderStroke(1.5.dp, Color.White.copy(alpha = 0.38f)) else null,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (connected) Color(0xC7032823) else Color.White,
            contentColor = ink,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) { Text(text, style = MaterialTheme.typography.titleMedium, fontSize = 17.sp) }
}

@Composable
private fun Uptime(since: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val seconds = ((now - since) / 1000).coerceAtLeast(0)
    val ink = Color(0xFF0A453E)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 34.dp)) {
        Text(
            String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, fontFeatureSettings = "tnum"),
            color = ink,
            maxLines = 1,
        )
        Text(stringResource(R.string.home_uptime), style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1)
    }
}

@Composable
private fun AlertRow(alert: HomeAlert) {
    val strong = if (alert.urgent) tl.red else tl.amber
    InfoRow(
        alert.title,
        alert.text,
        background = if (alert.urgent) tl.redSoft else tl.amberSoft,
        subtitleColor = tl.ink,
        maxTitleLines = 6,
        onClick = alert.onClick,
        leading = { RowIcon(alert.icon, strong) },
    ) { if (alert.onClick != null) Chevron(strong) }
}

@Composable
private fun ServerSummary(server: StoredServer?, connected: Boolean, onClick: () -> Unit) {
    InfoRow(
        server?.name ?: stringResource(R.string.home_no_server),
        server?.let { ltr("${it.protocol} · ${it.address}") },
        maxTitleLines = 1,
        onClick = onClick,
        leading = { RowIcon(TunnelIcons.Servers) },
    ) {
        // The last ping test's result; meaningless while there is no connection.
        if (connected) Latency(server?.latencyMs?.takeIf { it >= 0 })
        Chevron()
    }
}

@Composable
private fun AppsSummary(status: TunnelStatus, count: Int, icons: List<ApplicationInfo>, onClick: () -> Unit) {
    InfoRow(
        stringResource(R.string.home_protected_count, count),
        stringResource(
            when {
                status.phase == Phase.CONNECTED -> R.string.home_apps_running
                status.appsPaused -> R.string.home_apps_paused
                else -> R.string.home_apps_blocked
            },
        ),
        onClick = onClick,
        leading = { RowIcon(TunnelIcons.Apps) },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-9).dp)) {
            icons.forEach { info ->
                Box(Modifier.background(tl.surface, RoundedCornerShape(10.dp)).border(2.dp, tl.surface, RoundedCornerShape(10.dp)).padding(2.dp)) {
                    AppIcon(info, size = 26.dp)
                }
            }
        }
        Chevron()
    }
}
