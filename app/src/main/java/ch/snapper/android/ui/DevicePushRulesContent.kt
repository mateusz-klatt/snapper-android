package ch.snapper.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.data.PushPreference
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.desks.DeskIssue
import ch.snapper.android.features.desks.DeskState
import ch.snapper.android.features.push.DevicePushRuleDraft
import ch.snapper.android.features.push.DeviceRuleKey
import ch.snapper.android.features.push.DeviceRuleScope
import ch.snapper.android.features.push.DeviceRuleScopeKind
import ch.snapper.android.features.push.DeviceRuleSelection
import ch.snapper.android.features.push.PushActions
import ch.snapper.android.features.push.PushPreferenceStatus
import ch.snapper.android.features.push.PushState
import ch.snapper.android.features.push.deviceRuleAlertTypes
import ch.snapper.android.features.push.deviceRulePriorities
import ch.snapper.android.features.push.ruleKey
import java.time.Instant
import java.time.ZoneId

internal data class DeviceRuleCatalog(
    val desks: DeskState = DeskState(),
    val wallets: List<WalletDto>? = null,
    val loadingWallets: Boolean = false,
    val loadDesks: () -> Unit = {},
    val loadWallets: () -> Unit = {},
)

private data class RuleEditor(val existing: PushPreference?)

@Composable
internal fun DevicePushRulesContent(state: PushState, actions: PushActions, catalog: DeviceRuleCatalog) {
    val device = state.preferenceDeviceId ?: return
    val canEdit = state.preferenceStatus in setOf(PushPreferenceStatus.READY, PushPreferenceStatus.REJECTED)
    var editor by remember(device) { mutableStateOf<RuleEditor?>(null) }
    var removal by remember(device) { mutableStateOf<PushPreference?>(null) }
    Column(Modifier.testTag("push.rules"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.device_rules_title), style = MaterialTheme.typography.titleMedium)
        RuleStatus(state.preferenceStatus, actions)
        if (state.preferences.isEmpty() && canEdit) Text(stringResource(R.string.device_rules_empty))
        state.preferences.forEach { rule ->
            DeviceRuleRow(
                rule, catalog, canEdit,
                edit = { editor = RuleEditor(rule) },
                remove = { removal = rule },
            )
        }
        TextButton(
            onClick = { editor = RuleEditor(null) },
            enabled = canEdit,
            modifier = Modifier.testTag("push.rules.add"),
        ) { Text(stringResource(R.string.device_rule_add)) }
    }

    editor?.let { active ->
        DeviceRuleEditor(device, active.existing, state, actions, catalog) { editor = null }
    }
    removal?.let { rule ->
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text(stringResource(R.string.device_rule_remove)) },
            text = {
                Column {
                    Text(alertTypeLabel(rule.alertType))
                    RuleScopeDetails(rule.ruleKey.scope, catalog)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (actions.removePreference(device, rule.publicId)) removal = null
                }, enabled = canEdit) { Text(stringResource(R.string.device_rule_remove)) }
            },
            dismissButton = { TextButton(onClick = { removal = null }) { Text(stringResource(R.string.device_rule_cancel)) } },
        )
    }
}

@Composable
private fun RuleStatus(status: PushPreferenceStatus, actions: PushActions) {
    when (status) {
        PushPreferenceStatus.LOADING, PushPreferenceStatus.SAVING -> LinearProgressIndicator(Modifier.fillMaxWidth())
        PushPreferenceStatus.LOAD_FAILED -> {
            Text(stringResource(R.string.notification_defaults_load_failed), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = actions.refresh) { Text(stringResource(R.string.refresh)) }
        }
        PushPreferenceStatus.REJECTED -> Text(
            stringResource(R.string.notification_defaults_save_failed), color = MaterialTheme.colorScheme.error,
        )
        PushPreferenceStatus.UNKNOWN -> {
            Text(stringResource(R.string.order_unknown_outcome), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = actions.refresh) { Text(stringResource(R.string.refresh)) }
        }
        PushPreferenceStatus.READY -> Unit
    }
}

