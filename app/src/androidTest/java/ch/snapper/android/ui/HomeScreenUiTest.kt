package ch.snapper.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.*
import ch.snapper.android.features.home.HomeState
import ch.snapper.android.features.live.LiveConnectionStatus
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class HomeScreenUiTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val base = Instant.parse("2026-10-16T12:00:00Z")

    @Test fun glanceRendersStatusBadgePositionsOrdersAlertAndPendingCount() {
        val permissions = listOf("read:system_status", "read:positions", "read:orders", "read:notifications", "read:signals", "submit:ai_review_decision")
        val user = UserDto("trader", "operator", "u1", activeWalletPublicId = "w1", delegatePublicId = "del-1", effectivePermissions = permissions)
        val markTime = "2026-10-16T11:58:00Z"
        val snapshot = DashboardSnapshot(
            user = user,
            wallets = listOf(WalletDto("w1", "Primary", isPaper = true)),
            positions = listOf(
                PositionDto(
                    "p1", "BTC-USD", "kraken", BigDecimal("0.25"), BigDecimal.ZERO, BigDecimal("50000"), BigDecimal("123.456789"),
                    markPrice = BigDecimal("50900.1"), walletPublicId = "w1", markStale = true, markAsOf = markTime, priceDecimals = 2,
                ),
                PositionDto(
                    "p2", "ETH-USD", "kraken", BigDecimal("1.5"), BigDecimal.ZERO, BigDecimal("3000"), BigDecimal("12.5"),
                    markPrice = BigDecimal("3020.3"), walletPublicId = "w1", markStale = false,
                ),
            ),
            orders = listOf(
                OrderDto("o1", "c1", "ETH-USD", "kraken", "buy", "open", "limit", BigDecimal("1.5"), BigDecimal.ZERO, "2026-10-16T11:59:00Z", walletPublicId = "w1"),
                OrderDto("o2", "c2", "BTC-USD", "kraken", "sell", "filled", "limit", BigDecimal("0.25"), BigDecimal("0.25"), "2026-10-16T11:58:00Z", walletPublicId = "w1"),
            ),
            alerts = listOf(AlertDto("a1", "2026-10-16T11:58:00Z", "order_fill_full", "high", true, "Order filled", "Bought ETH")),
        )
        val state = mutableStateOf(
            AppUiState(
                user = user,
                snapshot = snapshot,
                isRestoring = false,
                system = SystemState(permissions.toSet(), status = SystemFeedState(SystemSystemStatusDataDto("s1", SystemProcessStatusDto("running"), emptyMap(), listOf(SystemStrategyStatusPayloadDto("mean_rev", "running"))))),
                home = HomeState(LiveConnectionStatus.SUBSCRIBED, setOf("system.heartbeats."), base, base, base.plusSeconds(3), pendingAiReviewCount = 4),
            ),
        )
        var openedAiReviews = 0
        val actions = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })
        var runningLabel = ""
        var staleMarkLabel = ""
        var openPositionsLabel = ""
        var activeOrdersLabel = ""
        compose.setContent {
            runningLabel = stringResource(R.string.system_running)
            openPositionsLabel = stringResource(R.string.home_section_open_positions)
            activeOrdersLabel = stringResource(R.string.home_active_orders)
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT, LocalDisplayTimeZone provides ZoneOffset.UTC) {
                staleMarkLabel = stringResource(R.string.positions_mark_stale_as_of, markTime.displayTimestamp())
                SnapperTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        HomeScreen(state.value, actions) { openedAiReviews++ }
                    }
                }
            }
        }
        compose.onNodeWithTag("home.connection").assertTextContains("Connected · 3 seconds ago")
        compose.onNodeWithTag("home.latestAlert").assertTextContains("Order filled")
        compose.onNodeWithTag("home.traderStatus").assertTextContains(runningLabel)
        val positionsTile = compose.onNodeWithTag("home.stat.open_positions", useUnmergedTree = true)
        val ordersTile = compose.onNodeWithTag("home.stat.active_orders", useUnmergedTree = true)
        positionsTile.onChildren().assertCountEquals(2).also { it[0].assertTextEquals(openPositionsLabel); it[1].assertTextEquals("2") }
        ordersTile.onChildren().assertCountEquals(2).also { it[0].assertTextEquals(activeOrdersLabel); it[1].assertTextEquals("1") }
        val positionsTop = positionsTile.fetchSemanticsNode().positionInRoot
        val ordersTop = ordersTile.fetchSemanticsNode().positionInRoot
        assertEquals("stat tiles share one grid row", positionsTop.y, ordersTop.y)
        assertTrue("Open Positions sits in the first column", positionsTop.x < ordersTop.x)
        compose.onNodeWithTag("home.aiReviews.pendingCount").assertTextEquals("4")
        compose.onNodeWithTag("home.entry.ai_reviews").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, openedAiReviews) }
        compose.onNodeWithTag("home.positions").assertExists()
        compose.onNode(hasText(openPositionsLabel) and hasAnyAncestor(hasTestTag("home.positions"))).assertExists()
        val positionRows = compose.onAllNodesWithTag("home.positions.row").assertCountEquals(2)
        positionRows[0].performScrollTo().assertTextContains("BTC-USD")
            .assertTextContains(positionUsd(BigDecimal("123.456789"), Locale.ROOT))
            .assertTextContains("50900.10").assertTextContains(staleMarkLabel)
        positionRows[1].performScrollTo().assertTextContains("ETH-USD")
        compose.onNodeWithTag("position.p2.mark-staleness", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("home.orders").assertExists()
        val orderRows = compose.onAllNodesWithTag("home.orders.row").assertCountEquals(2)
        orderRows[0].performScrollTo().assertTextContains("ETH-USD")
        orderRows[1].performScrollTo().assertTextContains("BTC-USD")

        compose.runOnIdle {
            state.value = state.value.copy(home = state.value.home.copy(status = LiveConnectionStatus.STOPPED, lastHeartbeatAt = null, connectedAt = null))
        }
        compose.onNodeWithTag("home.connection").performScrollTo().assertTextEquals("Disconnected")
    }

    @Test fun sectionsFollowTheIosHomeOrder() {
        val user = fullUser()
        val position = PositionDto("p1", "BTC-USD", "kraken", BigDecimal.ONE, BigDecimal.ZERO, BigDecimal("50000"), BigDecimal.TEN, walletPublicId = "w1")
        val order = OrderDto("o1", "c1", "ETH-USD", "kraken", "buy", "open", "limit", BigDecimal.ONE, BigDecimal.ZERO, "2026-10-16T11:59:00Z", walletPublicId = "w1")
        val alert = AlertDto("a1", "2026-10-16T11:58:00Z", "order_fill_full", "high", true, "Order filled", "Bought ETH")
        val status = SystemSystemStatusDataDto("s1", SystemProcessStatusDto("running"), emptyMap(), emptyList())
        show(
            AppUiState(
                user = user,
                snapshot = DashboardSnapshot(user, listOf(WalletDto("w1", "Primary", isPaper = true)), listOf(position), listOf(order), listOf(alert)),
                isRestoring = false,
                system = SystemState(user.effectivePermissions.orEmpty().toSet(), status = SystemFeedState(status)),
                home = HomeState(pendingAiReviewCount = 2),
            ),
        )
        val tags = listOf("wallet.picker", "home.latestAlert", "home.entry.market", "home.connection", "home.traderStatus") +
            ENTRIES.drop(1).map { "home.entry.$it" } + listOf("home.positions", "home.orders")
        val tops = tags.map { tag -> compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y }
        tops.zipWithNext().forEachIndexed { index, (above, below) ->
            assertTrue("${tags[index]} should sit above ${tags[index + 1]}", above < below)
        }
    }

    @Test fun statTileForAnUnreadableSurfaceIsLeftOut() {
        val user = fullUser(setOf("read:positions"))
        val order = OrderDto("o1", "c1", "ETH-USD", "kraken", "buy", "open", "limit", BigDecimal.ONE, BigDecimal.ZERO, "2026-10-16T11:59:00Z", walletPublicId = "w1")
        val status = SystemSystemStatusDataDto("s1", SystemProcessStatusDto("running"), emptyMap(), emptyList())
        show(
            AppUiState(
                user = user,
                snapshot = DashboardSnapshot(user, listOf(WalletDto("w1", "Primary", isPaper = true)), emptyList(), listOf(order), emptyList()),
                isRestoring = false,
                system = SystemState(user.effectivePermissions.orEmpty().toSet(), status = SystemFeedState(status)),
            ),
        )
        compose.onNodeWithTag("home.stat.open_positions", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("home.stat.active_orders", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("home.positions").assertDoesNotExist()
    }

    @Test fun marketCardNeedsMarketData() = assertGate("market", revoke = setOf("read:market_data"))

    @Test fun healthCardNeedsSystemStatus() = assertGate("health", revoke = setOf("read:system_status"))

    @Test fun backtestsCardNeedsBacktestsPermission() = assertGate("backtests", revoke = setOf("read:backtests"))

    @Test fun backtestsCardNeedsAnActiveWallet() = assertGate("backtests", user = fullUser().copy(activeWalletPublicId = null))

    @Test fun processesCardNeedsProcessesPermissionNotSystemStatus() = assertGate("processes", revoke = setOf("read:processes"))

    @Test fun aiReviewsCardNeedsAuditPermissionOrDelegate() =
        assertGate("ai_reviews", user = fullUser(setOf("read:ai_reviews")).copy(delegatePublicId = null))

    @Test fun aiReviewsCardHiddenForDelegateThatCannotDecide() = assertGate("ai_reviews", revoke = setOf("read:ai_reviews"))

    @Test fun aiReviewsCardShownForDelegateThatCanDecide() {
        show(AppUiState(user = fullUser(setOf("read:ai_reviews")).copy(
            effectivePermissions = ALL_PERMISSIONS - "read:ai_reviews" + "submit:ai_review_decision"), isRestoring = false))
        ENTRIES.forEach { compose.onNodeWithTag("home.entry.$it").assertExists() }
    }

    @Test fun strategiesCardNeedsStrategiesPermission() = assertGate("strategies", revoke = setOf("read:strategies"))

    @Test fun usersCardNeedsUsersPermission() = assertGate("users", revoke = setOf("read:users", "manage:users"))

    @Test fun usersCardOpensForManageUsersAlone() {
        show(AppUiState(user = fullUser(setOf("read:users")).copy(effectivePermissions = listOf("manage:users")), isRestoring = false))
        compose.onNodeWithTag("home.entry.users").assertExists()
        (ENTRIES - "users").forEach { compose.onNodeWithTag("home.entry.$it").assertDoesNotExist() }
    }

    @Test fun delegatesCardNeedsAiIntegrationPermission() = assertGate("delegates", revoke = setOf("read:ai_integration"))

    private fun fullUser(revoke: Set<String> = emptySet()) =
        UserDto("admin", "admin", "u1", activeWalletPublicId = "w1", delegatePublicId = "del-1", effectivePermissions = ALL_PERMISSIONS - revoke)

    /** Shows Home without [entry]'s permission: only that card (and [alsoHidden] ones sharing the gate) disappear. */
    private fun assertGate(entry: String, revoke: Set<String> = emptySet(), user: UserDto = fullUser(revoke), alsoHidden: Set<String> = emptySet()) {
        show(AppUiState(user = user, isRestoring = false))
        compose.onNodeWithTag("home.entry.$entry").assertDoesNotExist()
        (ENTRIES - entry - alsoHidden).forEach { compose.onNodeWithTag("home.entry.$it").assertExists() }
    }

    private fun show(state: AppUiState) {
        val actions = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })
        compose.setContent {
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT, LocalDisplayTimeZone provides ZoneOffset.UTC) {
                SnapperTheme { Column(Modifier.verticalScroll(rememberScrollState())) { HomeScreen(state, actions) } }
            }
        }
    }

    private companion object {
        /** Entry tags in the iOS `HomeView.swift` order. */
        val ENTRIES = listOf("market", "health", "backtests", "processes", "ai_reviews", "strategies", "users", "delegates")
        val ALL_PERMISSIONS = listOf(
            "read:system_status", "read:positions", "read:orders", "read:notifications", "read:signals", "read:market_data",
            "read:backtests", "read:processes", "read:ai_reviews", "read:strategies", "read:users", "read:ai_integration",
        )
    }
}
