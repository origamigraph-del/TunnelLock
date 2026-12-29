package app.tunnellock.ui

import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.BuildConfig
import app.tunnellock.R
import app.tunnellock.data.UpdateChecker
import app.tunnellock.ui.theme.mood
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.TunnelVpnService
import app.tunnellock.vpn.XrayCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val autoConnect by vm.store.autoConnect.collectAsStateWithLifecycle()
    val pauseWhenDisconnected by vm.store.pauseWhenDisconnected.collectAsStateWithLifecycle()
    val failover by vm.store.failover.collectAsStateWithLifecycle()
    val autoUpdate by vm.store.autoUpdateSubscriptions.collectAsStateWithLifecycle()
    val batterySaving by vm.store.batterySaving.collectAsStateWithLifecycle()
    val xrayVersion by produceState("…") {
        value = withContext(Dispatchers.IO) { XrayCore.version(context) }
    }
    val update by UpdateChecker.info.collectAsStateWithLifecycle()
    var notifyUpdates by remember { mutableStateOf(UpdateChecker.notificationsOn(context)) }
    val mockLocation by vm.store.mockLocation.collectAsStateWithLifecycle()
    var showLocation by remember { mutableStateOf(false) }
    if (showLocation) {
        LocationDialog(
            current = mockLocation,
            onSave = { vm.setMockLocation(it) },
            onDismiss = { showLocation = false },
        )
    }
    var showLogs by remember { mutableStateOf(false) }
    if (showLogs) LogsDialog(onDismiss = { showLogs = false })
    var showHow by remember { mutableStateOf(false) }
    if (showHow) HowDialog(onDismiss = { showHow = false })
    val power = remember { context.getSystemService(PowerManager::class.java) }
    var unrestricted by remember { mutableStateOf(power.isIgnoringBatteryOptimizations(context.packageName)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = power.isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }

    Column(Modifier.fillMaxSize().background(tl.bg)) {
        TabHeader(stringResource(R.string.tab_settings), null, status.phase.mood())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SectionTitle(stringResource(R.string.settings_section_connection))
            Group {
                SwitchRow(
                    stringResource(R.string.settings_auto_connect),
                    stringResource(R.string.settings_auto_connect_desc),
                    autoConnect,
                    onChange = vm::setAutoConnect,
                )
                Line()
                SwitchRow(
                    stringResource(R.string.settings_failover),
                    stringResource(R.string.settings_failover_desc),
                    failover,
                    onChange = vm::setFailover,
                )
                Line()
                SwitchRow(
                    stringResource(R.string.settings_auto_update),
                    stringResource(R.string.settings_auto_update_desc),
                    autoUpdate,
                    onChange = vm::setAutoUpdateSubscriptions,
                )
            }

            SectionTitle(stringResource(R.string.settings_section_protection))
            Group {
                SwitchRow(
                    stringResource(R.string.settings_pause),
                    stringResource(R.string.settings_pause_desc),
                    pauseWhenDisconnected,
                    onChange = vm::setPauseWhenDisconnected,
                )
                Line()
                InfoRow(
                    stringResource(R.string.settings_mock_location),
                    stringResource(
                        if (mockLocation == TunnelVpnService.MOCK_BLOCKED) R.string.settings_mock_location_none else R.string.settings_mock_location_real,
                    ),
                    onClick = { showLocation = true },
                ) { Chevron() }
                Line()
                InfoRow(
                    stringResource(R.string.settings_reapply),
                    stringResource(R.string.settings_reapply_desc),
                    onClick = { vm.reapplyPolicies() },
                ) { Chevron() }
            }

            SectionTitle(stringResource(R.string.settings_section_battery))
            Group {
                InfoRow(
                    stringResource(R.string.settings_battery),
                    stringResource(if (unrestricted) R.string.settings_battery_on else R.string.settings_battery_off),
                    subtitleColor = if (unrestricted) tl.muted else tl.amber,
                    onClick = { openBatterySettings(context, unrestricted) },
                ) { if (unrestricted) Tick() else Chevron(tl.amber) }
                Line()
                SwitchRow(
                    stringResource(R.string.settings_battery_saving),
                    stringResource(R.string.settings_battery_saving_desc),
                    batterySaving,
                    onChange = vm::setBatterySaving,
                )
            }

            SectionTitle(stringResource(R.string.settings_section_app))
            Group {
                if (Build.VERSION.SDK_INT >= 33) {
                    InfoRow(stringResource(R.string.settings_language), null) { LanguagePicker(context) }
                    Line()
                }
                InfoRow(stringResource(R.string.settings_updates), updateSummary(context, update)) {
                    if (UpdateChecker.available) {
                        RowButton(stringResource(R.string.settings_updates_check)) { vm.checkUpdates() }
                    }
                }
                update?.takeIf { it.status.pending.isNotEmpty() || it.unreadable.isNotEmpty() || it.status.upstream.isNotEmpty() }?.let { info ->
                    UpdateCard(
                        info,
                        inSecureSpace = true,
                        onOpenPersonal = { vm.openPhoneApps(context) },
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                    )
                }
                Line()
                SwitchRow(
                    stringResource(R.string.settings_updates_notify),
                    stringResource(R.string.settings_updates_notify_desc),
                    notifyUpdates,
                ) {
                    notifyUpdates = it
                    UpdateChecker.setNotificationsOn(context, it)
                }
                Line()
                InfoRow(
                    stringResource(R.string.settings_unknown_sources),
                    stringResource(R.string.settings_unknown_sources_desc),
                    onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                        )
                    },
                ) { Chevron() }
                Line()
                InfoRow(
                    stringResource(R.string.settings_logs),
                    stringResource(R.string.settings_logs_desc),
                    onClick = { showLogs = true },
                ) { Chevron() }
                Line()
                InfoRow(stringResource(R.string.settings_how_title), null, onClick = { showHow = true }) { Chevron() }
            }
            Text(
                ltr("TunnelLock ${BuildConfig.VERSION_NAME}\n$xrayVersion"),
                style = MaterialTheme.typography.bodySmall,
                color = tl.muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(20.dp),
            )
        }
    }
}

