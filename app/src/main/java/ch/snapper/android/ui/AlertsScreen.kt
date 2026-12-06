package ch.snapper.android.ui

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.AlertDto
import java.time.Instant

/**
 * iOS `AlertsView`: a centred spinner with "Loading alerts…" while the first load runs, "Couldn't load alerts" with the
 * reason and Retry when a load failed with nothing to show, the "No alerts" view, or one [AlertRow] per alert. A tap
 * calls [open] with the alert, which pushes its Alert Detail. Rows already shown stay after a failed refresh, under the
 * error card. A Refresh button stands in for the iOS pull-to-refresh. A [focusedAlert] opened from a push notification
 * shows only its detail and a Close button.
 */
internal fun LazyListScope.alertsScreen(
    state: AppUiState,
    open: (AlertDto) -> Unit = {},
    refresh: () -> Unit = {},
    focusedAlert: AlertDto? = null,
    dismissAlert: () -> Unit = {},
) {
    if (focusedAlert != null) {
        item(key = "focused-alert.${focusedAlert.publicId}") {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                AlertDetail(focusedAlert)
                OutlinedButton(onClick = dismissAlert, modifier = Modifier.testTag("alert.focus.close")) { Text(stringResource(R.string.push_close)) }
            }
        }
        return
    }
    val records = state.snapshot?.alerts.orEmpty()
    val error = state.error
    when {
        records.isEmpty() && state.isLoading -> item(key = "alerts.loading") { AlertsLoading() }
        records.isEmpty() && error != null -> item(key = "alerts.error") {
            Unavailable("alerts.error", R.drawable.ic_warning, R.string.alerts_error_loadfailed, stringResource(errorMessageRes(error))) {
                Button(onClick = refresh, modifier = Modifier.testTag("error.action")) { Text(stringResource(R.string.retry)) }
            }
        }
        records.isEmpty() -> item(key = "alerts.empty") {
            Unavailable("alerts.empty", R.drawable.ic_bell_slash, R.string.alerts_empty_title, stringResource(R.string.alerts_empty_message))
        }
        state.isLoading || error != null -> item(key = "alerts.status") {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { ErrorCard(it, refresh) }
            }
        }
    }
    items(records, key = { it.publicId }) { alert -> AlertRow(alert) { open(alert) } }
    if (records.isNotEmpty() || (!state.isLoading && error == null)) item(key = "alerts.refresh") {
        OutlinedButton(onClick = refresh, enabled = !state.isLoading, modifier = Modifier.testTag("dashboard.refresh")) {
            Text(stringResource(R.string.refresh))
        }
    }
}

/**
 * The pushed iOS `AlertDetailView` for [publicId], re-resolved from the current snapshot on every change. While the
 * session or snapshot is still settling it shows the spinner; a load that settled without a snapshot shows the failed
 * state with Retry; an alert that is not (or no longer) in a loaded snapshot shows the empty state ([alertDetailPhase]).
 */
internal fun LazyListScope.alertDetailScreen(state: AppUiState, publicId: String?, retry: () -> Unit) {
    val alert = state.snapshot?.alerts?.firstOrNull { it.publicId == publicId }
    val phase = alertDetailPhase(state, publicId)
    item(key = "alert.detail") {
        when {
            alert != null -> AlertDetail(alert)
            phase == DetailPhase.LOADING -> AlertsLoading()
            phase == DetailPhase.FAILED -> LoadFailedState("alert.detail", state.error ?: UiError.UNKNOWN, retry)
            else -> Unavailable("alert.detail.missing", R.drawable.ic_bell_slash, R.string.alerts_empty_title,
                stringResource(R.string.alerts_empty_message))
        }
    }
}

@Composable
private fun AlertsLoading() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp).testTag("alerts.loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.alerts_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * iOS `AlertRow`: a priority dot, then the title (headline), the body (secondary, at most three lines) and the relative
 * time (caption, tertiary). A safety-critical alert gets a 3dp red bar on the leading edge.
 */
@Composable
internal fun AlertRow(alert: AlertDto, now: Instant = Instant.now(), onClick: () -> Unit) {
    val message = localizedAlertText(alert)
    val id = alert.publicId
    val label = stringResource(R.string.alerts_accessibility_label_row, message.title, message.body, alertPriorityLabel(alert.priority))
    Card(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { contentDescription = label }.testTag("alert.row.$id")) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.padding(top = 6.dp).size(10.dp).background(alertBadgeTone(alert.priority).color(), CircleShape).testTag("alert.row.$id.badge"))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(message.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("alert.row.$id.title"))
                    Text(message.body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("alert.row.$id.body"))
                    Text(alert.timestamp.relativeTimestamp(now), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.testTag("alert.row.$id.time"))
                }
            }
            if (alert.isSafetyCritical) Box(Modifier.matchParentSize().padding(vertical = 4.dp)) {
                Box(Modifier.fillMaxHeight().width(3.dp).background(MaterialTheme.colorScheme.error).testTag("alert.row.$id.critical"))
            }
        }
    }
}

