package ch.snapper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppUiState
import ch.snapper.android.OrderActions
import ch.snapper.android.OrderForm
import ch.snapper.android.OrderOutcome
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.ExecutionDto
import ch.snapper.android.data.OrderDto
import ch.snapper.android.features.records.*
import java.math.BigDecimal
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * iOS `OrdersView` below its segmented control (see [OrdersSegments]): order notices, then per segment a loading row, a
 * "Couldn't load" row with Retry, an empty state, or the iOS rows. Open rows the user may cancel reveal Cancel on an
 * end-to-start swipe, which calls [OrderActions.requestCancel] exactly as the former inline Cancel button did (same row,
 * same eligibility, same enablement), so it only opens the existing confirmation dialog. A Refresh button stands in for
 * the iOS pull-to-refresh; on Fills it reloads the snapshot and the fills, as iOS `OrdersViewModel.load()` reloads both.
 */
internal fun LazyListScope.ordersScreen(
    state: AppUiState,
    actions: OrderActions,
    records: RecordsState = RecordsState(),
    recordActions: RecordsActions = RecordsActions(),
    refresh: () -> Unit = {},
) {
    item(key = "orders.notices") { OrderControls(state, actions) }
    if (records.segment == OrderSegment.FILLS) {
        val fills = RecordFilters.fills(records.executions, state.user?.activeWalletPublicId)
        orderListStatus(records.segment, fills.isEmpty(), records.isLoading, records.error, recordActions.refreshExecutions)
        items(fills, key = { "fill.${it.publicId}" }) { fill -> Card(Modifier.fillMaxWidth()) { ExecutionRow(fill) } }
        orderRefresh(fills.isEmpty(), records.isLoading, records.error) { refresh(); recordActions.refreshExecutions() }
    } else {
        val orders = RecordFilters.orders(state.snapshot?.orders.orEmpty(), records.segment, state.user?.activeWalletPublicId)
        orderListStatus(records.segment, orders.isEmpty(), state.isLoading, state.error, refresh)
        val enabled = !state.isLoading && !state.orders.isSubmitting && state.orders.draft == null &&
            state.orders.outcome != OrderOutcome.UNKNOWN
        items(orders, key = { "order.${it.publicId}" }) { order ->
            val cancellable = records.segment == OrderSegment.OPEN && OrderForm.canCancel(order, state.user)
            SwipeableOrderRow(order, cancellable, enabled, actions.requestCancel)
        }
        orderRefresh(orders.isEmpty(), state.isLoading, state.error, refresh)
    }
}

/** iOS segmented `Picker` with Open, Recent and Fills, fixed above the Orders list. */
@Composable
internal fun OrdersSegments(selected: OrderSegment, onSelect: (OrderSegment) -> Unit) {
    val segments = OrderSegment.entries
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("orders.segments")) {
        segments.forEachIndexed { index, segment ->
            val label = when (segment) {
                OrderSegment.OPEN -> R.string.records_open
                OrderSegment.RECENT -> R.string.records_recent
                OrderSegment.FILLS -> R.string.records_fills
            }
            SegmentedButton(selected = selected == segment, onClick = { onSelect(segment) },
                shape = SegmentedButtonDefaults.itemShape(index, segments.size), icon = {},
                label = { Text(stringResource(label), maxLines = 1) }, modifier = Modifier.testTag("orders.segment.$segment"))
        }
    }
}

private fun LazyListScope.orderListStatus(segment: OrderSegment, empty: Boolean, loading: Boolean, error: UiError?, retry: () -> Unit) {
    val tag = "orders.${segment.name.lowercase(Locale.ROOT)}"
    when {
        empty && loading -> item(key = "$tag.loading") {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp).testTag("$tag.loading"), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.loading), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        empty && error != null -> item(key = "$tag.error") {
            Unavailable("$tag.error", R.drawable.ic_warning, R.string.system_load_failed_title, stringResource(errorMessageRes(error))) {
                Button(onClick = retry, modifier = Modifier.testTag("error.action")) { Text(stringResource(R.string.retry)) }
            }
        }
        empty -> item(key = "$tag.empty") { Unavailable("$tag.empty", R.drawable.ic_nav_orders, R.string.empty, "") }
        loading || error != null -> item(key = "$tag.status") {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { ErrorCard(it, retry) }
            }
        }
    }
}

private fun LazyListScope.orderRefresh(empty: Boolean, loading: Boolean, error: UiError?, refresh: () -> Unit) {
    if (!empty || (!loading && error == null)) item(key = "orders.refresh") {
        OutlinedButton(onClick = refresh, enabled = !loading, modifier = Modifier.testTag("dashboard.refresh")) { Text(stringResource(R.string.refresh)) }
    }
}