@Composable
private fun LanguagePicker(context: Context) {
    val current = LocalConfiguration.current.locales[0].language
    Row(Modifier.background(tl.bg, RoundedCornerShape(14.dp)).padding(3.dp)) {
        listOf("fa" to "فارسی", "en" to "English").forEach { (tag, name) ->
            val on = if (tag == "en") current == "en" else current != "en"
            Box(
                Modifier
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (on) tl.brand else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { setLanguage(context, tag) }
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text(name, style = MaterialTheme.typography.titleSmall, color = if (on) tl.onBrand else tl.muted) }
        }
    }
}

private fun updateSummary(context: Context, info: UpdateChecker.Info?): String {
    if (!UpdateChecker.available) return context.getString(R.string.settings_updates_unavailable)
    if (info == null) return context.getString(R.string.settings_updates_never)
    val latest = info.status.latest
    val priority = info.priority
    val state = if (latest != null && priority != null) {
        context.getString(R.string.settings_updates_available, latest.name, UpdateChecker.priorityLabel(context, priority))
    } else {
        context.getString(R.string.settings_updates_current)
    }
    val checked = DateUtils.getRelativeTimeSpanString(info.checkedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    return state + "\n" + context.getString(R.string.settings_updates_checked, checked)
}

/**
 * Asks Android to stop limiting TunnelLock to save battery (some phones, Samsung
 * especially, otherwise put apps to sleep). If already allowed, opens the list.
 */
private fun openBatterySettings(context: Context, unrestricted: Boolean) {
    val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    runCatching { context.startActivity(if (unrestricted) list else request) }
        .onFailure { runCatching { context.startActivity(list) } }
}

@Composable
private fun HowDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_how_title)) },
        text = {
            Text(
                stringResource(R.string.settings_how_body),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_close)) } },
    )
}

@Composable
private fun LocationDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // Two modes in the secure space: real location, or none. Faking a location needs the
    // mock-location app, which can only be the personal copy, so that lives in the outer app.
    var blocked by remember { mutableStateOf(current == TunnelVpnService.MOCK_BLOCKED) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_mock_location)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.mock_secure_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModeRow(selected = !blocked, R.string.mock_mode_real) { blocked = false }
                ModeRow(selected = blocked, R.string.mock_mode_blocked) { blocked = true }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(if (blocked) TunnelVpnService.MOCK_BLOCKED else "")
                    onDismiss()
                },
            ) { Text(stringResource(R.string.dialog_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun ModeRow(selected: Boolean, label: Int, onPick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onPick)
            .heightIn(min = 52.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PickDot(selected)
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = tl.ink)
    }
}

private fun setLanguage(context: Context, tag: String) {
    if (Build.VERSION.SDK_INT >= 33) {
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
    }
}
