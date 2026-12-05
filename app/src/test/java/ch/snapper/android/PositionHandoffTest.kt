package ch.snapper.android

import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.positionactions.PositionActionKind
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PositionHandoffTest {
    private val trader = listOf("read:positions", "read:market_data", "create:orders")
    private val user = UserDto("trader", "viewer", "u", activeWalletPublicId = "w", effectivePermissions = trader)
    private val paper = WalletDto("w", "Paper", isPaper = true)
    private val other = WalletDto("w2", "Other", isPaper = true)
    private val offered = PositionDto("p", "BTC-USD", "kraken", BigDecimal("2"), BigDecimal.ZERO, averagePrice = BigDecimal("100"),
        unrealizedPnl = BigDecimal("5"), walletPublicId = "w", instrumentPublicId = "i", mode = "paper", positionCyclePublicId = "cycle")

    private fun state(current: PositionDto? = offered, user: UserDto = this.user, backend: String = "https://a") = AppUiState(
        user = user, isRestoring = false, backendUrl = backend,
        snapshot = DashboardSnapshot(user, listOf(paper, other), listOfNotNull(current), emptyList(), emptyList()),
    )

    @Test fun resolveReturnsTheCurrentRowWhenOnlyLiveValuesMoved() {
        val current = offered.copy(unrealizedPnl = BigDecimal("-3"), markPrice = BigDecimal("98"), quantity = BigDecimal("2.000"))
        assertSame(current, resolvePositionAction(offered, PositionActionKind.TRAILING, state(current)))
    }

    @Test fun resolveRefusesANewCycleSizeOrEntryUnderTheSameId() {
        listOf(offered.copy(positionCyclePublicId = "cycle-2"), offered.copy(quantity = BigDecimal("1")),
            offered.copy(averagePrice = BigDecimal("101")), offered.copy(mode = "live"),
            offered.copy(instrumentPublicId = "instrument-2"), offered.copy(instrument = "ETH-USD"), offered.copy(exchange = "other")).forEach { current ->
            assertNull(current.toString(), resolvePositionAction(offered, PositionActionKind.CLOSE, state(current)))
        }
    }

    @Test fun resolveRefusesAGoneOrOutOfScopeRow() {
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, state(null)))
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, state(user = user.copy(activeWalletPublicId = "w2"))))
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, state(user = user.copy(activeWalletPublicId = null))))
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, AppUiState(isRestoring = false)))
    }

    @Test fun resolveRechecksEligibility() {
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, state(user = user.copy(effectivePermissions = trader - "create:orders"))))
        assertNull(resolvePositionAction(offered, PositionActionKind.CLOSE, state(user = user.copy(effectivePermissions = trader - "read:market_data"))))
        val bare = offered.copy(positionCyclePublicId = null)
        assertNull(resolvePositionAction(bare, PositionActionKind.BRACKET, state(bare)))
        assertSame(bare, resolvePositionAction(bare, PositionActionKind.REDUCE, state(bare)))
    }

    @Test fun sheetKeyFollowsBindingScopeIdentityAndBackendButNotLiveValues() {
        val key = positionSheetKey(offered, state())
        assertEquals(key, positionSheetKey(offered.copy(unrealizedPnl = BigDecimal.ONE, markStale = true), state()))
        assertNotEquals(key, positionSheetKey(offered.copy(positionCyclePublicId = "cycle-2"), state()))
        assertNotEquals(key, positionSheetKey(offered.copy(instrumentPublicId = "instrument-2"), state()))
        assertNotEquals(key, positionSheetKey(offered, state(user = user.copy(activeWalletPublicId = "w2"))))
        assertNotEquals(key, positionSheetKey(offered, state(user = user.copy(effectivePermissions = trader - "create:orders"))))
        assertNotEquals(key, positionSheetKey(offered, state(user = user.copy(publicId = "u2"))))
        assertNotEquals(key, positionSheetKey(offered, state(user = user.copy(delegatePublicId = "d"))))
        assertNotEquals(key, positionSheetKey(offered, state(backend = "https://b")))
    }
}
