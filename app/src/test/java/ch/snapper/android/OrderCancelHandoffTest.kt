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

    @Test fun resolveRefusesAnyChangeUnderTheSameId() {
        listOf(offered.copy(status = "partially_filled"), offered.copy(filledSize = BigDecimal("0.1")), offered.copy(price = BigDecimal("49000")),
            offered.copy(size = BigDecimal("1")), offered.copy(side = "sell"), offered.copy(planPublicId = "plan-2"),
            offered.copy(clientOrderId = "client-2"), offered.copy(instrument = "ETH-USD")).forEach { current ->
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
        assertNotEquals(key, orderCancelKey(offered.copy(status = "partially_filled"), state(offered)))
        assertNotEquals(key, orderCancelKey(offered, state(offered, backend = "https://b")))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(activeWalletPublicId = "w2"))))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(delegatePublicId = "delegate"))))
        assertNotEquals(key, orderCancelKey(offered, state(offered, user = user.copy(effectivePermissions = listOf("read:orders")))))
    }
}
