package ch.snapper.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ch.snapper.android.AppUiState
import ch.snapper.android.OrderActions
import ch.snapper.android.OrderFlowState
import ch.snapper.android.OrderForm
import ch.snapper.android.OrderIssue
import ch.snapper.android.OrderOutcome
import ch.snapper.android.OrderReview
import ch.snapper.android.R
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.WalletDto
import ch.snapper.android.resolveOrderCancel
import ch.snapper.android.unknownAcknowledgeable
import kotlinx.coroutines.delay

/** Whether the signed-in user may start an order now: the "+" enablement, unchanged from the former New order button. */
internal fun canStartOrder(state: AppUiState): Boolean {
    val user = state.user ?: return false
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId }
    return user.hasPermission("create:orders") && wallet != null && user.hasPermission("read:market_data") &&
        !state.orders.isSubmitting && !state.isLoading
}

/** The iOS toolbar `+` "New order", shown to users who may create orders and enabled by [canStartOrder]. */
@Composable
internal fun NewOrderButton(state: AppUiState, actions: OrderActions) {
    if (state.user?.hasPermission("create:orders") != true) return
    IconButton(onClick = actions.open, enabled = canStartOrder(state), modifier = Modifier.testTag("order.new")) {
        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.orders_neworder_button))
    }
}

/** Why "+" is disabled (no wallet selected, or no market-data access), and the result of the last order action. */
@Composable
internal fun OrderNotices(state: AppUiState, actions: OrderActions) {
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == state.user?.activeWalletPublicId }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.user?.hasPermission("create:orders") == true) {
            if (wallet == null) {
                val walletPrompt = if (state.snapshot?.wallets.isNullOrEmpty()) R.string.device_rules_no_wallets else R.string.wallet_picker_select_wallet
                Text(stringResource(walletPrompt), modifier = Modifier.testTag("order.selectWallet"))
            }
            if (state.user.hasPermission("read:market_data") != true) Text(stringResource(R.string.order_forbidden))
        }
        if (state.orders.isDismissed || (state.orders.draft == null && state.orders.pendingCancel == null)) {
            OrderFeedback(state.orders, actions, state.isLoading, state.orders.review?.scope == state.user?.let(OrderScope::from), showWallet = true,
                acknowledgeable = unknownAcknowledgeable(state.orders, state.snapshot))
        }
    }
}

/**
 * Whether the New order form may show: an open, not dismissed draft for the selected wallet, the create and market-data
 * permissions, and a review (if any) made under the current trade scope. The [Route.NEW_ORDER] screen follows this.
 */
internal fun orderFormVisible(state: AppUiState): Boolean {
    val user = state.user ?: return false
    val flow = state.orders
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId }
    return flow.draft != null && !flow.isDismissed && wallet != null && user.hasPermission("create:orders") &&
        user.hasPermission("read:market_data") && (flow.review == null || flow.review.scope == OrderScope.from(user))
}

/** The cancel confirmation, shown for the order the VM re-resolved, under the scope it was requested in. */
@Composable
internal fun OrderDialogs(state: AppUiState, actions: OrderActions) {
    val user = state.user ?: return
    val flow = state.orders
    if (flow.isDismissed) return
    val scope = OrderScope.from(user)
    key(state.backendUrl, scope) {
        flow.pendingCancel?.let { order ->
            if (OrderForm.canCancel(order, user) && flow.cancelScope == scope) {
                CancelOrderDialog(order, state, actions)
            }
        }
    }
}

@Composable
private fun OrderDialog(title: Int, dismiss: () -> Unit, busy: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = { if (!busy) dismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp).heightIn(max = 720.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
                content()
            }
        }
    }
}

/**
 * iOS `NewOrderSheet` as a screen pushed on the Orders stack: the wallet being traded, then the Venue, Order and Risk
 * sections. The review step, its summary and the unknown-outcome recovery are unchanged; Cancel and Review / Confirm sit
 * in the top bar ([NewOrderTopBarActions]).
 */
internal fun LazyListScope.newOrderScreen(state: AppUiState, actions: OrderActions) {
    if (!orderFormVisible(state)) return
    val flow = state.orders
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == state.user?.activeWalletPublicId } ?: return
    if (flow.review == null) {
        item(key = "order.form.wallet") { FormSection(null) { WalletSummary(wallet) } }
        orderEntry(flow, actions)
    } else {
        item(key = "order.form.review") { FormSection(null) { ReviewSummary(flow.review) } }
    }
    item(key = "order.form.feedback") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OrderFeedback(flow, actions, state.isLoading)
            if (flow.review != null && flow.outcome != OrderOutcome.UNKNOWN) ReviewButtons(flow, actions)
        }
    }
}

