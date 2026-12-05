package ch.snapper.android

import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class OrderCancelHandoffTest {
    private val trader = listOf("read:orders", "cancel:orders")
    private val user = UserDto("trader", "operator", "u", activeWalletPublicId = "w", effectivePermissions = trader)
    private val offered = OrderDto("o", "client", "BTC-USD", "kraken", "buy", "open", "limit", BigDecimal("0.25"), BigDecimal.ZERO,
        "2026-10-15T12:00:00Z", price = BigDecimal("50000"), planPublicId = "plan", walletPublicId = "w")

    private fun state(vararg rows: OrderDto, user: UserDto = this.user, backend: String = "https://a") = AppUiState(
        user = user, isRestoring = false, backendUrl = backend,
        snapshot = DashboardSnapshot(user, listOf(WalletDto("w", "Paper", isPaper = true)), emptyList(), rows.toList(), emptyList()),
    )

    @Test fun resolveReturnsTheCurrentRowWhenItIsUnchangedAndCancellable() {
        val current = offered.copy()
        assertSame(current, resolveOrderCancel(offered, state(offered.copy(publicId = "other"), current)))
    }

    @Test fun aPartialFillBetweenSwipeAndConfirmStillResolvesToTheCurrentRow() {
        val current = offered.copy(status = "partially_filled", filledSize = BigDecimal("0.1"), averagePrice = BigDecimal("49990"),
            size = BigDecimal("0.250"), price = BigDecimal("50000.00"))
        assertSame(current, resolveOrderCancel(offered, state(current)))
    }

    @Test fun aTerminalStatusRefuses() {
        listOf("filled", "cancelled", "canceled", "rejected", "expired").forEach { status ->
            assertNull(status, resolveOrderCancel(offered, state(offered.copy(status = status, filledSize = offered.size))))
        }
    }

    @Test fun anAmendmentOrOtherIntentChangeRefuses() {
        listOf(offered.copy(price = BigDecimal("49000")), offered.copy(price = null), offered.copy(size = BigDecimal("1")),
            offered.copy(side = "sell"), offered.copy(orderType = "market"), offered.copy(instrument = "ETH-USD"),
            offered.copy(exchange = "other"), offered.copy(planPublicId = "plan-2")).forEach { current ->
            assertNull(current.toString(), resolveOrderCancel(offered, state(current)))
        }
    }

    @Test fun resolveRefusesAGoneTerminalOrOutOfScopeRow() {
        assertNull(resolveOrderCancel(offered, state()))
        assertNull(resolveOrderCancel(offered.copy(status = "filled"), state(offered.copy(status = "filled"))))
        assertNull(resolveOrderCancel(offered, state(offered, user = user.copy(activeWalletPublicId = "w2"))))
        assertNull(resolveOrderCancel(offered, state(offered, user = user.copy(activeWalletPublicId = null))))
        val moved = offered.copy(walletPublicId = "w2")
        assertNull(resolveOrderCancel(moved, state(moved)))
        assertNull(resolveOrderCancel(offered, AppUiState(isRestoring = false)))
    }

    @Test fun resolveRechecksTheCancelGates() {
        assertNull(resolveOrderCancel(offered, state(offered, user = user.copy(effectivePermissions = listOf("read:orders")))))
        val unplanned = offered.copy(planPublicId = " ")
        assertNull(resolveOrderCancel(unplanned, state(unplanned)))
    }

    @Test fun cancelKeyFollowsTheRowBackendAndTradeScope() {
        val key = orderCancelKey(offered, state(offered))
        assertEquals(key, orderCancelKey(offered.copy(), state(offered)))
        assertEquals(key, orderCancelKey(offered.copy(status = "partially_filled", filledSize = BigDecimal("0.1")), state(offered)))
        assertNotEquals(key, orderCancelKey(offered.copy(price = BigDecimal("49000")), state(offered)))
        assertNotEquals(key, orderCancelKey(offered, state(offered, backend = "https://b")))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(activeWalletPublicId = "w2"))))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(delegatePublicId = "delegate"))))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(effectivePermissions = listOf("read:orders")))))
    }
}
