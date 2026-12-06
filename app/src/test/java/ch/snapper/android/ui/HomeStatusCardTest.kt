package ch.snapper.android.ui

import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.home.HomeGlanceReducer
import ch.snapper.android.features.home.HomeStat
import ch.snapper.android.features.home.HomeStatTile
import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStatusCardTest {
    private val positions = listOf(
        PositionDto("p1", "BTC-USD", "kraken", BigDecimal.ONE, BigDecimal.ZERO, walletPublicId = "w1"),
        PositionDto("p2", "ETH-USD", "kraken", BigDecimal.ONE, BigDecimal.ZERO, walletPublicId = "w1"),
    )
    private val orders = listOf(
        OrderDto("o1", "c1", "BTC-USD", "kraken", "buy", "open", "limit", BigDecimal.ONE, BigDecimal.ZERO, "2026-10-16T12:00:00Z", walletPublicId = "w1"),
    )

    private fun tiles(vararg permissions: String): List<HomeStat> {
        val user = UserDto("op", "operator", "u1", activeWalletPublicId = "w1", effectivePermissions = permissions.toList())
        val state = AppUiState(user = user, snapshot = DashboardSnapshot(user, emptyList(), positions, orders, emptyList()))
        return HomeGlanceReducer.statTiles(HomeGlanceReducer.derive(state))
    }

    @Test fun tilesFollowTheIosGridOrderWithCounts() {
        assertEquals(
            listOf(HomeStat(HomeStatTile.OPEN_POSITIONS, 2), HomeStat(HomeStatTile.ACTIVE_ORDERS, 1)),
            tiles("read:positions", "read:orders"),
        )
    }

    @Test fun tileForAnUnreadableSurfaceIsLeftOutNotZeroed() {
        assertEquals(listOf(HomeStat(HomeStatTile.ACTIVE_ORDERS, 1)), tiles("read:orders"))
        assertEquals(listOf(HomeStat(HomeStatTile.OPEN_POSITIONS, 2)), tiles("read:positions"))
        assertEquals(emptyList<HomeStat>(), tiles("read:system_status"))
    }

    @Test fun readableSurfaceWithNothingOpenStillShowsAZeroTile() {
        val user = UserDto("op", "operator", "u1", activeWalletPublicId = "w1", effectivePermissions = listOf("read:positions", "read:orders"))
        val state = AppUiState(user = user, snapshot = DashboardSnapshot(user, emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals(
            listOf(HomeStat(HomeStatTile.OPEN_POSITIONS, 0), HomeStat(HomeStatTile.ACTIVE_ORDERS, 0)),
            HomeGlanceReducer.statTiles(HomeGlanceReducer.derive(state)),
        )
    }

    @Test fun tileLabelsAndTagsMatchIosKeys() {
        assertEquals(R.string.home_section_open_positions, homeStatLabelRes(HomeStatTile.OPEN_POSITIONS))
        assertEquals(R.string.home_active_orders, homeStatLabelRes(HomeStatTile.ACTIVE_ORDERS))
        assertEquals("home.stat.open_positions", homeStatTag(HomeStatTile.OPEN_POSITIONS))
        assertEquals("home.stat.active_orders", homeStatTag(HomeStatTile.ACTIVE_ORDERS))
    }

    @Test fun unrealizedPnlIsUsdCurrencyForPositiveNegativeZeroAndUnknown() {
        assertEquals("$123.456789", positionUsd(BigDecimal("123.456789"), Locale.US))
        assertEquals("-$42.50", positionUsd(BigDecimal("-42.5"), Locale.US))
        assertEquals("$0.00", positionUsd(BigDecimal.ZERO, Locale.US))
        assertEquals("$0.00", positionUsd(BigDecimal("0.000"), Locale.US))
        assertEquals("—", positionUsd(null, Locale.US))
    }
}
