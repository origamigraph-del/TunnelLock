package app.tunnellock.ui

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.CrossProfileApps
import android.net.Uri
import android.os.Build
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.TunnelLockApp
import app.tunnellock.core.parser.LinkExtractor
import app.tunnellock.data.UpdateChecker
import app.tunnellock.strict.PhoneApp
import app.tunnellock.strict.PhoneApps
import app.tunnellock.strict.Policy
import app.tunnellock.strict.ShareLinkActivity
import app.tunnellock.tile.ToggleTileService
import app.tunnellock.ui.theme.Mood
import app.tunnellock.ui.theme.StatusBarIcons
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.tl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shown in the personal profile. Before the secure space exists it creates it;
 * afterwards it opens it and is where apps are picked to be added to it (only
 * the personal side can see the phone's apps).
 */
@Composable
fun SetupScreen() {
    val context = LocalContext.current
    val crossProfile = remember { context.getSystemService(CrossProfileApps::class.java) }
    var secureSpaces by remember { mutableStateOf(crossProfile.targetUserProfiles) }

    LifecycleResumeEffect(Unit) {
        secureSpaces = crossProfile.targetUserProfiles
        onPauseOrDispose { }
    }

    val space = secureSpaces.firstOrNull()
    if (space == null) {
        CreateSecureSpace(onCreated = { secureSpaces = crossProfile.targetUserProfiles })
    } else {
        PersonalSide(space)
    }
}

@Composable
private fun CreateSecureSpace(onCreated: () -> Unit) {
    val context = LocalContext.current
    var canCreate by remember { mutableStateOf(Policy.canCreateProfile(context)) }
    var waiting by remember { mutableStateOf(false) }
    var launchError by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        canCreate = Policy.canCreateProfile(context)
        onPauseOrDispose { }
    }

    val provision = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        onCreated()
        waiting = result.resultCode == Activity.RESULT_OK
    }

    WelcomePage(
        canCreate = canCreate,
        waiting = waiting,
        launchError = launchError,
        onCreate = {
            launchError = false
            try {
                provision.launch(Policy.provisioningIntent(context))
            } catch (e: Exception) {
                launchError = true
            }
        },
    )
}

@Composable
fun WelcomePage(canCreate: Boolean, waiting: Boolean, launchError: Boolean, onCreate: () -> Unit) {
    StatusBarIcons(light = true)
    Column(Modifier.fillMaxSize().background(tl.bg).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().closedGate(Mood.ON, doorWidth = 108.dp, doorHeight = 128.dp, floor = 20.dp)) {
            Spacer(Modifier.statusBarsPadding().height(228.dp))
            Spacer(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(22.dp)
                    .background(tl.bg, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)),
            )
        }
        Column(
            Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.setup_intro), style = MaterialTheme.typography.bodyLarge, color = tl.muted)
            Step(1, stringResource(R.string.setup_step1), stringResource(R.string.setup_step1_desc))
            Step(2, stringResource(R.string.setup_step2), stringResource(R.string.setup_step2_desc))
            Step(3, stringResource(R.string.setup_step3), stringResource(R.string.setup_step3_desc))
            Spacer(Modifier.height(4.dp))
            when {
                waiting -> Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(stringResource(R.string.setup_waiting), style = MaterialTheme.typography.bodyLarge)
                }

                canCreate -> {
                    BigButton(stringResource(R.string.setup_create), Modifier.fillMaxWidth(), onClick = onCreate)
                    Text(
                        stringResource(R.string.setup_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = tl.muted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                else -> NoticeCard(
                    title = stringResource(R.string.setup_cannot_create),
                    text = stringResource(R.string.setup_cannot_create_desc),
                    kind = NoticeKind.RED,
                )
            }
            if (launchError) NoticeCard(stringResource(R.string.setup_provisioning_missing), kind = NoticeKind.RED)
        }
    }
}

@Composable
private fun Step(number: Int, title: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier
                .size(30.dp)
                .background(tl.soft, RoundedCornerShape(topStart = 15.dp, topEnd = 15.dp, bottomStart = 4.dp, bottomEnd = 4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.number, number),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.ExtraBold,
                color = tl.onSoft,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = tl.muted)
        }
    }
}

private enum class PersonalPage { HUB, PICK, OUTSIDE, LINK, LOCATION }

