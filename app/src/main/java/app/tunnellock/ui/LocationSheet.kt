package app.tunnellock.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.core.geo.LocationMatch
import app.tunnellock.data.SpaceLocation
import app.tunnellock.ui.theme.tl
import app.tunnellock.vpn.LocationCheck
import app.tunnellock.vpn.Phase

@StringRes
fun spaceLocationName(mode: String): Int = when (mode) {
    SpaceLocation.NONE -> R.string.space_location_none
    SpaceLocation.GPS_OFF -> R.string.space_location_gps_off
    else -> R.string.space_location_phone
}

/**
 * What the apps in the secure space learn about where the phone is, and whether that fits the
 * server. Faking a place needs the mock-location app, which can only be the personal copy, so
 * that is in the outer app.
 */
@Composable
fun LocationSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    val mode by vm.store.mockLocation.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val match by vm.locationMatch.collectAsStateWithLifecycle()
    val checking by vm.checkingLocation.collectAsStateWithLifecycle()
    // Reading the location needs a permission; without it the server and the clock are still compared.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.checkLocation() }
    DisposableEffect(Unit) { onDispose { vm.forgetLocationCheck() } }

    TunnelSheet(onDismiss) {
        LocationSheetContent(
            mode = mode,
            match = match,
            checking = checking,
            connected = status.phase == Phase.CONNECTED,
            onMode = {
                vm.forgetLocationCheck()
                vm.setSpaceLocation(it)
            },
            onCheck = {
                if (mode == SpaceLocation.PHONE) permission.launch(Manifest.permission.ACCESS_FINE_LOCATION) else vm.checkLocation()
            },
        )
    }
}

@Composable
fun LocationSheetContent(
    mode: String,
    match: LocationMatch?,
    checking: Boolean,
    connected: Boolean,
    onMode: (String) -> Unit,
    onCheck: () -> Unit,
) {
    Column {
        SheetTitle(stringResource(R.string.settings_mock_location), stringResource(R.string.space_location_hint))
        Choice(mode, SpaceLocation.PHONE, R.string.space_location_phone_desc, onMode)
        Choice(mode, SpaceLocation.NONE, R.string.space_location_none_desc, onMode)
        Choice(mode, SpaceLocation.GPS_OFF, R.string.space_location_gps_off_desc, onMode)
        Line()
        Spacer(Modifier.height(16.dp))
        SheetTitle(stringResource(R.string.location_check_title), stringResource(R.string.location_check_desc))
        if (match != null) Result(match, appsGetLocation = mode == SpaceLocation.PHONE)
        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            if (checking) {
                CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                LineButton(stringResource(R.string.location_check_button), enabled = connected, onClick = onCheck)
            }
        }
        if (!connected) {
            Text(
                stringResource(R.string.location_check_connect_first),
                style = MaterialTheme.typography.bodySmall,
                color = tl.muted,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun Choice(current: String, mode: String, @StringRes text: Int, onMode: (String) -> Unit) {
    val selected = current == mode
    InfoRow(
        stringResource(spaceLocationName(mode)),
        stringResource(text),
        background = if (selected) tl.soft else tl.surface,
        titleColor = if (selected) tl.onSoft else tl.ink,
        subtitleColor = if (selected) tl.onSoft else tl.muted,
        modifier = Modifier.selectable(selected, role = Role.RadioButton) { onMode(mode) },
        leading = { PickDot(selected) },
    )
}

@Composable
private fun Result(match: LocationMatch, appsGetLocation: Boolean) {
    val unknown = stringResource(R.string.location_check_unknown)
    InfoRow(
        stringResource(R.string.location_check_place),
        when {
            !appsGetLocation -> stringResource(R.string.location_check_place_none)
            match.place == null -> stringResource(R.string.location_check_place_missing)
            else -> match.place?.firstOrNull()?.let { countryName(it) } ?: unknown
        },
    )
    InfoRow(stringResource(R.string.location_check_server), match.server?.let { countryName(it) } ?: stringResource(R.string.location_check_server_unknown))
    InfoRow(stringResource(R.string.location_check_zone), match.timeZone?.let { countryName(it) } ?: unknown)
    val agrees = match.agrees ?: return
    NoticeCard(
        text = stringResource(if (agrees) R.string.location_check_ok else R.string.location_check_mismatch),
        kind = if (agrees) NoticeKind.OK else NoticeKind.AMBER,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/** A country's name in the app's language. */
@Composable
fun countryName(code: String): String = LocationCheck.countryName(code, LocalConfiguration.current.locales[0])