@Composable
private fun DeviceRuleRow(rule: PushPreference, catalog: DeviceRuleCatalog, canEdit: Boolean, edit: () -> Unit, remove: () -> Unit) {
    RecordCard(alertTypeLabel(rule.alertType)) {
        RuleScopeDetails(rule.ruleKey.scope, catalog)
        Text(stringResource(if (rule.enabled) R.string.device_rule_enabled else R.string.device_rule_muted))
        Metric(R.string.notification_defaults_priority, alertPriorityLabel(rule.minPriority))
        val start = rule.quietHoursStartMin
        val end = rule.quietHoursEndMin
        if (start != null && end != null && start in 0..1439 && end in 0..1439) {
            val interval = "${DevicePushRuleDraft.displayMinute(start)} – ${DevicePushRuleDraft.displayMinute(end)}"
            Metric(R.string.device_rule_quiet, "$interval (${rule.timezone})")
        }
        rule.muteUntil?.displayTimestamp()?.let { Metric(R.string.device_rule_mute_until, it) }
        Row {
            if (rule.alertType in deviceRuleAlertTypes) {
                TextButton(onClick = edit, enabled = canEdit) { Text(stringResource(R.string.device_rule_edit)) }
            }
            TextButton(onClick = remove, enabled = canEdit) { Text(stringResource(R.string.device_rule_remove)) }
        }
    }
}

@Composable
private fun DeviceRuleEditor(
    device: String,
    existing: PushPreference?,
    state: PushState,
    actions: PushActions,
    catalog: DeviceRuleCatalog,
    close: () -> Unit,
) {
    val status = state.preferenceStatus
    val displayZone = LocalDisplayTimeZone.current
    val zone = remember(existing, displayZone) {
        existing?.timezone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: displayZone
    }
    var draft by remember(existing, zone) {
        mutableStateOf(DevicePushRuleDraft.create(existing?.alertType ?: deviceRuleAlertTypes.first(), existing, zone, Instant.now()))
    }
    var selection by remember(existing) { mutableStateOf(DeviceRuleSelection()) }
    var pending by remember { mutableStateOf(false) }
    val editable = status in setOf(PushPreferenceStatus.READY, PushPreferenceStatus.REJECTED)
    val scope = existing?.ruleKey?.scope ?: selection.resolve(
        if (catalog.desks.loaded && !catalog.desks.loading) catalog.desks.desks.map { it.publicId }.toSet() else emptySet(),
        catalog.wallets.orEmpty().map { it.publicId }.toSet(),
    )
    val choices = scope?.let { ruleScope ->
        deviceRuleAlertTypes.filter { type ->
            existing?.alertType == type || (existing == null && state.preferences.none { it.ruleKey == DeviceRuleKey(type, ruleScope) })
        }
    }.orEmpty()
    val alertType = draft.alertType.takeIf { it in choices } ?: choices.firstOrNull()
    val canSave = scope != null && alertType != null && draft.copy(alertType = alertType).toRule(zone, Instant.now(), scope) != null

    LaunchedEffect(status) {
        if (pending && status == PushPreferenceStatus.READY) close()
        if (status == PushPreferenceStatus.REJECTED) pending = false
    }

    AlertDialog(
        onDismissRequest = { if (status != PushPreferenceStatus.SAVING) close() },
        title = { Text(stringResource(R.string.device_rule_edit)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuleStatus(status, actions)
                if (existing == null) {
                    RuleScopePicker(selection, catalog, editable) { selection = it }
                } else {
                    RuleScopeDetails(existing.ruleKey.scope, catalog)
                }
                Text(stringResource(R.string.device_rule_alert_type))
                if (alertType != null) {
                    RuleOptionMenu(choices, alertType, editable, { alertTypeLabel(it) }) { draft = draft.copy(alertType = it) }
                } else {
                    TextButton(onClick = {}, enabled = false) { Text(stringResource(R.string.device_rule_select_scope)) }
                }
                RuleToggle(R.string.device_rule_enabled, draft.enabled, editable) { draft = draft.copy(enabled = it) }
                Text(stringResource(R.string.notification_defaults_priority))
                RuleOptionMenu(deviceRulePriorities, draft.priority, editable, { alertPriorityLabel(it) }) { draft = draft.copy(priority = it) }
                QuietHoursFields(draft, editable, zone) { draft = it }
                MuteFields(draft, editable, zone) { draft = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val target = scope ?: return@TextButton
                    val type = alertType ?: return@TextButton
                    val rule = draft.copy(alertType = type).toRule(zone, Instant.now(), target) ?: return@TextButton
                    pending = actions.savePreference(device, existing?.publicId, rule)
                },
                enabled = editable && canSave,
                modifier = Modifier.testTag("push.rules.save"),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = status != PushPreferenceStatus.SAVING) {
                Text(stringResource(R.string.device_rule_cancel))
            }
        },
    )
}