/** The personal side once the secure space exists: a hub and its pages. */
@Composable
private fun PersonalSide(space: UserHandle) {
    val context = LocalContext.current
    val crossProfile = remember { context.getSystemService(CrossProfileApps::class.java) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(PersonalPage.HUB) }
    var apps by remember { mutableStateOf<List<PhoneApp>?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LifecycleResumeEffect(Unit) {
        reload++
        onPauseOrDispose { }
    }
    LaunchedEffect(reload) {
        apps = withContext(Dispatchers.IO) { PhoneApps.list(context) }
        // Updates are installed from here: check when opened (at most every 10 minutes).
        UpdateChecker.checkIfDue(context, notify = false, maxAgeMs = 10 * 60_000L)
    }
    val update by UpdateChecker.info.collectAsStateWithLifecycle()
    // "Work apps" paused: nothing in the secure space runs, TunnelLock included.
    val spacePaused = remember(reload) {
        runCatching { context.getSystemService(UserManager::class.java).isQuietModeEnabled(space) }.getOrDefault(false)
    }
    val sendFailed = stringResource(R.string.hub_send_failed)
    val tileAdded = stringResource(R.string.hub_tile_added)
    var tileOn by remember { mutableStateOf(ToggleTileService.isEnabled(context)) }
    var showLogs by remember { mutableStateOf(false) }
    if (showLogs) LogsDialog(onDismiss = { showLogs = false })
    val mock by (context.applicationContext as TunnelLockApp).store.mockLocation.collectAsStateWithLifecycle()
    // Copies left outside have no protection: one wrong tap and the real IP is out.
    val outside = apps.orEmpty().filter { it.inSecureSpace && it.packageName != PhoneApps.PROBE_PACKAGE }

    BackHandler(enabled = page != PersonalPage.HUB) { page = PersonalPage.HUB }
    val toHub = { page = PersonalPage.HUB }

    Box(Modifier.fillMaxSize().background(tl.bg)) {
        when (page) {
            PersonalPage.HUB -> HubPage(
                paused = spacePaused,
                update = update?.takeIf { it.status.pending.isNotEmpty() || it.status.upstream.isNotEmpty() },
                outsideCount = outside.size,
                insideCount = apps?.count { it.inSecureSpace },
                mockOn = mock.isNotBlank(),
                tileOn = tileOn,
                onEnter = { crossProfile.startMainActivity(ComponentName(context, MainActivity::class.java), space) },
                onPick = { page = PersonalPage.PICK },
                onOutside = { page = PersonalPage.OUTSIDE },
                onLink = { page = PersonalPage.LINK },
                onLocation = { page = PersonalPage.LOCATION },
                onTile = { on ->
                    ToggleTileService.setEnabled(context, on)
                    tileOn = on
                    if (on && Build.VERSION.SDK_INT >= 33) {
                        ToggleTileService.requestAdd(context) { added ->
                            if (added) scope.launch { snackbar.showSnackbar(tileAdded) }
                        }
                    }
                },
                // The personal side has its own log (the hand-over happens here).
                onLogs = { showLogs = true },
            )

            PersonalPage.PICK -> PickAppsPage(
                apps = apps,
                onBack = toHub,
                onAdd = { chosen ->
                    when (val result = PhoneApps.send(context, space, chosen)) {
                        is PhoneApps.SendResult.Failed -> {
                            scope.launch { snackbar.showSnackbar(String.format(sendFailed, result.reason)) }
                            false
                        }
                        else -> true
                    }
                },
            )

            PersonalPage.OUTSIDE -> OutsidePage(outside, toHub) { removeOutsideCopy(context, it) }
            PersonalPage.LINK -> OpenLinkPage(toHub)
            PersonalPage.LOCATION -> FakeLocationPage(toHub)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 80.dp))
    }
}

