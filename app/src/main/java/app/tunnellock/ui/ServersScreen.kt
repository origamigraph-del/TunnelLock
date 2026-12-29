package app.tunnellock.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tunnellock.R
import app.tunnellock.core.model.Protocol
import app.tunnellock.data.StoredServer
import app.tunnellock.data.Subscription
import app.tunnellock.data.SubscriptionUsage
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.mood
import app.tunnellock.ui.theme.tl
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.Locale

@Composable
fun ServersScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val servers by vm.store.servers.collectAsStateWithLifecycle()
    val subscriptions by vm.store.subscriptions.collectAsStateWithLifecycle()
    val selectedId by vm.store.selectedId.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val updating by vm.updating.collectAsStateWithLifecycle()
    val loginRequest by vm.loginRequest.collectAsStateWithLifecycle()
    val sshForm by vm.sshForm.collectAsStateWithLifecycle()

    var showAdd by remember { mutableStateOf(false) }
    var showPaste by remember { mutableStateOf(false) }
    var showSubscription by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<StoredServer?>(null) }
    var subMenuFor by remember { mutableStateOf<Subscription?>(null) }
    var toDelete by remember { mutableStateOf<StoredServer?>(null) }
    var subToDelete by remember { mutableStateOf<Subscription?>(null) }

    // An AmneziaVPN key is a series of codes: the scanner opens again until all are read.
    var scanMore by remember { mutableStateOf<String?>(null) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        scanMore = result.contents?.let(vm::importQr)
    }
    LaunchedEffect(scanMore) {
        scanMore?.let { prompt ->
            scanMore = null
            scanner.launch(scanOptions(prompt))
        }
    }
    // Config files have no reliable MIME type, so any file can be picked.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importFile)
    }

    Box(Modifier.fillMaxSize().background(tl.bg)) {
        Column(Modifier.fillMaxSize()) {
            val count = stringResource(R.string.servers_count, servers.size)
            TabHeader(
                title = stringResource(R.string.tab_servers),
                subtitle = if (subscriptions.isEmpty()) {
                    count
                } else {
                    count + " · " + stringResource(R.string.servers_subscription_count, subscriptions.size)
                },
                mood = status.phase.mood(),
            ) {
                if (servers.isNotEmpty()) {
                    GlassButton(stringResource(R.string.servers_test), TunnelIcons.Pulse, enabled = !testing, onClick = vm::testAll)
                }
            }
            if (testing) LinearProgressIndicator(Modifier.fillMaxWidth(), color = tl.brand, trackColor = tl.line)
            if (servers.isEmpty() && subscriptions.isEmpty()) {
                EmptyNote(stringResource(R.string.servers_empty))
            } else {
                // Room at the end so the add button never covers the last row.
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 100.dp)) {
                    val known = subscriptions.map { it.id }.toSet()
                    subscriptions.forEach { sub ->
                        item(key = "sub-" + sub.id) {
                            Column(Modifier.background(tl.surface)) {
                                Line()
                                SubscriptionRow(
                                    sub,
                                    busy = sub.id in updating,
                                    onUpdate = { vm.updateSubscription(sub) },
                                    onMenu = { subMenuFor = sub },
                                )
                                Line()
                            }
                        }
                        serverRows(servers.filter { it.subscriptionId == sub.id }, selectedId, vm::select) { menuFor = it }
                        item(key = "end-" + sub.id) { Spacer(Modifier.height(14.dp)) }
                    }
                    val manual = servers.filter { it.subscriptionId !in known }
                    if (manual.isNotEmpty()) {
                        if (subscriptions.isNotEmpty()) {
                            item(key = "manual") { SectionTitle(stringResource(R.string.servers_manual)) }
                        }
                        item(key = "manual-line") { Line() }
                        serverRows(manual, selectedId, vm::select) { menuFor = it }
                    }
                }
            }
        }
        AddButton(stringResource(R.string.servers_add), Modifier.align(Alignment.BottomEnd)) { showAdd = true }
    }

    if (showAdd) {
        AddServerSheet(
            onDismiss = { showAdd = false },
            onPaste = {
                val text = clipboardText(context)
                if (text.isNullOrBlank()) showPaste = true else vm.importText(text)
            },
            onScan = {
                vm.startQr()
                scanner.launch(scanOptions(""))
            },
            onSubscription = { showSubscription = true },
            onFile = { filePicker.launch(arrayOf("*/*")) },
            onSsh = vm::newSsh,
            onText = { showPaste = true },
        )
    }
    menuFor?.let { server ->
        val edit: (() -> Unit)? = when (server.protocol) {
            Protocol.OPENVPN.label -> { { vm.editLogin(server) } }
            Protocol.SSH.label -> { { vm.editSsh(server) } }
            else -> null
        }
        MenuSheet(
            title = server.name,
            subtitle = ltr("${server.protocol} · ${server.address}"),
            onEdit = edit,
            onDelete = { toDelete = server },
            onDismiss = { menuFor = null },
        )
    }
    subMenuFor?.let { sub ->
        MenuSheet(
            title = sub.name,
            subtitle = ltr(sub.url),
            onEdit = null,
            onDelete = { subToDelete = sub },
            onDismiss = { subMenuFor = null },
        )
    }
    if (showPaste) {
        PasteDialog(onDismiss = { showPaste = false }, onImport = {
            vm.importText(it)
            showPaste = false
        })
    }
    if (showSubscription) {
        SubscriptionDialog(onDismiss = { showSubscription = false }, onAdd = { name, url ->
            vm.addSubscription(name, url)
            showSubscription = false
        })
    }
    sshForm?.let { form ->
        SshServerDialog(initial = form, onDismiss = vm::dismissSsh, onSave = vm::saveSsh)
    }
    loginRequest?.let { request ->
        OpenVpnLoginDialog(
            request = request,
            onDismiss = vm::dismissLogin,
            onSave = { name, user, password, key -> vm.submitLogin(request, name, user, password, key) },
        )
    }
    toDelete?.let { server ->
        ConfirmDialog(
            text = stringResource(R.string.servers_delete_confirm, server.name),
            onDismiss = { toDelete = null },
            onConfirm = {
                vm.delete(server)
                toDelete = null
            },
        )
    }
    subToDelete?.let { sub ->
        ConfirmDialog(
            text = stringResource(R.string.servers_delete_subscription_confirm, sub.name),
            onDismiss = { subToDelete = null },
            onConfirm = {
                vm.deleteSubscription(sub)
                subToDelete = null
            },
        )
    }
}