/**
 * A row in a card. A [cancellable] row ([OrderForm.canCancel], Open segment) reveals Cancel on an end-to-start swipe and
 * offers the same as an accessibility action and, for keyboard and D-pad users, as Delete on the focused row. Each passes
 * this row to [onCancel], the entry point master's inline
 * Cancel button called with the same row; nothing is cancelled here. Both are off whenever that button was disabled
 * ([enabled]), and the reveal resets when the row changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableOrderRow(order: OrderDto, cancellable: Boolean, enabled: Boolean, onCancel: (OrderDto) -> Unit) {
    val tag = "orders.row.${order.publicId}"
    if (!cancellable) {
        Card(Modifier.fillMaxWidth().testTag(tag)) { OrderRow(order) }
        return
    }
    key(order) {
        val swipe = rememberSwipeToDismissBoxState()
        val scope = rememberCoroutineScope()
        val spoken = stringResource(R.string.order_cancel_confirm)
        val offered = rememberUpdatedState(if (enabled) order else null)
        SwipeToDismissBox(
            state = swipe,
            enableDismissFromStartToEnd = false,
            enableDismissFromEndToStart = enabled,
            gesturesEnabled = enabled,
            onDismiss = { value ->
                if (value == SwipeToDismissBoxValue.EndToStart) offered.value?.let(onCancel)
                scope.launch { swipe.reset() }
            },
            backgroundContent = { SwipeCancelBackground() },
            modifier = Modifier.testTag(tag).semantics {
                if (enabled) customActions = listOf(CustomAccessibilityAction(spoken) { onCancel(order); true })
            }.onKeyEvent { event ->
                val cancelKey = event.type == KeyEventType.KeyDown && (event.key == Key.Delete || event.key == Key.Backspace)
                if (cancelKey && enabled) onCancel(order)
                cancelKey
            }.focusable(),
        ) { Card(Modifier.fillMaxWidth()) { OrderRow(order) } }
    }
}

@Composable
private fun RowScope.SwipeCancelBackground() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error, CardDefaults.shape).padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterEnd) {
        Text(stringResource(R.string.orders_row_swipecancel), color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * iOS `OrderRow`: the instrument (headline) with a status pill on the right; "side type" with "Size: X" on the right
 * (caption, secondary); then "Price: X" (caption2, secondary) when the order has a price.
 */
@Composable
internal fun OrderRow(order: OrderDto) {
    val tag = "orders.row.${order.publicId}"
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(order.instrument, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).testTag("$tag.instrument"))
            val tint = orderStatusTint(order.status)
            Text(orderStatusLabel(order.status), style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.background(tint.copy(alpha = 0.2f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag("$tag.status"))
        }
        Row {
            Text("${tradeSideLabel(order.side)} ${orderTypeText(order.orderType)}", style = MaterialTheme.typography.bodySmall, color = muted,
                modifier = Modifier.weight(1f).testTag("$tag.type"))
            Text(stringResource(R.string.orders_row_size, order.size.display()), style = MaterialTheme.typography.bodySmall, color = muted,
                modifier = Modifier.testTag("$tag.size"))
        }
        order.price?.let {
            Text(stringResource(R.string.orders_row_price, it.display()), style = MaterialTheme.typography.labelSmall, color = muted,
                modifier = Modifier.testTag("$tag.price"))
        }
    }
}

/** iOS `ExecutionRow`: the instrument with the side on the right in the rising (buy) or falling (sell) colour; then "Filled size @ price" and "Fee: fee asset". */
@Composable
internal fun ExecutionRow(fill: ExecutionDto) {
    val tag = "orders.fill.${fill.publicId}"
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(fill.instrument, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).testTag("$tag.instrument"))
            Text(tradeSideLabel(fill.side), style = MaterialTheme.typography.labelMedium,
                color = financialColor(if (fill.side.lowercase(Locale.ROOT) == "buy") BigDecimal.ONE else BigDecimal.ONE.negate()),
                modifier = Modifier.testTag("$tag.side"))
        }
        Row {
            Text(stringResource(R.string.orders_execution_filledatprice, fill.size.display(), fill.price.display()),
                style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.weight(1f).testTag("$tag.filled"))
            Text(stringResource(R.string.orders_execution_feewithasset, fill.fee.display(), fill.feeAsset),
                style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.testTag("$tag.fee"))
        }
    }
}

/** iOS `OrderRow.statusBackgroundColor`: green when filled, loss red when cancelled or rejected, orange when partially filled, else the brand colour. */
@Composable
private fun orderStatusTint(status: String): Color = when (status.lowercase(Locale.ROOT)) {
    "filled" -> FinancialGreen
    "cancelled", "canceled", "rejected" -> LossRed
    "partially_filled", "partial" -> Color(0xFFF97316)
    else -> MaterialTheme.colorScheme.primary
}

/** The order type for display; an unknown type is shown as reported. */
@Composable
internal fun orderTypeText(type: String): String = if (type in OrderForm.orderTypes) stringResource(orderTypeLabel(type)) else type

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