@Composable
fun HubPage(
    paused: Boolean,
    update: UpdateChecker.Info?,
    outsideCount: Int,
    insideCount: Int?,
    mockOn: Boolean,
    tileOn: Boolean,
    onEnter: () -> Unit,
    onPick: () -> Unit,
    onOutside: () -> Unit,
    onLink: () -> Unit,
    onLocation: () -> Unit,
    onTile: (Boolean) -> Unit,
    onLogs: () -> Unit,
) {
    StatusBarIcons(light = tl.dark)
    val margin = Modifier.padding(horizontal = 20.dp)
    Column(
        Modifier.fillMaxSize().background(tl.bg).verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            PlaceChip(inside = false, color = tl.muted, border = tl.track)
        }
        if (paused) {
            NoticeCard(
                title = stringResource(R.string.hub_space_paused_title),
                text = stringResource(R.string.hub_space_paused),
                kind = NoticeKind.RED,
                modifier = margin,
            )
        }
        EnterCard(margin, onEnter)
        if (update != null) UpdateCard(update, inSecureSpace = false, modifier = margin)
        if (outsideCount > 0) {
            NoticeCard(
                title = stringResource(R.string.hub_outside_title, outsideCount),
                text = stringResource(R.string.hub_outside_body),
                action = stringResource(R.string.hub_outside_open),
                onAction = onOutside,
                modifier = margin,
            )
        }
        Group(Modifier.padding(bottom = 20.dp)) {
            InfoRow(
                stringResource(R.string.hub_apps_title),
                insideCount?.let { stringResource(R.string.hub_apps_count, it) },
                onClick = onPick,
                leading = { RowIcon(TunnelIcons.Apps) },
            ) { Chevron() }
            Line()
            InfoRow(
                stringResource(R.string.hub_mock_title),
                stringResource(if (mockOn) R.string.hub_mock_on else R.string.hub_mock_off),
                subtitleColor = if (mockOn) tl.brand else tl.muted,
                onClick = onLocation,
                leading = { RowIcon(TunnelIcons.Pin) },
            ) { Chevron() }
            Line()
            InfoRow(
                stringResource(R.string.hub_open_link_title),
                stringResource(R.string.hub_open_link_desc),
                onClick = onLink,
                leading = { RowIcon(TunnelIcons.Open) },
            ) { Chevron() }
            Line()
            SwitchRow(
                stringResource(R.string.hub_tile),
                stringResource(R.string.hub_tile_desc),
                checked = tileOn,
                leading = { RowIcon(TunnelIcons.Tile) },
                onChange = onTile,
            )
            Line()
            InfoRow(
                stringResource(R.string.settings_logs),
                stringResource(R.string.settings_logs_desc),
                onClick = onLogs,
                leading = { RowIcon(TunnelIcons.Log) },
            ) { Chevron() }
        }
    }
}

/** The way into the secure space. */
@Composable
private fun EnterCard(modifier: Modifier, onEnter: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.setup_open), onClick = onEnter)
            .closedGate(Mood.LOCK, doorWidth = 108.dp, doorHeight = 128.dp, fromEnd = 74.dp)
            .heightIn(min = 200.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 18.dp, bottom = 20.dp, end = 20.dp).heightIn(min = 162.dp)) {
            Text(stringResource(R.string.hub_ready), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Text(
                stringResource(R.string.hub_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                // Clear of the door.
                modifier = Modifier.padding(end = 116.dp, bottom = 14.dp),
            )
            Spacer(Modifier.weight(1f, fill = true))
            Row(
                Modifier
                    .background(Color.White, RoundedCornerShape(14.dp))
                    .heightIn(min = 46.dp)
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val ink = Color(0xFF26363E)
                Icon(TunnelIcons.Case, contentDescription = null, tint = ink, modifier = Modifier.size(19.dp))
                Text(stringResource(R.string.setup_open), style = MaterialTheme.typography.labelLarge, color = ink)
            }
        }
    }
}

/** [onAdd] returns whether the hand-over worked; the choice is kept when it did not. */
@Composable
fun PickAppsPage(apps: List<PhoneApp>?, onBack: () -> Unit, onAdd: (List<PhoneApp>) -> Boolean) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    Page(
        header = { BackHeader(stringResource(R.string.hub_apps_title), onBack = onBack) },
        bottom = {
            if (selected.isNotEmpty()) {
                BottomBar {
                    BigButton(stringResource(R.string.hub_add_selected, selected.size), Modifier.weight(1f)) {
                        if (onAdd(apps.orEmpty().filter { it.packageName in selected })) selected = emptySet()
                    }
                }
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "search") {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        leadingIcon = { Icon(TunnelIcons.Search, contentDescription = null, modifier = Modifier.size(21.dp)) },
                        placeholder = { Text(stringResource(R.string.apps_search)) },
                        shape = RoundedCornerShape(16.dp),
                        colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(R.string.hub_apps_hint), style = MaterialTheme.typography.bodySmall, color = tl.muted)
                }
            }
            if (apps == null) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
            } else {
                val shown = apps.filter {
                    query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
                }
                item(key = "line") { Line() }
                items(shown, key = { it.packageName }) { app ->
                    PickRow(app, checked = app.packageName in selected) { on ->
                        selected = if (on) selected + app.packageName else selected - app.packageName
                    }
                }
            }
        }
    }
}