/**
 * The review step's Confirm, at the bottom of the form and away from the top-bar Review, with Back below it. Confirm is
 * armed only once this review has been composed and has settled for a double-tap timeout, so the gesture that pressed
 * Review can never also confirm.
 */
@Composable
private fun ReviewButtons(flow: OrderFlowState, actions: OrderActions) {
    var armed by remember(flow.review) { mutableStateOf(false) }
    val settle = LocalViewConfiguration.current.doubleTapTimeoutMillis
    LaunchedEffect(flow.review) {
        withFrameNanos {}
        delay(settle)
        armed = true
    }
    Button(onClick = actions.confirm, enabled = armed && !flow.isSubmitting, modifier = Modifier.fillMaxWidth().testTag("order.confirm")) {
        Text(stringResource(if (flow.isSubmitting) R.string.order_submitting else R.string.order_submit))
    }
    TextButton(onClick = actions.back, enabled = !flow.isSubmitting, modifier = Modifier.testTag("order.back")) {
        Text(stringResource(R.string.order_back))
    }
}

/** The New order top bar: Cancel leading (dismisses, as the dialog's Dismiss did). */
@Composable
internal fun NewOrderCancel(state: AppUiState, actions: OrderActions) {
    TextButton(onClick = actions.dismiss, enabled = !state.orders.isSubmitting, modifier = Modifier.testTag("order.dismiss")) {
        Text(stringResource(R.string.trading_order_cancel))
    }
}

/** The New order top bar trailing action: Review while editing. Confirm is never here (see [ReviewButtons]). */
@Composable
internal fun NewOrderTopBarActions(state: AppUiState, actions: OrderActions) {
    val flow = state.orders
    if (!orderFormVisible(state) || flow.outcome == OrderOutcome.UNKNOWN || flow.review != null) return
    TextButton(onClick = actions.review, enabled = flow.canReview && !flow.loadingCatalog && !flow.isSubmitting,
        modifier = Modifier.testTag("order.review")) { Text(stringResource(R.string.order_review), fontWeight = FontWeight.SemiBold) }
}

