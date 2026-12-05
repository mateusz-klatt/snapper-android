package ch.snapper.android

import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.PositionDto
import ch.snapper.android.features.positionactions.PositionActionForm
import ch.snapper.android.features.positionactions.PositionActionKind
import ch.snapper.android.features.records.RecordFilters
import java.math.BigDecimal

/**
 * What a position action is offered for: the row, its instrument and venue, cycle, wallet, mode, size and entry. A refresh that changes any of
 * these under the same public ID is a different position, and an action offered for the old one must not reach it.
 */
internal data class PositionBinding(
    val publicId: String,
    val instrumentPublicId: String,
    val instrument: String,
    val exchange: String,
    val cyclePublicId: String?,
    val walletPublicId: String?,
    val mode: String,
    val quantity: BigDecimal,
    val averagePrice: BigDecimal?,
) {
    companion object {
        fun of(position: PositionDto) = PositionBinding(position.publicId, position.instrumentPublicId, position.instrument,
            position.exchange, position.positionCyclePublicId, position.walletPublicId,
            position.mode, position.quantity.stripTrailingZeros(), position.averagePrice?.stripTrailingZeros())
    }
}

/** A row's action sheet stays open only while its position binding, backend, identity and trade scope are unchanged. */
internal data class PositionSheetKey(
    val position: PositionBinding,
    val backendUrl: String?,
    val scope: OrderScope?,
)

internal fun positionSheetKey(position: PositionDto, state: AppUiState): PositionSheetKey = PositionSheetKey(
    PositionBinding.of(position), state.backendUrl, state.user?.let(OrderScope::from),
)

/**
 * The position actions offered for [position], in the iOS action-sheet order: Close, Reduce, Attach SL / TP and Attach
 * trailing stop. Each is gated as before: market-data access, a position in the selected wallet's mode, and
 * [PositionActionForm.eligible] for the signed-in scope.
 */
internal fun eligiblePositionActions(position: PositionDto, state: AppUiState): List<PositionActionKind> {
    val user = state.user ?: return emptyList()
    if (!user.hasPermission("read:market_data")) return emptyList()
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId } ?: return emptyList()
    if (position.walletPublicId != wallet.publicId || position.mode != if (wallet.isPaper) "paper" else "live") return emptyList()
    val scope = OrderScope.from(user)
    val target = positionActionTarget(position)
    return PositionActionKind.entries.filter { PositionActionForm.eligible(scope, wallet, target, it) }
}

/**
 * Re-resolves the [offered] row from the current wallet-scoped snapshot at handoff. Returns the current position only if
 * it still has the same [PositionBinding] and [kind] is still eligible; null when it is gone, changed or ineligible.
 */
internal fun resolvePositionAction(offered: PositionDto, kind: PositionActionKind, state: AppUiState): PositionDto? {
    val selected = state.user?.activeWalletPublicId ?: return null
    val current = state.snapshot?.positions.orEmpty().firstOrNull {
        it.publicId == offered.publicId && RecordFilters.walletMatches(it.walletPublicId, selected)
    } ?: return null
    if (PositionBinding.of(current) != PositionBinding.of(offered)) return null
    return current.takeIf { kind in eligiblePositionActions(it, state) }
}