@Composable
private fun PickRow(app: PhoneApp, checked: Boolean, onChange: (Boolean) -> Unit) {
    val note = when {
        app.inSecureSpace -> stringResource(R.string.hub_in_space)
        app.system -> stringResource(R.string.hub_system_app)
        else -> null
    }
    Column {
        InfoRow(
            app.label,
            note,
            maxTitleLines = 1,
            background = if (checked) tl.soft else tl.surface,
            titleColor = if (checked) tl.onSoft else tl.ink,
            subtitleColor = if (checked) tl.onSoft else tl.muted,
            modifier = if (app.inSecureSpace) Modifier else Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
            leading = { AppIcon(app.info) },
        ) { if (app.inSecureSpace) Tick() else Checkbox(checked = checked, onCheckedChange = null) }
        Line()
    }
}

/**
 * Uninstalls the personal copy only (the copy in the secure space is another
 * user's and stays). Preinstalled apps cannot be uninstalled: their settings
 * page offers "Disable".
 */
@Composable
fun OutsidePage(apps: List<PhoneApp>, onBack: () -> Unit, onRemove: (PhoneApp) -> Unit) {
    Page(header = { BackHeader(stringResource(R.string.outside_title), onBack = onBack) }) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (apps.isEmpty()) {
                NoticeCard(stringResource(R.string.outside_none), kind = NoticeKind.OK, modifier = Modifier.padding(horizontal = 20.dp))
                return@Column
            }
            NoticeCard(
                title = stringResource(R.string.outside_warning),
                text = stringResource(R.string.outside_warning_desc),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Group {
                apps.forEachIndexed { i, app ->
                    if (i > 0) Line()
                    InfoRow(
                        app.label,
                        stringResource(if (app.system) R.string.outside_system else R.string.hub_in_space),
                        maxTitleLines = 1,
                        leading = { AppIcon(app.info) },
                    ) {
                        RowButton(
                            stringResource(if (app.system) R.string.hub_outside_disable else R.string.hub_outside_remove),
                            container = tl.redSoft,
                            content = tl.red,
                        ) { onRemove(app) }
                    }
                }
            }
            Text(
                stringResource(R.string.outside_note),
                style = MaterialTheme.typography.bodyMedium,
                color = tl.muted,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
fun OpenLinkPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var link by rememberSaveable { mutableStateOf("") }
    Page(header = { BackHeader(stringResource(R.string.hub_open_link_title), onBack = onBack) }) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.hub_open_link_hint), style = MaterialTheme.typography.bodyLarge, color = tl.muted)
            OutlinedTextField(
                value = link,
                onValueChange = { link = it },
                singleLine = true,
                label = { Text(stringResource(R.string.hub_open_link_field)) },
                placeholder = { Text("https://", style = LtrInput) },
                textStyle = MaterialTheme.typography.bodyLarge.merge(LtrInput),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = fieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
            BigButton(
                stringResource(R.string.hub_open_link_button),
                Modifier.fillMaxWidth(),
                icon = TunnelIcons.Open,
                enabled = LinkExtractor.firstUrl(link) != null,
            ) {
                val url = LinkExtractor.firstUrl(link)
                val activity = context as? Activity
                if (url != null && activity != null) {
                    ShareLinkActivity.open(activity, url)
                    link = ""
                }
            }
            Text(stringResource(R.string.hub_open_link_share), style = MaterialTheme.typography.bodySmall, color = tl.muted)
        }
    }
}

/** Links and coordinates are typed left to right in both languages. */
val LtrInput = TextStyle(textDirection = TextDirection.Ltr)

private fun removeOutsideCopy(context: Context, app: PhoneApp) {
    val uri = Uri.parse("package:${app.packageName}")
    val intent = if (app.system) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri) else Intent(Intent.ACTION_DELETE, uri)
    runCatching { context.startActivity(intent) }
}
