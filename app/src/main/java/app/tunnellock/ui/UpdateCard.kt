package app.tunnellock.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.tunnellock.R
import app.tunnellock.core.update.UpdatePriority
import app.tunnellock.data.UpdateChecker
import app.tunnellock.ui.theme.TunnelIcons
import app.tunnellock.ui.theme.tl

/**
 * A newer version and how urgent it is. In the secure space it sends the user to the
 * outer TunnelLock: an APK installed on the normal side updates both copies.
 */
@Composable
fun UpdateCard(info: UpdateChecker.Info, inSecureSpace: Boolean, modifier: Modifier = Modifier, onOpenPersonal: () -> Unit = {}) {
    val context = LocalContext.current
    val latest = info.status.latest
    val priority = info.priority
    val urgent = priority != null && priority >= UpdatePriority.CRITICAL
    val details = buildList {
        if (latest != null) {
            UpdateChecker.notes(context, latest).takeIf { it.isNotEmpty() }?.let(::add)
            val more = info.status.pending.size - 1
            if (more > 0) add(stringResource(R.string.update_more_versions, more))
        }
        if (info.unreadable.isNotEmpty()) {
            add(UpdateChecker.unreadableText(context, info.unreadable))
            if (latest == null) add(stringResource(R.string.update_no_version_yet))
        }
        info.status.upstream.forEach { add(UpdateChecker.upstreamText(context, it)) }
        if (latest != null && !inSecureSpace) add(stringResource(R.string.update_install_hint))
    }
    val strong = if (urgent) tl.red else tl.amber
    NoticeCard(
        title = if (latest != null && priority != null) {
            stringResource(R.string.update_title, latest.name, UpdateChecker.priorityLabel(context, priority))
        } else {
            null
        },
        text = details.joinToString("\n"),
        kind = if (urgent) NoticeKind.RED else NoticeKind.AMBER,
        icon = TunnelIcons.Download,
        action = when {
            latest == null -> null
            inSecureSpace -> stringResource(R.string.update_download_personal)
            else -> stringResource(R.string.update_download)
        },
        onAction = { if (inSecureSpace) onOpenPersonal() else open(context, UpdateChecker.downloadUrl("TunnelLock.apk")) },
        modifier = modifier,
    ) {
        if (latest != null) {
            Text(stringResource(R.string.update_priority_help), style = MaterialTheme.typography.bodySmall, color = tl.muted)
            if (!inSecureSpace) {
                NoticeAction(stringResource(R.string.update_download_probe), strong) {
                    open(context, UpdateChecker.downloadUrl("TunnelProbe.apk"))
                }
            }
        }
    }
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
