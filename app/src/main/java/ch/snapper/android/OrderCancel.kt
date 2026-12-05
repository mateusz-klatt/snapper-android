package ch.snapper.android

import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.ORDERS_PAGE_LIMIT
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.OrderScopeChangedException
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.records.RecordFilters
import java.math.BigDecimal

/**
 * The order a cancel is offered for (I8): its public ID, execution plan, wallet, instrument and venue, side, type,
 * original size and limit price. The plan is what the cancel endpoint acts on, so a refresh that swaps it is a different
 * order even when every displayed field matches (I9). Fill progress and status are not part of it: cancelling a
 * partially filled order cancels the remainder, and a filling order stays cancellable.
 */
data class OrderCancelBinding(
    val publicId: String,
    val planPublicId: String?,
    val walletPublicId: String?,
    val instrument: String,
    val exchange: String,
    val side: String,
    val orderType: String,
    val size: BigDecimal,
    val price: BigDecimal?,
) {
    /** The server-side target: an unknown cancel blocks and resolves on this, never on [publicId] alone. */
    fun sameTarget(order: OrderDto): Boolean = order.publicId == publicId && order.planPublicId == planPublicId

    fun sameTarget(other: OrderCancelBinding): Boolean = other.publicId == publicId && other.planPublicId == planPublicId

    companion object {
        fun of(order: OrderDto) = OrderCancelBinding(order.publicId, order.planPublicId, order.walletPublicId, order.instrument,
            order.exchange, order.side, order.orderType, order.size.stripTrailingZeros(), order.price?.stripTrailingZeros())
    }
}

/**
 * What a row offers a cancel under (I8): the [order] binding plus the backend, trade scope and session [generation] at
 * the time the row was rendered. The swipe, the accessibility action and the Delete key hand this key, never a row, to
 * [OrderActions.requestCancel] (I16), so a callback from an older session or scope cannot bind to the current one.
 */
data class OrderCancelKey(
    val order: OrderCancelBinding,
    val backendUrl: String,
    val scope: OrderScope,
    val generation: Long,
)

internal fun orderCancelKey(order: OrderDto, state: AppUiState): OrderCancelKey? = state.user?.let {
    OrderCancelKey(OrderCancelBinding.of(order), state.backendUrl, OrderScope.from(it), state.sessionGeneration)
}

enum class CancelPhase { CONFIRMING, SUBMITTING, FAILED }

/**
 * The single cancel dialog (I11). [order] is the row the binding resolved to, [token] identifies this dialog: Confirm
 * dispatches only with it, and only once, in [CancelPhase.CONFIRMING].
 */
data class PendingCancel(val order: OrderDto, val key: OrderCancelKey, val token: Long, val phase: CancelPhase = CancelPhase.CONFIRMING)

/** A cancel whose outcome is unknown. It blocks only a new cancel of the same target, never cancels of other orders. */
data class UnknownCancel(val order: OrderDto, val key: OrderCancelKey)

/** Whether a new cancel of [binding] is blocked by an unknown or an accepted-but-unrefreshed cancel of the same target. */
internal fun cancelBlocked(flow: OrderFlowState, binding: OrderCancelBinding): Boolean =
    flow.unknownCancels.any { it.key.order.sameTarget(binding) } || flow.requestedCancels.any { it.order.sameTarget(binding) }

/** Statuses after which nothing is left to cancel, so an unknown cancel of that order is resolved. */
private val terminalOrderStatuses = setOf("filled", "cancelled", "canceled", "rejected", "expired", "closed")

/**
 * Re-resolves [offered] against the current wallet-scoped [orders] (I9, I10): the row with the same public ID and the
 * same full binding that still passes [OrderForm.canCancel]; null otherwise, so a swapped plan, an amendment or a fill
 * that made the order terminal refuses.
 */
internal fun resolveOrderCancel(offered: OrderCancelBinding, orders: List<OrderDto>, user: UserDto?): OrderDto? {
    val selected = user?.activeWalletPublicId ?: return null
    val current = orders.firstOrNull { it.publicId == offered.publicId && RecordFilters.walletMatches(it.walletPublicId, selected) }
        ?: return null
    if (OrderCancelBinding.of(current) != offered) return null
    return current.takeIf { OrderForm.canCancel(it, user) }
}

/**
 * Whether [snapshot] provably lists every order of its wallet. `GET /api/orders` returns the newest [ORDERS_PAGE_LIMIT]
 * orders (the snapshot asks for exactly that page, the backend's default `limit`, newest first) and no total count, so
 * only a page with fewer rows than the limit is known to be complete. A full page may have pushed an older open order
 * off the end; without `read:orders` the list was never fetched at all.
 */