private fun LazyListScope.serverRows(
    servers: List<StoredServer>,
    selectedId: String?,
    onSelect: (StoredServer) -> Unit,
    onMenu: (StoredServer) -> Unit,
) = items(servers, key = { it.id }) { server ->
    Column(Modifier.background(tl.surface)) {
        ServerRow(server, selected = server.id == selectedId, onClick = { onSelect(server) }, onMenu = { onMenu(server) })
        Line()
    }
}

private fun clipboardText(context: Context): String? {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val clip = clipboard.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    return clip.getItemAt(0).coerceToText(context)?.toString()
}

@Composable
fun EmptyNote(text: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = tl.muted)
    }
}

/** The floating "add" button of a list. */
@Composable
fun AddButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        // This button hides its text from screen readers, so the icon carries the name.
        icon = { Icon(TunnelIcons.Plus, contentDescription = text, modifier = Modifier.size(22.dp)) },
        text = { Text(text, style = MaterialTheme.typography.titleMedium) },
        shape = RoundedCornerShape(18.dp),
        containerColor = tl.brand,
        contentColor = tl.onBrand,
        modifier = modifier.padding(20.dp),
    )
}

/** The picked one is filled, the others are rings. */
@Composable
fun PickDot(selected: Boolean) {
    Spacer(
        Modifier
            .size(22.dp)
            .border(if (selected) 7.dp else 2.dp, if (selected) tl.brand else tl.muted, CircleShape),
    )
}

@Composable
private fun ServerRow(server: StoredServer, selected: Boolean, onClick: () -> Unit, onMenu: () -> Unit) {
    val quiet = if (selected) tl.onSoft else tl.muted
    Row(
        Modifier.fillMaxWidth().background(if (selected) tl.soft else tl.surface).padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .selectable(selected, role = Role.RadioButton, onClick = onClick)
                .heightIn(min = 64.dp)
                .padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PickDot(selected)
            Column(Modifier.weight(1f)) {
                Text(
                    server.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) tl.onSoft else tl.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    ltr("${server.protocol} · ${server.address}"),
                    style = MaterialTheme.typography.bodySmall,
                    color = quiet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Latency(server.latencyMs)
        }
        IconButton(onClick = onMenu) {
            Icon(TunnelIcons.More, contentDescription = stringResource(R.string.servers_options, server.name), tint = quiet)
        }
    }
}