@Composable
private fun <T> RuleOptionMenu(
    values: List<T>,
    selected: T,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        TextButton(onClick = { expanded = true }, enabled = enabled && values.size > 1) { Text(label(selected)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            values.forEach { value ->
                DropdownMenuItem(text = { Text(label(value)) }, onClick = {
                    expanded = false
                    onSelect(value)
                })
            }
        }
    }
}

@Composable
private fun RuleScopeDetails(scope: DeviceRuleScope, catalog: DeviceRuleCatalog) {
    if (scope.kind == DeviceRuleScopeKind.DEVICE) Text(stringResource(R.string.device_rule_scope_device))
    scope.operatorPublicId?.let { desk ->
        Metric(R.string.device_rule_scope_desk, catalog.desks.desks.firstOrNull { it.publicId == desk }?.label ?: desk.take(8))
    }
    scope.walletPublicId?.let { wallet ->
        val detail = catalog.wallets?.firstOrNull { it.publicId == wallet }
        Metric(R.string.device_rule_scope_wallet, detail?.let { ruleWalletLabel(it) } ?: wallet.take(8))
    }
}

@Composable
private fun RuleScopePicker(
    selection: DeviceRuleSelection,
    catalog: DeviceRuleCatalog,
    editable: Boolean,
    select: (DeviceRuleSelection) -> Unit,
) {
    val desks = catalog.desks
    val scoped = selection.kind != DeviceRuleScopeKind.DEVICE
    LaunchedEffect(scoped, desks.loaded, desks.loading, desks.submitting) {
        if (scoped && !desks.loaded && !desks.loading && !desks.submitting) catalog.loadDesks()
    }
    Text(stringResource(R.string.device_rule_apply_to))
    RuleOptionMenu(DeviceRuleScopeKind.entries, selection.kind, editable, { deviceRuleScopeLabel(it) }) {
        select(selection.copy(kind = it))
    }
    if (scoped) {
        Text(stringResource(R.string.device_rule_scope_desk))
        RuleCatalogPicker(desks.desks.associate { it.publicId to it.label }, selection.operatorPublicId,
            editable && desks.loaded && !desks.loading) { select(selection.copy(operatorPublicId = it)) }
        if (desks.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (desks.issue == DeskIssue.LOAD) {
            Text(stringResource(R.string.desk_load_error))
            TextButton(onClick = catalog.loadDesks, enabled = editable) { Text(stringResource(R.string.retry)) }
        } else if (desks.loaded && !desks.loading && desks.desks.isEmpty()) {
            Text(stringResource(R.string.device_rules_no_desks))
        }
    }
    if (selection.kind == DeviceRuleScopeKind.WALLET) {
        Text(stringResource(R.string.device_rule_scope_wallet))
        val wallets = catalog.wallets
        val labels = mutableMapOf<String, String>()
        wallets.orEmpty().forEach { labels[it.publicId] = ruleWalletLabel(it) }
        RuleCatalogPicker(labels, selection.walletPublicId, editable && wallets != null) {
            select(selection.copy(walletPublicId = it))
        }
        if (wallets == null) {
            if (catalog.loadingWallets) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                TextButton(onClick = catalog.loadWallets, enabled = editable) { Text(stringResource(R.string.retry)) }
            }
        } else if (wallets.isEmpty()) {
            Text(stringResource(R.string.device_rules_no_wallets))
        }
        Text(stringResource(R.string.device_rule_wallet_scope_help), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun RuleCatalogPicker(labels: Map<String, String>, selected: String?, editable: Boolean, select: (String?) -> Unit) {
    val placeholder = stringResource(R.string.device_rule_select_scope)
    RuleOptionMenu(
        listOf<String?>(null) + labels.keys, selected?.takeIf { it in labels }, editable,
        { it?.let(labels::get) ?: placeholder }, select,
    )
}

@Composable
private fun deviceRuleScopeLabel(kind: DeviceRuleScopeKind): String = stringResource(
    when (kind) {
        DeviceRuleScopeKind.DEVICE -> R.string.device_rule_scope_device
        DeviceRuleScopeKind.DESK -> R.string.device_rule_scope_desk
        DeviceRuleScopeKind.WALLET -> R.string.device_rule_scope_wallet
    },
)

@Composable
private fun ruleWalletLabel(wallet: WalletDto): String =
    if (wallet.isPaper) "${wallet.label} (${stringResource(R.string.paper)})" else wallet.label

@Composable
private fun RuleToggle(label: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun QuietHoursFields(draft: DevicePushRuleDraft, editable: Boolean, zone: ZoneId, update: (DevicePushRuleDraft) -> Unit) {
    RuleToggle(R.string.device_rule_quiet, draft.quietHours, editable) { update(draft.copy(quietHours = it)) }
    if (draft.quietHours) {
        Text(zone.id)
        OutlinedTextField(
            value = draft.quietFrom, onValueChange = { update(draft.copy(quietFrom = it)) },
            enabled = editable, singleLine = true, label = { Text(stringResource(R.string.device_rule_quiet_from)) },
            placeholder = { Text(stringResource(R.string.device_rule_time_format)) },
        )
        OutlinedTextField(
            value = draft.quietTo, onValueChange = { update(draft.copy(quietTo = it)) },
            enabled = editable, singleLine = true, label = { Text(stringResource(R.string.device_rule_quiet_to)) },
            placeholder = { Text(stringResource(R.string.device_rule_time_format)) },
        )
    }
}

@Composable
private fun MuteFields(draft: DevicePushRuleDraft, editable: Boolean, zone: ZoneId, update: (DevicePushRuleDraft) -> Unit) {
    RuleToggle(R.string.device_rule_mute, draft.mute, editable) { update(draft.copy(mute = it)) }
    if (draft.mute) {
        Text(zone.id)
        OutlinedTextField(
            value = draft.muteUntil, onValueChange = { update(draft.copy(muteUntil = it, selectedMuteInstant = null)) },
            enabled = editable, singleLine = true, label = { Text(stringResource(R.string.device_rule_mute_until)) },
            placeholder = { Text(stringResource(R.string.device_rule_datetime_format)) },
        )
        val shortcuts = listOf(
            R.string.device_rule_mute_five to 300L,
            R.string.device_rule_mute_thirty to 1800L,
            R.string.device_rule_mute_hour to 3600L,
        )
        shortcuts.forEach { (label, seconds) ->
            TextButton(
                onClick = {
                    val until = Instant.now().plusSeconds(seconds)
                    update(draft.copy(muteUntil = DevicePushRuleDraft.displayMuteTime(until, zone), selectedMuteInstant = until))
                },
                enabled = editable,
            ) { Text(stringResource(label)) }
        }
    }
}