/** iOS `AlertRow.priorityColor`: high red, medium orange, low blue, anything else gray. */
internal enum class AlertBadgeTone { RED, ORANGE, BLUE, GRAY }

internal fun alertBadgeTone(priority: String): AlertBadgeTone = when (priority) {
    "high" -> AlertBadgeTone.RED
    "medium" -> AlertBadgeTone.ORANGE
    "low" -> AlertBadgeTone.BLUE
    else -> AlertBadgeTone.GRAY
}

@Composable
private fun AlertBadgeTone.color(): Color = when (this) {
    AlertBadgeTone.RED -> MaterialTheme.colorScheme.error
    AlertBadgeTone.ORANGE -> Color(0xFFFF9500)
    AlertBadgeTone.BLUE -> Color(0xFF007AFF)
    AlertBadgeTone.GRAY -> Color(0xFF8E8E93)
}

/**
 * iOS `AlertDetailView`: the title (title2, bold), the body, a divider, then Type, Priority, Safety-critical and
 * Timestamp, and Thread and Source topic when present. Type and priority use the localized labels of the row.
 */
@Composable
internal fun AlertDetail(alert: AlertDto) {
    val message = localizedAlertText(alert)
    Column(Modifier.fillMaxWidth().testTag("alert.detail.${alert.publicId}"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(message.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(message.body, style = MaterialTheme.typography.bodyLarge)
        HorizontalDivider()
        DetailField(R.string.alerts_detail_type, alertTypeLabel(alert.alertType), "type")
        DetailField(R.string.alerts_detail_priority, alertPriorityLabel(alert.priority), "priority")
        DetailField(R.string.alerts_detail_safetycritical, stringResource(if (alert.isSafetyCritical) R.string.common_yes else R.string.common_no), "safety")
        DetailField(R.string.alerts_detail_timestamp, alert.timestamp.displayTimestamp(), "timestamp")
        alert.threadKey?.let { DetailField(R.string.alerts_detail_thread, it, "thread") }
        alert.sourceTopic?.let { DetailField(R.string.alerts_detail_sourcetopic, it, "source") }
    }
}

/** iOS `LabeledContent`: the label leading, the value trailing in the secondary colour. */
@Composable
private fun DetailField(label: Int, value: String, tag: String) {
    Row(Modifier.fillMaxWidth().testTag("alert.detail.field.$tag"), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

/**
 * The short relative time of an ISO timestamp in the app language, as the iOS `RelativeDateTimeFormatter` with
 * `.short` units. ICU is given the app locale because `DateUtils` only follows the process default locale. An
 * unparseable timestamp falls back to the absolute display.
 */
@Composable
internal fun String?.relativeTimestamp(now: Instant = Instant.now()): String {
    val span = relativeSpan(this, now) ?: return displayTimestamp()
    val formatter = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(LocalConfiguration.current.locales[0]), null,
        RelativeDateTimeFormatter.Style.SHORT, DisplayContext.CAPITALIZATION_NONE)
    val direction = if (span.past) RelativeDateTimeFormatter.Direction.LAST else RelativeDateTimeFormatter.Direction.NEXT
    return formatter.format(span.amount.toDouble(), direction, span.unit.icu())
}

private fun RelativeUnit.icu(): RelativeDateTimeFormatter.RelativeUnit = when (this) {
    RelativeUnit.SECONDS -> RelativeDateTimeFormatter.RelativeUnit.SECONDS
    RelativeUnit.MINUTES -> RelativeDateTimeFormatter.RelativeUnit.MINUTES
    RelativeUnit.HOURS -> RelativeDateTimeFormatter.RelativeUnit.HOURS
    RelativeUnit.DAYS -> RelativeDateTimeFormatter.RelativeUnit.DAYS
    RelativeUnit.WEEKS -> RelativeDateTimeFormatter.RelativeUnit.WEEKS
    RelativeUnit.MONTHS -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
    RelativeUnit.YEARS -> RelativeDateTimeFormatter.RelativeUnit.YEARS
}