@Composable
private fun usageText(usage: SubscriptionUsage): String {
    val used = gigabytes(usage.usedBytes)
    val volume = if (usage.totalBytes > 0) {
        stringResource(R.string.sub_usage_of, used, gigabytes(usage.totalBytes))
    } else {
        stringResource(R.string.sub_usage_unlimited, used)
    }
    if (usage.expiresAt <= 0) return volume
    val days = ((usage.expiresAt * 1000 - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0)
    return volume + " · " + stringResource(R.string.sub_days_left, days)
}

private fun gigabytes(bytes: Long) = ltr(String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0))

@Composable
private fun SubscriptionRow(sub: Subscription, busy: Boolean, onUpdate: () -> Unit, onMenu: () -> Unit) {
    val usage = sub.usage
    Column(Modifier.padding(start = 20.dp, end = 6.dp, top = 8.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(sub.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (usage != null) usageText(usage) else ltr(sub.url),
                    style = MaterialTheme.typography.bodySmall,
                    color = tl.muted,
                    maxLines = if (usage != null) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (busy) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            } else {
                IconButton(onClick = onUpdate) {
                    Icon(TunnelIcons.Refresh, contentDescription = stringResource(R.string.servers_update), tint = tl.brand)
                }
            }
            IconButton(onClick = onMenu) {
                Icon(TunnelIcons.More, contentDescription = stringResource(R.string.servers_options, sub.name), tint = tl.muted)
            }
        }
        if (usage != null && usage.totalBytes > 0) {
            val used = (usage.usedBytes.toFloat() / usage.totalBytes).coerceIn(0f, 1f)
            Box(Modifier.padding(end = 14.dp, top = 6.dp).fillMaxWidth().height(6.dp).background(tl.line, CircleShape)) {
                // Nearly used up: say so with the colour too.
                Box(Modifier.fillMaxWidth(used).height(6.dp).background(if (used > 0.9f) tl.amber else tl.brand, CircleShape))
            }
        }
    }
}

@Composable
private fun AddServerSheet(
    onDismiss: () -> Unit,
    onPaste: () -> Unit,
    onScan: () -> Unit,
    onSubscription: () -> Unit,
    onFile: () -> Unit,
    onSsh: () -> Unit,
    onText: () -> Unit,
) {
    TunnelSheet(onDismiss) {
        val pick = { action: () -> Unit ->
            onDismiss()
            action()
        }
        SheetTitle(stringResource(R.string.servers_add))
        BigButton(
            stringResource(R.string.servers_paste),
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            icon = TunnelIcons.Clipboard,
        ) { pick(onPaste) }
        Text(
            stringResource(R.string.servers_paste_hint),
            style = MaterialTheme.typography.bodySmall,
            color = tl.muted,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        SheetRow(TunnelIcons.Qr, stringResource(R.string.servers_scan), stringResource(R.string.servers_scan_hint)) { pick(onScan) }
        SheetRow(TunnelIcons.Link, stringResource(R.string.servers_subscription), stringResource(R.string.servers_subscription_hint)) {
            pick(onSubscription)
        }
        SheetRow(TunnelIcons.File, stringResource(R.string.servers_file), stringResource(R.string.servers_file_hint)) { pick(onFile) }
        SheetRow(TunnelIcons.Terminal, stringResource(R.string.servers_ssh), stringResource(R.string.servers_ssh_hint)) { pick(onSsh) }
        SheetRow(TunnelIcons.Text, stringResource(R.string.servers_text), stringResource(R.string.servers_text_hint)) { pick(onText) }
    }
}

private fun scanOptions(prompt: String) = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setBeepEnabled(false)
    .setOrientationLocked(false)
    .setPrompt(prompt)

@Composable
private fun SheetRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) =
    InfoRow(title, subtitle, onClick = onClick, leading = { RowIcon(icon) })

