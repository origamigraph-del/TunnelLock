package app.tunnellock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tunnellock.R
import app.tunnellock.ui.theme.Mood
import app.tunnellock.ui.theme.StatusBarIcons
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.tl

// Shared pieces of the design: header bands, rows, notices, buttons and sheets.

/** Says which of the two TunnelLocks this is: they look alike but do different things. */
@Composable
fun PlaceChip(inside: Boolean, color: Color, border: Color) {
    Row(
        Modifier
            .border(1.dp, border, CircleShape)
            .padding(horizontal = 11.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (inside) Icon(TunnelIcons.Case, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(
            stringResource(if (inside) R.string.place_inside else R.string.place_outside),
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun Band(mood: Mood, content: @Composable ColumnScope.() -> Unit) {
    StatusBarIcons(light = true)
    Box(Modifier.fillMaxWidth().moodBand(mood)) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = 28.dp), content = content)
        // The page's sheet, rounded over the band.
        Spacer(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(18.dp)
                .background(tl.bg, RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)),
        )
    }
}

/** The dark header of a tab inside the secure space. */
@Composable
fun TabHeader(title: String, subtitle: String?, mood: Mood, action: @Composable () -> Unit = {}) {
    Band(mood) {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp)) {
            PlaceChip(inside = true, color = Color.White, border = Color.White.copy(alpha = 0.45f))
        }
        Row(
            Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineLarge, color = Color.White, modifier = Modifier.semantics { heading() })
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color.White)
            }
            action()
        }
    }
}

/** The dark header of a page with a way back. */
@Composable
fun BackHeader(title: String, mood: Mood = Mood.LOCK, onBack: () -> Unit) {
    Band(mood) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(TunnelIcons.Back, contentDescription = stringResource(R.string.action_back), tint = Color.White)
            }
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
    }
}

/** A dark glass button for the header band. */
@Composable
fun GlassButton(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, Color.White.copy(alpha = 0.4f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Black.copy(alpha = 0.45f),
            contentColor = Color.White,
            disabledContainerColor = Color.Black.copy(alpha = 0.30f),
            disabledContentColor = Color.White.copy(alpha = 0.75f),
        ),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = tl.muted,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
    )
}

@Composable
fun Line() = HorizontalDivider(thickness = 1.dp, color = tl.line)

/** Rows on a full-width surface with lines around it; put a [Line] between the rows. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(tl.surface)) {
        Line()
        content()
        Line()
    }
}

@Composable
fun Chevron(tint: Color = tl.muted) = Icon(TunnelIcons.Forward, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))

@Composable
fun Tick() = Icon(TunnelIcons.Check, contentDescription = null, tint = tl.brand, modifier = Modifier.size(22.dp))

/** The common row: something in front, a title with a line under it, something at the end. */
@Composable
fun InfoRow(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    background: Color = Color.Transparent,
    titleColor: Color = tl.ink,
    subtitleColor: Color = tl.muted,
    maxTitleLines: Int = 2,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(background)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 62.dp)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = maxTitleLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor)
        }
        trailing()
    }
}

@Composable
fun RowIcon(icon: ImageVector, tint: Color = tl.brand) = Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))

@Composable
fun TunnelSwitch(checked: Boolean) {
    val c = tl
    Switch(
        checked = checked,
        // The whole row is the control.
        onCheckedChange = null,
        thumbContent = {},
        colors = SwitchDefaults.colors(
            checkedThumbColor = c.surface,
            checkedTrackColor = c.brand,
            checkedBorderColor = Color.Transparent,
            uncheckedThumbColor = c.surface,
            uncheckedTrackColor = if (c.dark) c.track else c.muted.copy(alpha = 0.55f),
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

@Composable
fun SwitchRow(title: String, subtitle: String?, checked: Boolean, leading: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    InfoRow(
        title,
        subtitle,
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
        leading = leading,
    ) { TunnelSwitch(checked) }
}

enum class NoticeKind { AMBER, RED, OK }

/** A coloured note with an optional action. */
@Composable
fun NoticeCard(
    text: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    kind: NoticeKind = NoticeKind.AMBER,
    icon: ImageVector = if (kind == NoticeKind.OK) TunnelIcons.Check else TunnelIcons.Alert,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val c = tl
    val (strong, soft) = when (kind) {
        NoticeKind.AMBER -> c.amber to c.amberSoft
        NoticeKind.RED -> c.red to c.redSoft
        NoticeKind.OK -> c.brand to c.soft
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(soft, RoundedCornerShape(18.dp))
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (action != null) 4.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = strong, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = MaterialTheme.typography.labelLarge, color = c.ink)
            Text(text, style = MaterialTheme.typography.bodySmall, color = c.ink)
            extra()
            if (action != null && onAction != null) NoticeAction(action, strong, onAction)
        }
    }
}

@Composable
fun NoticeAction(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = color,
            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
        )
    }
}

@Composable
fun BigButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    container: Color = tl.brand,
    content: Color = tl.onBrand,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 56.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun LineButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, tl.track),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = tl.ink),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 56.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** A small tinted button inside a row. */
@Composable
fun RowButton(text: String, container: Color = tl.soft, content: Color = tl.onSoft, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = Modifier.heightIn(min = 44.dp),
    ) { Text(text, style = MaterialTheme.typography.titleSmall) }
}

/** The bar with a page's main buttons, kept at the bottom of the screen. */
@Composable
fun BottomBar(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(tl.surface)) {
        Line()
        Row(
            Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TunnelSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = tl.surface,
        contentColor = tl.ink,
        tonalElevation = 0.dp,
        dragHandle = {
            Spacer(Modifier.padding(top = 12.dp, bottom = 10.dp).size(36.dp, 4.dp).background(tl.track, CircleShape))
        },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content)
    }
}

@Composable
fun SheetTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = tl.muted)
    }
}

/** A tested server's delay: bars and milliseconds. */
@Composable
fun Latency(ms: Long?) {
    if (ms == null) return
    val c = tl
    if (ms < 0) {
        Text(stringResource(R.string.servers_latency_failed), color = c.red, style = MaterialTheme.typography.labelMedium)
        return
    }
    val color = if (ms < 800) c.brand else c.amber
    val lit = if (ms < 200) 3 else if (ms < 800) 2 else 1
    // Numbers and units read left to right in both languages.
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                listOf(6, 10, 14).forEachIndexed { i, h ->
                    Spacer(Modifier.size(4.dp, h.dp).background(if (i < lit) color else c.track, RoundedCornerShape(1.dp)))
                }
            }
            Text("$ms ms", color = color, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = tl.surface,
    unfocusedContainerColor = tl.surface,
    errorContainerColor = tl.surface,
    unfocusedBorderColor = tl.track,
)

@Composable
fun Page(header: @Composable () -> Unit, bottom: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(tl.bg)) {
        header()
        Column(Modifier.weight(1f).fillMaxWidth(), content = content)
        bottom()
    }
}

/** Keeps addresses like "VLESS · example.com:443" left-to-right inside Persian text. */
fun ltr(text: String) = "\u2066$text\u2069"
