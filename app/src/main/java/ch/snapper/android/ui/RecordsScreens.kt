package ch.snapper.android.ui

import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.*
import ch.snapper.android.features.records.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.res.stringResource
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.OrderActions
import ch.snapper.android.OrderForm
import ch.snapper.android.OrderOutcome
import ch.snapper.android.AppActions
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.PositionDto
import ch.snapper.android.features.positionactions.PositionActionForm
import ch.snapper.android.features.positionactions.PositionActionKind
import ch.snapper.android.positionActionTarget

internal fun LazyListScope.positionsScreen(state: AppUiState, actions: AppActions) {
    val selectedWallet = state.user?.activeWalletPublicId
    val records = state.snapshot?.positions.orEmpty().filter { RecordFilters.walletMatches(it.walletPublicId, selectedWallet) }
    item { Text(stringResource(R.string.snapshot_limit), style = MaterialTheme.typography.bodySmall) }
    if (records.isEmpty() && !state.isLoading) item { Text(stringResource(R.string.empty)) }
    item { PositionActionFeedback(state.positionActions, actions.positionActions, actions.refresh) }
    items(records) { position ->
        RecordCard(position.instrument) {
            Text(position.exchange, style = MaterialTheme.typography.labelMedium)
            Metric(R.string.size, position.quantity.display())
            Metric(R.string.average_price, position.averagePrice.display())
            PositionMark(position)
            Metric(R.string.pnl, position.unrealizedPnl.display(), positionPnlColor(position))
            PositionControls(position, state, actions)
        }
    }
}

@Composable
private fun PositionControls(position: PositionDto, state: AppUiState, actions: AppActions) {
    val user = state.user ?: return
    if (!user.hasPermission("read:market_data")) return
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId } ?: return
    if (position.mode != if (wallet.isPaper) "paper" else "live") return
    val scope = OrderScope.from(user)
    val target = positionActionTarget(position)
    PositionActionKind.entries.filter { PositionActionForm.eligible(scope, wallet, target, it) }.forEach { kind ->
        val label = when (kind) {
            PositionActionKind.CLOSE -> R.string.positions_accessibility_label_closebutton
            PositionActionKind.REDUCE -> R.string.positions_accessibility_label_reducebutton
            PositionActionKind.BRACKET -> R.string.trading_bracket_attach
            PositionActionKind.TRAILING -> R.string.trading_trailingstop_attach
        }
        OutlinedButton(onClick = { actions.openPositionAction(position, kind) }, enabled = !state.positionActions.submitting,
            modifier = Modifier.testTag("position.${position.publicId}.${kind.name.lowercase()}")) { Text(stringResource(label)) }
    }
}

internal fun LazyListScope.ordersScreen(
    state: AppUiState,
    actions: OrderActions,
    records: RecordsState = RecordsState(),
    recordActions: RecordsActions = RecordsActions(),
) {
    item { OrderControls(state, actions) }
    orderSegments(records, recordActions)
    if (records.segment == OrderSegment.FILLS) {
        orderFills(state, records, recordActions)
    } else {
        orderRows(state, actions, records)
    }
}

private fun LazyListScope.orderSegments(records: RecordsState, recordActions: RecordsActions) {
    item {
        Row {
            OrderSegment.entries.forEach { segment ->
                val label = when (segment) {
                    OrderSegment.OPEN -> R.string.records_open
                    OrderSegment.RECENT -> R.string.records_recent
                    OrderSegment.FILLS -> R.string.records_fills
                }
                FilterChip(selected = records.segment == segment, onClick = { recordActions.selectSegment(segment) }, label = { Text(stringResource(label)) }, modifier = Modifier.testTag("orders.segment.$segment"))
            }
        }
    }
}