internal fun ordersComplete(snapshot: DashboardSnapshot): Boolean =
    snapshot.user.hasPermission("read:orders") && snapshot.orders.size < ORDERS_PAGE_LIMIT

/**
 * Whether [snapshot] resolves an unknown cancel of [binding] (I9): its row still carries the bound plan and is terminal,
 * or the order is absent from a snapshot that is provably complete ([ordersComplete]). Absence from a full (possibly
 * truncated) page proves nothing, so the cancel stays unknown. A row with the same public ID but another plan is not the
 * bound order, so it neither resolves nor blocks resolving later; the cancel stays unknown until it is acknowledged.
 */
internal fun cancelResolved(binding: OrderCancelBinding, snapshot: DashboardSnapshot): Boolean {
    val row = snapshot.orders.firstOrNull { it.publicId == binding.publicId } ?: return ordersComplete(snapshot)
    return binding.sameTarget(row) && row.status.lowercase() in terminalOrderStatuses
}

/**
 * Applies a fresh [snapshot] published under [backendUrl] and session [generation] to the cancel state. A confirming
 * dialog follows its row or, when the binding no longer resolves, fails with [OrderIssue.STALE_CANCEL] and sends nothing.
 * An unknown cancel clears only under its own backend, scope and generation, per [cancelResolved]. An accepted cancel's
 * block ([OrderFlowState.requestedCancels]) lifts on any snapshot of its backend, scope and generation, since one is
 * published only after the reload that followed the acceptance.
 */
internal fun reconcileCancels(flow: OrderFlowState, snapshot: DashboardSnapshot, backendUrl: String, generation: Long): OrderFlowState {
    val scope = OrderScope.from(snapshot.user)
    val unknown = flow.unknownCancels.filterNot { pending ->
        pending.key.backendUrl == backendUrl && pending.key.scope == scope && pending.key.generation == generation &&
            cancelResolved(pending.key.order, snapshot)
    }
    val cancel = flow.cancel?.takeIf { it.phase == CancelPhase.CONFIRMING }?.let { pending ->
        val current = resolveOrderCancel(pending.key.order, snapshot.orders, snapshot.user)
            .takeIf { pending.key.scope == scope && pending.key.generation == generation && pending.key.backendUrl == backendUrl }
        if (current == null) pending.copy(phase = CancelPhase.FAILED) else pending.copy(order = current)
    }
    val requested = flow.requestedCancels.filterNot { it.backendUrl == backendUrl && it.scope == scope && it.generation == generation }
    if (cancel == null) return flow.copy(unknownCancels = unknown, requestedCancels = requested)
    return flow.copy(unknownCancels = unknown, requestedCancels = requested, cancel = cancel,
        issue = if (cancel.phase == CancelPhase.FAILED) OrderIssue.STALE_CANCEL else flow.issue)
}

enum class CancelResult { REQUESTED, REJECTED, NOT_SENT, UNKNOWN }

/**
 * Maps a cancel attempt to its result. Only a 2xx requests the cancel. Any failure before the POST was [dispatched]
 * (preflight `/me`, a scope change it published, a missing permission, an invalid row) sent nothing. After dispatch, a
 * definite 4xx (404 not found, 403, 409 already terminal or changed concurrently, 422 caps) is a rejection, and anything
 * that may follow the send (timeouts, 5xx, I/O, parsing, session loss including a 401 on the POST) is unknown.
 */
internal fun classifyCancel(error: Exception?, dispatched: Boolean = true): CancelResult = when {
    error == null -> CancelResult.REQUESTED
    !dispatched -> CancelResult.NOT_SENT
    error is OrderRejectedException && error.statusCode == 401 -> CancelResult.UNKNOWN
    error is OrderRejectedException -> CancelResult.REJECTED
    error is OrderScopeChangedException || error is IllegalArgumentException -> CancelResult.NOT_SENT
    else -> CancelResult.UNKNOWN
}

/** The issue a rejected cancel shows. */
internal fun cancelRejection(error: Exception?): OrderIssue = when {
    error !is OrderRejectedException -> OrderIssue.CANCEL_FAILED
    error.statusCode == 403 -> OrderIssue.FORBIDDEN
    error.errorCode == "caps_violation" -> OrderIssue.CAPS_VIOLATION
    else -> OrderIssue.CANCEL_FAILED
}
