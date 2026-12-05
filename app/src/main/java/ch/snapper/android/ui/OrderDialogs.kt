package ch.snapper.android.ui

import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.access.Capability
import ch.snapper.android.features.access.Surface
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import ch.snapper.android.UnresolvedCreate
import ch.snapper.android.CancelPhase
import ch.snapper.android.PendingCancel
import ch.snapper.android.UnknownCancel
import ch.snapper.android.data.PendingOutcome
import java.time.Duration
import java.time.Instant
import java.util.Locale
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.WalletDto

/**
 * The iOS toolbar `+` "New order", shown to users who may create orders, with the former New order button's enablement.
 * It calls the same [OrderActions.open], which opens the existing New order dialog.
 */
@Composable
internal fun NewOrderButton(state: AppUiState, actions: OrderActions) {
    val capabilities = Capabilities.of(state.user)
    if (!capabilities.allows(Capability.ORDER_CREATE)) return
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == capabilities.activeWalletPublicId }
    val canReadCatalogue = capabilities.allows(Surface.MARKET)
    IconButton(onClick = actions.open, enabled = wallet != null && canReadCatalogue && !state.orders.isSubmitting && !state.isLoading &&
        state.orders.unresolved == null, modifier = Modifier.testTag("order.new")) {
        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.orders_neworder_button))
    }
}

/** Why "+" is disabled (no wallet selected, or no market-data access), and the result of the last order action. */
@Composable
internal fun OrderControls(state: AppUiState, actions: OrderActions) {
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == state.user?.activeWalletPublicId }
    val capabilities = Capabilities.of(state.user)
    val canReadCatalogue = capabilities.allows(Surface.MARKET)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (capabilities.allows(Capability.ORDER_CREATE)) {
            if (wallet == null) {
                val walletPrompt = if (state.snapshot?.wallets.isNullOrEmpty()) R.string.device_rules_no_wallets else R.string.wallet_picker_select_wallet
                Text(stringResource(walletPrompt), modifier = Modifier.testTag("order.selectWallet"))
            }
            if (!canReadCatalogue) Text(stringResource(R.string.order_forbidden))
        }
        if (state.orders.isDismissed || (state.orders.draft == null && state.orders.cancel == null)) {
            OrderFeedback(state.orders, actions)
        }
        state.orders.unknownCancels.forEach { UnknownCancelNotice(it, actions, state.isLoading) }
    }
}

/**
 * A cancel whose outcome is unknown: the order it was sent for, the warning that it may have been applied, Check status
 * (a refresh that clears it once the order is terminal or gone) and Acknowledge, so it is never a dead end.
 */
@Composable
private fun UnknownCancelNotice(unknown: UnknownCancel, actions: OrderActions, checking: Boolean) {
    val order = unknown.order
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("order.cancelUnknown.${order.publicId}")) {
        Text(stringResource(R.string.order_unknown_outcome))
        Metric(R.string.instrument, order.instrument)
        Metric(R.string.side, stringResource(sideLabel(order.side)))
        Metric(R.string.size, order.size.display())
        Text(stringResource(R.string.order_cancel_unknown_warning), color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("order.cancelUnknown.warning"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = actions.checkStatus, enabled = !checking, modifier = Modifier.testTag("order.cancelUnknown.check")) {
                Text(stringResource(R.string.order_check_status))
            }
            TextButton(onClick = { actions.acknowledgeCancel(unknown.key) }, modifier = Modifier.testTag("order.cancelUnknown.acknowledge")) {
                Text(stringResource(R.string.order_unknown_acknowledge))
            }
        }
    }
}

