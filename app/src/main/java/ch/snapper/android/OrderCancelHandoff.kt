package ch.snapper.android

import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.features.records.RecordFilters
import java.math.BigDecimal

/**
 * What a cancel is offered for: the order's identity and intent (public ID, execution plan, wallet, instrument and venue,
 * side, type, original quantity and limit price). The plan is the cancel endpoint's target, so a refresh that swaps it is a
 * different order even when every displayed field matches. Fill progress and status are not part of it: cancelling a partially filled order
 * cancels the remainder, and an order that is filling must stay cancellable. A price or quantity amendment, or any other
 * change here, is a different order. [OrderDto] carries no stop price, so the limit price is the only price bound.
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
    companion object {
        fun of(order: OrderDto) = OrderCancelBinding(order.publicId, order.planPublicId, order.walletPublicId, order.instrument, order.exchange,
            order.side, order.orderType, order.size.stripTrailingZeros(), order.price?.stripTrailingZeros())
    }
}

/**
 * What a swipe-to-cancel reveal is offered under: the order's [OrderCancelBinding], the backend and the signed-in trade
 * scope (identity, wallet, permissions, desk and delegate). The reveal resets when the key changes, so it never outlives
 * the order it was opened on, but fill progress alone does not reset it. The row hands this key, captured when it was
 * swiped, to [OrderActions.requestCancel]; the ViewModel refuses it unless the backend and scope still match.
 */
data class OrderCancelKey(
    val order: OrderCancelBinding,
    val backendUrl: String?,
    val scope: OrderScope?,
)

internal fun orderCancelKey(order: OrderDto, state: AppUiState): OrderCancelKey =
    OrderCancelKey(OrderCancelBinding.of(order), state.backendUrl, state.user?.let(OrderScope::from))

/**
 * Re-resolves the [offered] order from the current wallet-scoped snapshot. Returns the current row only when it is still
 * there under the same public ID with the same [OrderCancelBinding], and still passes [OrderForm.canCancel] (cancellable
 * status, permission, plan, active wallet); null otherwise, so a fill that makes the order terminal refuses. The cancel
 * dialog and the cancel request both act on the returned row, never on the offered one.
 */
internal fun resolveOrderCancel(offered: OrderDto, state: AppUiState): OrderDto? = resolveOrderCancel(OrderCancelBinding.of(offered), state)

internal fun resolveOrderCancel(offered: OrderCancelBinding, state: AppUiState): OrderDto? {
    val user = state.user ?: return null
    val selected = user.activeWalletPublicId ?: return null
    val current = state.snapshot?.orders.orEmpty().firstOrNull {
        it.publicId == offered.publicId && RecordFilters.walletMatches(it.walletPublicId, selected)
    } ?: return null
    if (OrderCancelBinding.of(current) != offered) return null
    return current.takeIf { OrderForm.canCancel(it, user) }
}
