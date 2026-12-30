package ch.snapper.android.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.features.push.*

@Composable
internal fun PushSettingsContent(
    state: PushState,
    actions: PushActions,
    catalog: DeviceRuleCatalog = DeviceRuleCatalog(),
) {
    /* A refusal also calls enable(), which reports PERMISSION_REQUIRED and so offers the system settings below. */
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { actions.enable() }
    val context = LocalContext.current
    Column(Modifier.testTag("push.settings")) {
        Text(stringResource(R.string.push_title))
        Text(stringResource(statusResource(state.status)), Modifier.testTag("push.status"))
        val hasPreviewOption = state.previewSupported || state.previewEnabled || state.previewRetirementPending
        Text(
            stringResource(if (hasPreviewOption) R.string.push_preview_privacy else R.string.push_privacy),
            Modifier.testTag("push.privacy"),
        )
        TextButton(onClick = actions.refresh, enabled = state.status !in setOf(PushStatus.LOADING, PushStatus.REGISTERING, PushStatus.UNCERTAIN)) { Text(stringResource(R.string.refresh)) }
        TextButton(onClick = {
            if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else actions.enable()
        }, enabled = state.configuration != null && state.status in setOf(PushStatus.READY, PushStatus.PERMISSION_REQUIRED, PushStatus.REJECTED), modifier = Modifier.testTag("push.enable")) {
            Text(stringResource(R.string.push_enable))
        }
        if (state.status == PushStatus.PERMISSION_REQUIRED) {
            TextButton(onClick = {
                openNotificationSettings(context)
            }, modifier = Modifier.testTag("push.openSystemSettings")) { Text(stringResource(R.string.push_open_system_settings)) }
        }
        if (state.status == PushStatus.UNCERTAIN) TextButton(onClick = actions.reconcile, modifier = Modifier.testTag("push.reconcile")) { Text(stringResource(R.string.push_check)) }
        if (hasPreviewOption && state.status == PushStatus.ACCEPTED) PreviewSetting(state, actions)
        TextButton(onClick = actions.disable, modifier = Modifier.testTag("push.disable")) { Text(stringResource(R.string.push_disable)) }
        if (state.status == PushStatus.ACCEPTED) DevicePushRulesContent(state, actions, catalog)
    }
}

@Composable
private fun PreviewSetting(state: PushState, actions: PushActions) {
    val title = stringResource(R.string.push_preview_title)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f))
        Switch(
            checked = state.previewEnabled,
            onCheckedChange = actions.setPreview,
            enabled = !state.previewRetirementPending,
            modifier = Modifier.testTag("push.preview").semantics { contentDescription = title },
        )
    }
    if (state.previewChangeFailed) Text(stringResource(R.string.push_rejected))
    if (state.previewRetirementPending) {
        TextButton(onClick = { actions.setPreview(false) }) { Text(stringResource(R.string.retry)) }
    }
}

private fun statusResource(status: PushStatus): Int = when (status) {
    PushStatus.CLEANUP_PENDING -> R.string.push_cleanup
    PushStatus.OFF -> R.string.push_off
    PushStatus.LOADING, PushStatus.REGISTERING -> R.string.push_busy
    PushStatus.UNAVAILABLE -> R.string.push_unavailable
    PushStatus.PERMISSION_REQUIRED -> R.string.push_permission
    PushStatus.READY -> R.string.push_ready
    PushStatus.ACCEPTED -> R.string.push_accepted
    PushStatus.REJECTED -> R.string.push_rejected
    PushStatus.UNCERTAIN -> R.string.push_uncertain
    PushStatus.RESTART_REQUIRED -> R.string.push_restart
}

/**
 * Opens this app's notification settings, falling back to its App info page on devices without the notification
 * settings screen. [context] is the localized configuration context rather than the activity, so both intents need a
 * new task.
 */
internal fun openNotificationSettings(context: Context) {
    val notifications = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(notifications)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