@Composable
internal fun OrderDialogs(state: AppUiState, actions: OrderActions) {
    val user = state.user ?: return
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId }
    val flow = state.orders
    if (flow.isDismissed) return
    val scope = OrderScope.from(user)
    key(state.backendUrl, scope) {
        if (flow.draft != null && wallet != null && Capabilities.of(user).let { it.allows(Capability.ORDER_CREATE) && it.allows(Surface.MARKET) } &&
            (flow.review == null || flow.review.scope == scope)) {
            NewOrderDialog(flow, wallet, actions)
        }
        flow.cancel?.let { pending ->
            if (pending.key.scope == scope && pending.key.backendUrl == state.backendUrl && pending.key.generation == state.sessionGeneration &&
                (pending.phase == CancelPhase.FAILED || OrderForm.canCancel(pending.order, user))) {
                CancelOrderDialog(pending, state, actions)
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

@Composable
private fun NewOrderDialog(flow: OrderFlowState, wallet: WalletDto, actions: OrderActions) {
    OrderDialog(if (flow.review == null) R.string.order_entry else R.string.order_confirm, actions.dismiss, flow.isSubmitting) {
        if (flow.review == null) {
            WalletSummary(wallet)
            OrderEntry(flow, actions)
        } else {
            ConfirmButton(flow, actions)
            ReviewSummary(flow.review)
        }
        OrderFeedback(flow, actions)
        NewOrderButtons(flow, actions)
        TextButton(onClick = actions.dismiss, enabled = !flow.isSubmitting, modifier = Modifier.testTag("order.dismiss")) {
            Text(stringResource(R.string.dismiss))
        }
    }
}

@Composable
private fun NewOrderButtons(flow: OrderFlowState, actions: OrderActions) {
    if (flow.review == null) {
        Button(onClick = actions.review, enabled = flow.canReview && !flow.loadingCatalog && !flow.isSubmitting,
            modifier = Modifier.testTag("order.review")) { Text(stringResource(R.string.order_review)) }
    } else {
        TextButton(onClick = actions.back, enabled = !flow.isSubmitting, modifier = Modifier.testTag("order.back")) {
            Text(stringResource(R.string.order_back))
        }
    }
}

/**
 * Confirm sits above the review summary, away from the bottom Review button whose place Back takes, and arms only
 * [CONFIRM_ARM_MILLIS] after the review's first frame, so the gesture that pressed Review can never confirm.
 */
@Composable
private fun ConfirmButton(flow: OrderFlowState, actions: OrderActions) {
    val review = flow.review ?: return
    var armed by remember(review) { mutableStateOf(false) }
    LaunchedEffect(flow.review) {
        val first = withFrameMillis { it }
        while (withFrameMillis { it } - first < CONFIRM_ARM_MILLIS) Unit
        armed = true
    }
    Button(onClick = { actions.confirm(review.token) }, enabled = armed && !flow.isSubmitting, modifier = Modifier.fillMaxWidth().testTag("order.confirm")) {
        Text(stringResource(if (flow.isSubmitting) R.string.order_submitting else R.string.order_submit))
    }
}

internal const val CONFIRM_ARM_MILLIS = 600L

/** A create whose outcome is unknown (or already submitted): its age, Retry only in its own scope, and Acknowledge. */
@Composable
internal fun UnresolvedCreateNotice(unresolved: UnresolvedCreate, flow: OrderFlowState, actions: OrderActions, checking: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(16.dp).testTag("order.unresolved")) {
        val (title, tag) = when {
            unresolved.knownOutcome == PendingOutcome.CREATED -> R.string.order_created to "order.unresolved.created"
            unresolved.knownOutcome == PendingOutcome.REJECTED -> R.string.order_rejected to "order.unresolved.rejected"
            unresolved.alreadySubmitted -> R.string.order_already_submitted to "order.unresolved.alreadySubmitted"
            else -> R.string.order_unknown_outcome to "order.unresolved.unknown"
        }
        Text(stringResource(title), modifier = Modifier.testTag(tag))
        unresolved.submittedAt?.let {
            Text(stringResource(R.string.order_submitted_age, relativeAge(it, Instant.now(), LocalConfiguration.current.locales[0])),
                modifier = Modifier.testTag("order.unresolved.age"))
        }
        unresolved.body?.let { body ->
            Metric(R.string.wallet, unresolved.walletLabel)
            Metric(R.string.instrument, body.instrument)
            Metric(R.string.side, stringResource(sideLabel(body.side)))
            Metric(R.string.order_quantity, body.quantity.display())
        }
        flow.issue?.let { Text(stringResource(issueLabel(it)), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.issue")) }
        OutlinedButton(onClick = actions.checkStatus, enabled = !checking && !flow.isSubmitting,
            modifier = Modifier.testTag("order.checkStatus")) { Text(stringResource(R.string.order_check_status)) }
        if (unresolved.busy) {
            Text(stringResource(R.string.order_submitting), modifier = Modifier.testTag("order.unresolved.busy"))
            return@Column
        }
        if (unresolved.knownOutcome == PendingOutcome.CREATED || unresolved.knownOutcome == PendingOutcome.REJECTED) {
            Text(stringResource(R.string.order_local_record_stuck), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = actions.acknowledgeUnknown, enabled = !flow.isSubmitting,
                modifier = Modifier.testTag("order.clearLocalRecord")) { Text(stringResource(R.string.order_clear_local_record)) }
            return@Column
        }
        if (unresolved.canRetry) {
            OutlinedButton(onClick = actions.retry, enabled = !flow.isSubmitting && !checking,
                modifier = Modifier.testTag("order.retry")) { Text(stringResource(R.string.order_retry_intent)) }
        } else if (!unresolved.alreadySubmitted && unresolved.body != null && !flow.isSubmitting) {
            Text(stringResource(R.string.order_unknown_other_scope), modifier = Modifier.testTag("order.unresolved.parked"))
        }
        Text(stringResource(R.string.order_unknown_warning), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.unknown.warning"))
        TextButton(onClick = actions.acknowledgeUnknown, enabled = !flow.isSubmitting,
            modifier = Modifier.testTag("order.unknown.acknowledge")) { Text(stringResource(R.string.order_unknown_acknowledge)) }
    }
}

/** The shell-level notice that an unknown cancel was cleared by a scope change, logout or expiry; it stays until dismissed. */
@Composable
internal fun CancelClearedNotice(actions: OrderActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp).testTag("order.cleared")) {
        Text(stringResource(R.string.order_cancel_unknown_cleared), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = actions.dismissCancelCleared, modifier = Modifier.testTag("order.cleared.dismiss")) {
            Text(stringResource(R.string.dismiss))
        }
    }
}

/** "3 hours ago" in the app locale, through ICU. */
internal fun relativeAge(at: Instant, now: Instant, locale: Locale): String {
    val formatter = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale))
    val minutes = Duration.between(at, now).toMinutes().coerceAtLeast(0)
    return when {
        minutes < 1 -> formatter.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
        minutes < 60 -> formatter.format(minutes.toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        minutes < 48 * 60 -> formatter.format((minutes / 60).toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.HOURS)
        else -> formatter.format((minutes / 1440).toDouble(), RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.DAYS)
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

/**
 * The cancel confirmation for the order the binding resolved to (iOS `orders.cancel.confirmTitle` alert: Cancel order and
 * Keep open). Confirm carries the dialog's token, is disabled while a refresh is in flight (I10) and is gone once the
 * token is spent or the cancel failed, which leaves only Dismiss.
 */
@Composable
private fun CancelOrderDialog(pending: PendingCancel, state: AppUiState, actions: OrderActions) {
    val flow = state.orders
    val order = pending.order
    val submitting = pending.phase == CancelPhase.SUBMITTING
    OrderDialog(R.string.order_cancel_title, actions.dismissCancel, submitting) {
        Metric(R.string.instrument, order.instrument)
        Metric(R.string.exchange, order.exchange)
        Metric(R.string.side, stringResource(sideLabel(order.side)))
        Metric(R.string.size, order.size.display())
        Metric(R.string.price, order.price.display())
        Metric(R.string.wallet, state.snapshot?.wallets?.firstOrNull { it.publicId == order.walletPublicId }?.label
            ?: order.walletPublicId.orEmpty())
        if (state.isLoading && pending.phase == CancelPhase.CONFIRMING) {
            LinearProgressIndicator(Modifier.fillMaxWidth().testTag("order.cancel.refreshing"))
        }
        flow.issue?.let { Text(stringResource(issueLabel(it)), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.issue")) }
        if (pending.phase != CancelPhase.FAILED) {
            Button(onClick = { actions.confirmCancel(pending.token) }, enabled = pending.phase == CancelPhase.CONFIRMING && !state.isLoading &&
                !flow.isSubmitting, modifier = Modifier.testTag("order.cancel.confirm")) {
                Text(stringResource(R.string.order_cancel_confirm))
            }
        }
        TextButton(onClick = actions.dismissCancel, enabled = !submitting, modifier = Modifier.testTag("order.cancel.dismiss")) {
            Text(stringResource(if (pending.phase == CancelPhase.FAILED) R.string.dismiss else R.string.order_keep_open))
        }
    }
}

@Composable
private fun OrderFeedback(flow: OrderFlowState, actions: OrderActions) {
    flow.issue?.let { Text(stringResource(issueLabel(it)), color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("order.issue")) }
    flow.outcome?.let { outcome ->
        val label = when (outcome) {
            OrderOutcome.CREATED -> R.string.order_created
            OrderOutcome.CANCEL_REQUESTED -> R.string.order_cancel_requested
        }
        Text(stringResource(label), modifier = Modifier.testTag("order.outcome"))
        if (flow.snapshotRefreshFailed) Text(stringResource(R.string.order_refresh_failed))
        TextButton(onClick = actions.clearResult, modifier = Modifier.testTag("order.result.dismiss")) { Text(stringResource(R.string.dismiss)) }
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
    OrderIssue.SAVE_FAILED -> R.string.order_save_failed
    OrderIssue.STALE_CANCEL -> R.string.order_cancel_stale
    OrderIssue.CANCEL_FAILED -> R.string.orders_error_cancelfailed
}

internal fun sideLabel(side: String): Int = if (side == "sell") R.string.order_sell else R.string.order_buy

internal fun orderTypeLabel(type: String): Int = when (type) {
    "market" -> R.string.order_market
    "stop" -> R.string.order_stop
    "stop_limit" -> R.string.order_stop_limit
    else -> R.string.order_limit
}