/** A grouped form section with an optional iOS-style uppercase header. */
@Composable
internal fun FormSection(title: Int?, tag: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        title?.let {
            Text(stringResource(it).uppercase(LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp).then(tag?.let { t -> Modifier.testTag(t) } ?: Modifier))
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
internal fun WalletSummary(wallet: WalletDto) {
    Metric(R.string.wallet, wallet.label)
    Metric(R.string.order_mode, stringResource(if (wallet.isPaper) R.string.paper else R.string.order_live))
}

@Composable
private fun ReviewSummary(review: OrderReview) {
    val body = review.body
    Metric(R.string.wallet, review.walletLabel)
    Metric(R.string.order_mode, stringResource(if (body.mode == "paper") R.string.paper else R.string.order_live))
    Metric(R.string.exchange, body.exchange)
    Metric(R.string.instrument, body.instrument)
    Metric(R.string.side, stringResource(sideLabel(body.side)))
    Metric(R.string.order_type, stringResource(orderTypeLabel(body.orderType)))
    Metric(R.string.order_quantity, body.quantity.display())
    body.price?.let { Metric(R.string.price, it.display()) }
    body.stopPrice?.let { Metric(R.string.order_stop_price, it.display()) }
    body.leverage?.let { Metric(R.string.order_leverage, it.toString()) }
    Metric(R.string.order_reduce_only, stringResource(if (body.reduceOnly) R.string.order_enabled else R.string.order_disabled))
}

@Composable
private fun CancelOrderDialog(order: OrderDto, state: AppUiState, actions: OrderActions) {
    val flow = state.orders
    OrderDialog(R.string.order_cancel_title, actions.dismissCancel, flow.isSubmitting) {
        Metric(R.string.instrument, order.instrument)
        Metric(R.string.exchange, order.exchange)
        Metric(R.string.side, stringResource(sideLabel(order.side)))
        Metric(R.string.size, order.size.display())
        Metric(R.string.price, order.price.display())
        Metric(R.string.wallet, state.snapshot?.wallets?.firstOrNull { it.publicId == order.walletPublicId }?.label
            ?: order.walletPublicId.orEmpty())
        val current = resolveOrderCancel(order, state) != null
        if (!current && !flow.isSubmitting && flow.outcome == null) {
            Text(stringResource(R.string.orders_error_cancelfailed), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.cancel.stale"))
        }
        OrderFeedback(flow, actions, state.isLoading)
        if (flow.outcome != OrderOutcome.UNKNOWN) {
            val token = flow.cancelToken
            Button(onClick = { token?.let(actions.confirmCancel) }, enabled = !flow.isSubmitting && current && token != null, modifier = Modifier.testTag("order.cancel.confirm")) {
                Text(stringResource(R.string.order_cancel_confirm))
            }
        }
        TextButton(onClick = actions.dismissCancel, enabled = !flow.isSubmitting, modifier = Modifier.testTag("order.cancel.dismiss")) {
            Text(stringResource(if (flow.outcome == OrderOutcome.UNKNOWN) R.string.dismiss else R.string.order_keep_open))
        }
    }
}

@Composable
private fun OrderFeedback(flow: OrderFlowState, actions: OrderActions, checking: Boolean, canRetry: Boolean = true, showWallet: Boolean = false,
    acknowledgeable: Boolean = false) {
    flow.issue?.let { Text(stringResource(issueLabel(it)), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.issue")) }
    if (flow.issue == OrderIssue.UNKNOWN_CLEARED) {
        TextButton(onClick = actions.clearResult, modifier = Modifier.testTag("order.unknown.acknowledge")) { Text(stringResource(R.string.dismiss)) }
    }
    flow.outcome?.let { outcome ->
        val label = when (outcome) {
            OrderOutcome.CREATED -> R.string.order_created
            OrderOutcome.CANCEL_REQUESTED -> R.string.order_cancel_requested
            OrderOutcome.UNKNOWN -> R.string.order_unknown_outcome
        }
        Text(stringResource(label), modifier = Modifier.testTag("order.outcome"))
        if (flow.snapshotRefreshFailed) Text(stringResource(R.string.order_refresh_failed))
        if (outcome == OrderOutcome.UNKNOWN) {
            OutlinedButton(onClick = actions.checkStatus, enabled = !checking && !flow.isSubmitting,
                modifier = Modifier.testTag("order.checkStatus")) { Text(stringResource(R.string.order_check_status)) }
            flow.review?.takeIf { showWallet }?.let { Metric(R.string.wallet, it.walletLabel) }
            if (flow.review != null && canRetry) {
                OutlinedButton(onClick = actions.retry, enabled = !flow.isSubmitting && !checking,
                    modifier = Modifier.testTag("order.retry")) { Text(stringResource(R.string.order_retry_intent)) }
            }
            if (acknowledgeable) {
                Text(stringResource(R.string.order_unknown_check_orders), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("order.unknown.warning"))
                TextButton(onClick = actions.acknowledgeUnknown, enabled = !checking,
                    modifier = Modifier.testTag("order.unknown.acknowledge")) { Text(stringResource(R.string.dismiss)) }
            }
        } else {
            TextButton(onClick = actions.clearResult, modifier = Modifier.testTag("order.result.dismiss")) { Text(stringResource(R.string.dismiss)) }
        }
    }
}

private fun issueLabel(issue: OrderIssue): Int = when (issue) {
    OrderIssue.INVALID_FORM -> R.string.order_invalid_form
    OrderIssue.CATALOG -> R.string.order_catalog_error
    OrderIssue.NETWORK -> R.string.error_network
    OrderIssue.REJECTED -> R.string.order_rejected
    OrderIssue.FORBIDDEN -> R.string.order_forbidden
    OrderIssue.SESSION_CHANGED -> R.string.order_session_changed
    OrderIssue.UNKNOWN_INSTRUMENT -> R.string.order_unknown_instrument
    OrderIssue.OBSERVATION_ONLY -> R.string.order_observation_only
    OrderIssue.CAPS_VIOLATION -> R.string.order_caps_violation
    OrderIssue.STALE_CANCEL -> R.string.orders_error_cancelfailed
    OrderIssue.UNKNOWN_CLEARED -> R.string.order_unknown_check_orders
}

internal fun sideLabel(side: String): Int = if (side == "sell") R.string.order_sell else R.string.order_buy

internal fun orderTypeLabel(type: String): Int = when (type) {
    "market" -> R.string.order_market
    "stop" -> R.string.order_stop
    "stop_limit" -> R.string.order_stop_limit
    else -> R.string.order_limit
}
