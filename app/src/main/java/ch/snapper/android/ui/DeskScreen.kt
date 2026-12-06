package ch.snapper.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.data.DeskDto
import ch.snapper.android.features.desks.DeskActions
import ch.snapper.android.features.desks.DeskIssue
import ch.snapper.android.features.desks.DeskState

/**
 * iOS `DeskView.swift`: loading, load-error with Retry, empty state, or two inset-grouped sections —
 * accessible desk memberships first, then the viewer-attachment form gated on `manage:desk_memberships`.
 * The load-failed page is shown only for [DeskIssue.LOAD] (iOS `shouldShowLoadError`); the empty and populated
 * states keep a visible Refresh control next to the pull-to-refresh gesture of [DeskPullToRefresh].
 */
@Composable
fun DeskScreen(state: DeskState, actions: DeskActions) {
    when {
        state.desks.isEmpty() && (state.loading || (!state.loaded && state.issue == null)) -> DeskLoading()
        state.showsLoadError -> Unavailable(
            "desk.error",
            R.drawable.ic_warning,
            R.string.system_load_failed_title,
            stringResource(R.string.desk_load_error),
        ) {
            Button(onClick = actions.reload, modifier = Modifier.testTag("error.action")) {
                Text(stringResource(R.string.retry))
            }
        }
        state.desks.isEmpty() -> Unavailable(
            "desk.empty",
            R.drawable.ic_entry_users,
            R.string.device_rules_no_desks,
            stringResource(R.string.desk_empty_message),
        ) { DeskReloadButton(state, actions) }
        else -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("desk.loading"))
            AccessibleDesksSection(state)
            if (state.canManage) {
                AttachViewerSection(state, actions)
            } else {
                state.issue?.let { DeskIssueMessage(it) }
            }
            DeskReloadButton(state, actions)
        }
    }
}

/**
 * iOS `.refreshable` on the desk list: wraps the scrolling host of [DeskScreen] in a Material 3 pull-to-refresh box.
 * It must surround the scrollable container, not a lazy item, so the pull gesture reaches it via nested scroll.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeskPullToRefresh(state: DeskState, actions: DeskActions, content: @Composable () -> Unit) {
    PullToRefreshBox(
        isRefreshing = state.loading,
        onRefresh = { if (state.canReload) actions.reload() },
        modifier = Modifier.fillMaxSize().testTag("desk.pullToRefresh"),
    ) { content() }
}

@Composable
private fun DeskReloadButton(state: DeskState, actions: DeskActions) {
    OutlinedButton(actions.reload, enabled = state.canReload, modifier = Modifier.testTag("desk.reload")) {
        Text(stringResource(R.string.refresh))
    }
}

@Composable
private fun DeskLoading() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp).testTag("desk.loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AccessibleDesksSection(state: DeskState) {
    GroupedSection(R.string.desk_section_accessible, "desk.section.accessible") {
        state.desks.forEachIndexed { index, desk ->
            if (index > 0) HorizontalDivider()
            AccessibleDeskRow(desk, isPrimary = desk.publicId == state.primaryOperatorPublicId)
        }
    }
}

@Composable
private fun AccessibleDeskRow(desk: DeskDto, isPrimary: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("desk.row.${desk.publicId}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                desk.label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (isPrimary) {
                val tint = MaterialTheme.colorScheme.primary
                Surface(shape = CircleShape, color = tint.copy(alpha = 0.12f)) {
                    Text(
                        stringResource(R.string.desk_primary_badge),
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tint,
                    )
                }
            }
        }
        Text(
            desk.description?.takeIf { it.isNotBlank() } ?: stringResource(R.string.desk_description_unavailable),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AttachViewerSection(state: DeskState, actions: DeskActions) {
    val formEnabled = !state.loading && !state.submitting && state.issue != DeskIssue.UNKNOWN
    GroupedSection(R.string.desk_attach_button, "desk.section.attach", footer = R.string.desk_attach_help) {
        DeskPicker(
            desks = state.desks,
            selectedDeskPublicId = state.selectedDeskPublicId,
            enabled = formEnabled && state.desks.isNotEmpty(),
            onSelect = actions.selectDesk,
        )
        OutlinedTextField(
            value = state.username,
            onValueChange = actions.setUsername,
            label = { Text(stringResource(R.string.desk_attach_username_placeholder)) },
            enabled = formEnabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth().testTag("desk.username"),
        )
        if (state.succeeded) {
            Column(Modifier.testTag("desk.success"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        tint = FinancialGreen,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        stringResource(R.string.desk_attach_success_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = FinancialGreen,
                    )
                }
                Text(
                    stringResource(R.string.desk_attach_success_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        state.issue?.let { DeskIssueMessage(it) }
        Button(
            onClick = actions.attach,
            enabled = state.canSubmit,
            modifier = Modifier.fillMaxWidth().testTag("desk.attach"),
        ) {
            if (state.submitting) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(stringResource(if (state.submitting) R.string.loading else R.string.desk_attach_button))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeskPicker(
    desks: List<DeskDto>,
    selectedDeskPublicId: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    val selectedDesk = desks.firstOrNull { it.publicId == selectedDeskPublicId }

    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedDesk?.label.orEmpty(),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(stringResource(R.string.desk_attach_desk_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
                .testTag("desk.picker"),
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            desks.forEach { desk ->
                val isSelected = desk.publicId == selectedDeskPublicId
                DropdownMenuItem(
                    text = { Text(desk.label) },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(desk.publicId)
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                    modifier = Modifier
                        .semantics { selected = isSelected }
                        .testTag("desk.picker.option.${desk.publicId}"),
                )
            }
        }
    }
}

@Composable
private fun DeskIssueMessage(issue: DeskIssue) {
    Text(
        stringResource(deskIssueRes(issue)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("desk.error"),
    )
}

@StringRes
private fun deskIssueRes(issue: DeskIssue): Int = when (issue) {
    DeskIssue.LOAD -> R.string.desk_load_error
    DeskIssue.INVALID_USERNAME -> R.string.desk_attach_validation_username
    DeskIssue.PREPARATION, DeskIssue.REJECTED -> R.string.error_unknown
    DeskIssue.UNKNOWN -> R.string.order_unknown_outcome
}
