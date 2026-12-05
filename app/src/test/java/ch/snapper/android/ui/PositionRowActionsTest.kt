package ch.snapper.android.ui

import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.eligiblePositionActions
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.positionactions.PositionActionKind
import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PositionRowActionsTest {
    private val trader = listOf("read:positions", "read:market_data", "create:orders")
    private val wallet = WalletDto("w", "Paper", isPaper = true)
    private val full = PositionDto("p", "BTC-USD", "kraken", BigDecimal("2"), BigDecimal.ZERO, averagePrice = BigDecimal("100"),
        walletPublicId = "w", instrumentPublicId = "i", mode = "paper", positionCyclePublicId = "cycle")

    private fun state(permissions: List<String> = trader, position: PositionDto = full, wallets: List<WalletDto> = listOf(wallet), active: String? = "w"): AppUiState {
        val user = UserDto("trader", "viewer", "u", activeWalletPublicId = active, effectivePermissions = permissions)
        return AppUiState(user = user, isRestoring = false, snapshot = DashboardSnapshot(user, wallets, listOf(position), emptyList(), emptyList()))
    }

    @Test fun eligibleActionsFollowTheIosSheetOrder() {
        assertEquals(listOf(PositionActionKind.CLOSE, PositionActionKind.REDUCE, PositionActionKind.BRACKET, PositionActionKind.TRAILING),
            eligiblePositionActions(full, state()))
    }

    @Test fun plansNeedACycleAndAnEntryPrice() {
        val bare = full.copy(positionCyclePublicId = null)
        assertEquals(listOf(PositionActionKind.CLOSE, PositionActionKind.REDUCE), eligiblePositionActions(bare, state(position = bare)))
        val unpriced = full.copy(averagePrice = null)
        assertEquals(listOf(PositionActionKind.CLOSE, PositionActionKind.REDUCE), eligiblePositionActions(unpriced, state(position = unpriced)))
    }

    @Test fun everyGateHidesAllActions() {
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(full, AppUiState(isRestoring = false)))
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(full, state(permissions = trader - "read:market_data")))
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(full, state(permissions = trader - "create:orders")))
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(full, state(wallets = listOf(wallet.copy(isPaper = false)))))
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(full, state(active = "other")))
        val flat = full.copy(quantity = BigDecimal.ZERO)
        assertEquals(emptyList<PositionActionKind>(), eligiblePositionActions(flat, state(position = flat)))
    }

    @Test fun directionFollowsTheQuantitySign() {
        assertEquals(R.string.positions_direction_long, positionDirectionRes(BigDecimal("0.5")))
        assertEquals(R.string.positions_direction_short, positionDirectionRes(BigDecimal("-3")))
        assertEquals(R.string.positions_direction_flat, positionDirectionRes(BigDecimal.ZERO))
    }

    @Test fun unrealizedPnlIsUsdWithTwoDigitsAndNoRounding() {
        assertEquals("$1,234.50", positionUsd(BigDecimal("1234.5"), Locale.US))
        assertEquals("-$0.12345", positionUsd(BigDecimal("-0.12345"), Locale.US))
        assertEquals("$7.00", positionUsd(BigDecimal("7"), Locale.US))
        assertEquals("—", positionUsd(null, Locale.US))
    }
}