private fun LazyListScope.orderFills(state: AppUiState, records: RecordsState, recordActions: RecordsActions) {
    val fills = RecordFilters.fills(records.executions, state.user?.activeWalletPublicId)
    item {
        if (records.isLoading) LinearProgressIndicator()
        records.error?.let { ErrorCard(it, recordActions.refreshExecutions) }
        OutlinedButton(onClick = recordActions.refreshExecutions, enabled = !records.isLoading) { Text(stringResource(R.string.records_refresh)) }
        if (fills.isEmpty() && !records.isLoading) Text(stringResource(R.string.empty))
    }
    items(fills) { fill ->
        RecordCard(fill.instrument) {
            Text(fill.exchange, style = MaterialTheme.typography.labelMedium)
            Metric(R.string.side, tradeSideLabel(fill.side))
            Metric(R.string.size, fill.size.display())
            Metric(R.string.price, fill.price.display())
            Metric(R.string.records_fee, "${fill.fee.display()} ${fill.feeAsset}")
            Metric(R.string.status, orderStatusLabel(fill.status))
            Text(fill.executedAt.displayTimestamp(), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun LazyListScope.orderRows(state: AppUiState, actions: OrderActions, records: RecordsState) {
    val orders = RecordFilters.orders(state.snapshot?.orders.orEmpty(), records.segment, state.user?.activeWalletPublicId)
    item { Text(stringResource(R.string.snapshot_limit), style = MaterialTheme.typography.bodySmall) }
    if (orders.isEmpty() && !state.isLoading) item { Text(stringResource(R.string.empty)) }
    items(orders) { order ->
        RecordCard(order.instrument) {
            Text(order.exchange, style = MaterialTheme.typography.labelMedium)
            Metric(R.string.side, tradeSideLabel(order.side))
            Metric(R.string.status, orderStatusLabel(order.status))
            Metric(R.string.size, order.size.display())
            Metric(R.string.filled, order.filledSize.display())
            Metric(R.string.price, order.price.display())
            Text(order.createdAt.displayTimestamp(), style = MaterialTheme.typography.bodySmall)
            if (OrderForm.canCancel(order, state.user)) {
                OutlinedButton(onClick = { actions.requestCancel(order) },
                    enabled = !state.isLoading && !state.orders.isSubmitting && state.orders.draft == null &&
                        state.orders.outcome != OrderOutcome.UNKNOWN,
                    modifier = Modifier.testTag("order.cancel.${order.publicId}")) {
                    Text(stringResource(R.string.order_cancel_confirm))
                }
            }
        }
    }
}

internal fun LazyListScope.alertsScreen(
    state: AppUiState,
    focusedAlert: AlertDto? = null,
    dismissAlert: () -> Unit = {},
) {
    if (focusedAlert != null) {
        item(key = "focused-alert.${focusedAlert.publicId}") {
            AlertRecordCard(focusedAlert, true, R.string.push_close, "alert.focus.close", dismissAlert)
        }
        return
    }
    val records = state.snapshot?.alerts.orEmpty()
    item { Text(stringResource(R.string.snapshot_limit), style = MaterialTheme.typography.bodySmall) }
    if (records.isEmpty() && !state.isLoading) item { Text(stringResource(R.string.empty)) }
    items(records, key = { it.publicId }) { alert ->
        var expanded by remember(alert.publicId) { mutableStateOf(false) }
        val action = if (expanded) R.string.records_hide_details else R.string.records_details
        AlertRecordCard(alert, expanded, action, "alert.details.${alert.publicId}") {
            expanded = !expanded
        }
    }
}

@Composable
private fun AlertRecordCard(alert: AlertDto, expanded: Boolean, action: Int, actionTag: String, onAction: () -> Unit) {
    val message = localizedAlertText(alert)
    RecordCard(message.title) {
        if (alert.isSafetyCritical) Text(stringResource(R.string.safety_critical), color = MaterialTheme.colorScheme.error)
        Text(message.body)
        Text("${alertPriorityLabel(alert.priority)} · ${alertTypeLabel(alert.alertType)}", style = MaterialTheme.typography.labelMedium)
        Text(alert.timestamp.displayTimestamp(), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onAction, modifier = Modifier.testTag(actionTag)) { Text(stringResource(action)) }
        if (expanded) {
            alert.threadKey?.let { Metric(R.string.records_thread, it) }
            alert.sourceTopic?.let { Metric(R.string.records_source_topic, it) }
        }
    }
}

@Composable
internal fun tradeSideLabel(value: String): String = tradeSideLabelRes(value)?.let { stringResource(it) } ?: value

internal fun tradeSideLabelRes(value: String): Int? = when (value.lowercase()) {
    "buy" -> R.string.order_buy
    "sell" -> R.string.order_sell
    else -> null
}

@Composable
internal fun orderStatusLabel(value: String): String = orderStatusLabelRes(value)?.let { stringResource(it) } ?: value

internal fun orderStatusLabelRes(value: String): Int? = when (value.lowercase()) {
    "pending" -> R.string.records_status_pending
    "pending_new" -> R.string.records_status_pending_new
    "new" -> R.string.records_status_new
    "submitted" -> R.string.records_status_submitted
    "open" -> R.string.records_status_open
    "closed" -> R.string.records_status_closed
    "partial", "partially_filled" -> R.string.records_status_partially_filled
    "filled" -> R.string.records_status_filled
    "canceled", "cancelled" -> R.string.records_status_cancelled
    "expired" -> R.string.records_status_expired
    "rejected" -> R.string.records_status_rejected
    else -> null
}

@Composable
internal fun alertPriorityLabel(value: String): String = alertPriorityLabelRes(value)?.let { stringResource(it) } ?: value

internal fun alertPriorityLabelRes(value: String): Int? = when (value.lowercase()) {
    "low" -> R.string.notification_defaults_low
    "medium" -> R.string.notification_defaults_medium
    "high" -> R.string.notification_defaults_high
    "critical" -> R.string.records_alert_priority_critical
    else -> null
}

@Composable
internal fun alertTypeLabel(value: String): String = alertTypeLabelRes(value)?.let { stringResource(it) } ?: value

internal fun alertTypeLabelRes(value: String): Int? = when (value) {
    "order_fill_full" -> R.string.notification_defaults_fill
    "order_rejected" -> R.string.notification_defaults_rejected
    "position_stop_loss_fired" -> R.string.notification_defaults_stop
    "margin_warning" -> R.string.notification_defaults_margin
    "critical_system_error" -> R.string.records_alert_type_critical_system_error
    "order_unknown" -> R.string.records_alert_type_order_unknown
    "drift" -> R.string.records_alert_type_drift
    else -> null
}
