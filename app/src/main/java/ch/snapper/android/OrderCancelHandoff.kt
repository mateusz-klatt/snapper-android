package ch.snapper.android

import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.features.records.RecordFilters

/**
 * What a swipe-to-cancel is offered under: the exact order row (its public ID, status, wallet and every other field), the
 * backend and the signed-in trade scope (identity, wallet, permissions, desk and delegate). A swipe reveal is reset when
 * the key changes, so a reveal never outlives the row it was opened on.
 */
internal data class OrderCancelKey(
    val order: OrderDto,
    val backendUrl: String?,
    val scope: OrderScope?,
)

internal fun orderCancelKey(order: OrderDto, state: AppUiState): OrderCancelKey =
    OrderCancelKey(order, state.backendUrl, state.user?.let(OrderScope::from))

/**
 * Re-resolves the [offered] order from the current wallet-scoped snapshot. Returns the current row only when it is still
 * there under the same public ID, unchanged in every field (a new status, fill, price or wallet is a different order), and
 * still cancellable by the signed-in user ([OrderForm.canCancel]); null otherwise. The cancel dialog and the cancel
 * request both act on the returned row, never on the offered one.
 */
internal fun resolveOrderCancel(offered: OrderDto, state: AppUiState): OrderDto? {
    val user = state.user ?: return null
    val selected = user.activeWalletPublicId ?: return null
    val current = state.snapshot?.orders.orEmpty().firstOrNull {
        it.publicId == offered.publicId && RecordFilters.walletMatches(it.walletPublicId, selected)
    } ?: return null
    if (current != offered) return null
    return current.takeIf { OrderForm.canCancel(it, user) }
}