@Composable
private fun MenuSheet(title: String, subtitle: String, onEdit: (() -> Unit)?, onDelete: () -> Unit, onDismiss: () -> Unit) {
    TunnelSheet(onDismiss) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = tl.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (onEdit != null) {
            Line()
            InfoRow(stringResource(R.string.ovpn_edit_login), null, leading = { RowIcon(TunnelIcons.Edit, tl.ink) }, onClick = {
                onDismiss()
                onEdit()
            })
        }
        Line()
        InfoRow(
            stringResource(R.string.dialog_delete),
            null,
            titleColor = tl.red,
            leading = { RowIcon(TunnelIcons.Trash, tl.red) },
            onClick = {
                onDismiss()
                onDelete()
            },
        )
    }
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_paste_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                minLines = 4,
                maxLines = 10,
                placeholder = { Text(stringResource(R.string.dialog_paste_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onImport(text) }) { Text(stringResource(R.string.dialog_import)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun SubscriptionDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dialog_sub_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dialog_sub_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dialog_sub_url)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(name, url) }, enabled = url.startsWith("http")) {
                Text(stringResource(R.string.dialog_add))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun OpenVpnLoginDialog(
    request: LoginRequest,
    onDismiss: () -> Unit,
    onSave: (name: String, username: String, password: String, keyPassword: String) -> Unit,
) {
    val existing = request.server
    var name by remember(request) { mutableStateOf(request.name) }
    var username by remember(request) { mutableStateOf(existing?.username.orEmpty()) }
    var password by remember(request) { mutableStateOf(existing?.password.orEmpty()) }
    var keyPassword by remember(request) { mutableStateOf(existing?.keyPassword.orEmpty()) }
    val ready = (!request.needsUser || username.isNotBlank() && password.isNotEmpty()) &&
        (!request.needsKey || keyPassword.isNotEmpty())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ovpn_login_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.ovpn_login_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (request.parsed != null) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.dialog_sub_name)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (request.needsUser) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.ovpn_username)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PasswordField(password, { password = it }, stringResource(R.string.ovpn_password))
                }
                if (request.needsKey) {
                    PasswordField(keyPassword, { keyPassword = it }, stringResource(R.string.ovpn_key_password))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, username, password, keyPassword) }, enabled = ready) {
                Text(stringResource(R.string.dialog_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

/** An SSH account: address, login, and how the connection reaches the server. */
@Composable
private fun SshServerDialog(initial: SshForm, onDismiss: () -> Unit, onSave: (SshForm) -> Unit) {
    var form by remember(initial) { mutableStateOf(initial) }
    val transports = listOf(
        "tcp" to R.string.ssh_transport_tcp,
        "tls" to R.string.ssh_transport_tls,
        "ws" to R.string.ssh_transport_ws,
        "wss" to R.string.ssh_transport_wss,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ssh_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.ssh_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Field(form.name, { form = form.copy(name = it) }, stringResource(R.string.dialog_sub_name))
                Field(form.host, { form = form.copy(host = it.trim()) }, stringResource(R.string.ssh_host), KeyboardType.Uri)
                Field(form.port, { form = form.copy(port = it.filter(Char::isDigit).take(5)) }, stringResource(R.string.ssh_port), KeyboardType.Number)
                Field(form.username, { form = form.copy(username = it) }, stringResource(R.string.ovpn_username), KeyboardType.Email)
                PasswordField(form.password, { form = form.copy(password = it) }, stringResource(R.string.ovpn_password))
                OutlinedTextField(
                    value = form.privateKey,
                    onValueChange = { form = form.copy(privateKey = it) },
                    label = { Text(stringResource(R.string.ssh_key)) },
                    minLines = 2,
                    maxLines = 5,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (form.privateKey.isNotBlank()) {
                    PasswordField(form.keyPassphrase, { form = form.copy(keyPassphrase = it) }, stringResource(R.string.ssh_key_passphrase))
                }
                Text(stringResource(R.string.ssh_transport), style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    transports.forEach { (value, label) ->
                        FilterChip(
                            selected = form.transport == value,
                            onClick = { form = form.copy(transport = value) },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
                if (form.transport == "tls" || form.transport == "wss") {
                    Field(form.sni, { form = form.copy(sni = it.trim()) }, stringResource(R.string.ssh_sni), KeyboardType.Uri)
                }
                if (form.transport == "ws" || form.transport == "wss") {
                    Field(form.wsHost, { form = form.copy(wsHost = it.trim()) }, stringResource(R.string.ssh_ws_host), KeyboardType.Uri)
                    Field(form.path, { form = form.copy(path = it.trim()) }, stringResource(R.string.ssh_ws_path), KeyboardType.Uri)
                }
                Field(form.hostKey, { form = form.copy(hostKey = it.trim()) }, stringResource(R.string.ssh_hostkey))
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(form) }, enabled = form.ready) { Text(stringResource(R.string.dialog_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun Field(value: String, onValueChange: (String) -> Unit, label: String, keyboard: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PasswordField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun ConfirmDialog(text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.dialog_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}
