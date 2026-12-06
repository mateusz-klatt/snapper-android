package ch.snapper.android.ui

import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.aireviews.AiReviewsActions
import ch.snapper.android.features.aireviews.AiReviewsState
import ch.snapper.android.features.desks.DeskActions
import ch.snapper.android.features.desks.DeskState
import ch.snapper.android.features.notifications.NotificationDefaultRow
import ch.snapper.android.features.notifications.NotificationDefaultsActions
import ch.snapper.android.features.notifications.NotificationDefaultsState
import ch.snapper.android.features.operations.ProcessOperation
import ch.snapper.android.features.operations.ProcessesActions
import ch.snapper.android.features.operations.ProcessesState
import ch.snapper.android.features.pnl.PnlActions
import ch.snapper.android.features.pnl.PnlState
import ch.snapper.android.features.records.OrderSegment
import ch.snapper.android.features.records.RecordsActions
import ch.snapper.android.features.records.RecordsState
import ch.snapper.android.features.signals.SignalsActions
import ch.snapper.android.features.signals.SignalsState
import ch.snapper.android.features.accounts.VenueAccountsState
import ch.snapper.android.features.system.SystemActions
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every screen iOS makes `.refreshable` pulls to the refresh behind its visible Refresh control and honours its gate;
 * its indicator shows only for the user's own pull and ends with that load, never for background loads (#39 review).
 */
class PullRefreshTest {
    private val calls = mutableListOf<String>()
    private val actions = AppActions(
        login = { _, _ -> }, refresh = { calls += "snapshot" }, selectWallet = {}, logout = {}, saveBackend = {},
        selectLocale = {}, clearError = {}, loadMarket = { _, _, _ -> },
        desks = DeskActions({ calls += "desks" }, {}, {}, {}),
        system = SystemActions { calls += "system.${it.name}" },
        records = RecordsActions(refreshExecutions = { calls += "executions" }),
        notificationDefaults = NotificationDefaultsActions({ calls += "notifications" }, { _, _ -> }, { _, _ -> }, {}),
        signals = SignalsActions({ calls += "signals" }, {}),
        pnl = PnlActions({ calls += "pnl" }, {}, {}, {}),
        refreshVenueAccounts = { calls += "accounts" },
        processes = ProcessesActions({ calls += "processes" }, { _, _ -> }, {}, {}),
        aiReviews = AiReviewsActions(refresh = { calls += "aiReviews" }),
        loadHome = { calls += "home" },
        loadCatalog = { calls += "catalog" },
    )
    private val admin = UserDto(
        "admin", "admin", "u1", activeWalletPublicId = "w1",
        effectivePermissions = listOf("read:system_status", "read:backtests", "read:strategies", "read:users", "read:ai_integration"),
    )
    private val idle = AppUiState(user = admin, notificationDefaults = NotificationDefaultsState(active = true))

    private fun pulled(route: Route, state: AppUiState = idle, timeline: Boolean = false): List<String> {
        calls.clear()
        route.pullRefresh(state, actions, timeline)!!.onRefresh()
        return calls.toList()
    }

    @Test
    fun everyIosRefreshableScreenOnAndroidPullsToRefreshAndNoOtherDoes() {
        val refreshable = setOf(
            Route.HOME, Route.POSITIONS, Route.ORDERS, Route.ALERTS, Route.ACCOUNTS, Route.SIGNALS, Route.HEALTH,
            Route.BACKTESTS, Route.STRATEGIES, Route.USERS, Route.DELEGATES, Route.PROCESSES, Route.AI_REVIEWS, Route.DESKS,
            Route.NOTIFICATIONS,
        )
        Route.entries.forEach { route ->
            val refresh = route.pullRefresh(idle, actions, false)
            if (route in refreshable) {
                assertNotNull(route.name, refresh)
                assertTrue(route.name, refresh!!.enabled)
                assertFalse(route.name, refresh.loading)
                assertFalse(route.name, refresh.refreshing(PullIndicator()))
            } else {
                assertNull(route.name, refresh)
            }
        }
        assertNull(Route.ALERT_DETAIL.pullRefresh(idle, actions, true))
    }

    @Test
    fun eachScreenPullsTheRefreshBehindItsVisibleRefreshControl() {
        assertEquals(listOf("snapshot"), pulled(Route.HOME))
        assertEquals(listOf("snapshot"), pulled(Route.POSITIONS))
        assertEquals(listOf("pnl"), pulled(Route.POSITIONS, timeline = true))
        assertEquals(listOf("snapshot"), pulled(Route.ORDERS))
        assertEquals(listOf("snapshot", "executions"), pulled(Route.ORDERS, idle.copy(records = RecordsState(OrderSegment.FILLS))))
        assertEquals(listOf("snapshot"), pulled(Route.ALERTS))
        assertEquals(listOf("accounts"), pulled(Route.ACCOUNTS))
        assertEquals(listOf("signals"), pulled(Route.SIGNALS))
        assertEquals(listOf("processes"), pulled(Route.PROCESSES))
        assertEquals(listOf("aiReviews"), pulled(Route.AI_REVIEWS))
        assertEquals(listOf("desks"), pulled(Route.DESKS))
        assertEquals(listOf("notifications"), pulled(Route.NOTIFICATIONS))
        assertEquals(listOf("system.HEALTH"), pulled(Route.HEALTH))
        assertEquals(listOf("system.BACKTESTS"), pulled(Route.BACKTESTS))
        assertEquals(listOf("system.STRATEGIES"), pulled(Route.STRATEGIES))
        assertEquals(listOf("system.USERS"), pulled(Route.USERS))
        assertEquals(listOf("system.DELEGATES"), pulled(Route.DELEGATES))
        assertEquals("desk.pullToRefresh", Route.DESKS.pullRefresh(idle, actions, false)!!.tag)
        assertEquals("signals.pullToRefresh", Route.SIGNALS.pullRefresh(idle, actions, false)!!.tag)
    }

    /** Each screen's own loading flag, as background work (heartbeats, polls, live events) or a pull sets it. */
    private val loading = mapOf(
        Route.HOME to idle.copy(system = SystemState(status = SystemFeedState(isLoading = true))),
        Route.POSITIONS to idle.copy(isLoading = true),
        Route.ORDERS to idle.copy(isLoading = true),
        Route.ALERTS to idle.copy(isLoading = true),
        Route.ACCOUNTS to idle.copy(venueAccounts = VenueAccountsState(loading = true)),
        Route.SIGNALS to idle.copy(signals = SignalsState(loading = true)),
        Route.PROCESSES to idle.copy(processes = ProcessesState(loading = true)),
        Route.AI_REVIEWS to idle.copy(aiReviews = AiReviewsState(pendingLoading = true)),
        Route.DESKS to idle.copy(desks = DeskState(loading = true)),
        Route.NOTIFICATIONS to idle.copy(notificationDefaults = NotificationDefaultsState(loading = true, active = true)),
        Route.HEALTH to idle.copy(system = SystemState(health = SystemFeedState(isLoading = true))),
        Route.BACKTESTS to idle.copy(system = SystemState(backtests = SystemFeedState(isLoading = true))),
        Route.STRATEGIES to idle.copy(system = SystemState(strategies = SystemFeedState(isLoading = true))),
        Route.USERS to idle.copy(system = SystemState(users = SystemFeedState(isLoading = true))),
        Route.DELEGATES to idle.copy(system = SystemState(delegates = SystemFeedState(isLoading = true))),
    )

    @Test
    fun eachScreenWatchesItsOwnLoadingFlag() {
        loading.forEach { (route, state) ->
            assertTrue(route.name, route.pullRefresh(state, actions, false)!!.loading)
            assertFalse(route.name, route.pullRefresh(idle, actions, false)!!.loading)
        }
        assertTrue(Route.HOME.pullRefresh(idle.copy(isLoading = true), actions, false)!!.loading)
        assertTrue(Route.POSITIONS.pullRefresh(idle.copy(pnl = PnlState(loading = true)), actions, true)!!.loading)
        assertFalse(Route.POSITIONS.pullRefresh(idle.copy(isLoading = true), actions, true)!!.loading)
        assertFalse(Route.POSITIONS.pullRefresh(idle.copy(pnl = PnlState(loading = true)), actions, false)!!.loading)
        val fills = idle.copy(records = RecordsState(OrderSegment.FILLS, isLoading = true))
        assertTrue(Route.ORDERS.pullRefresh(fills, actions, false)!!.loading)
        assertFalse(Route.ORDERS.pullRefresh(fills.copy(records = RecordsState(OrderSegment.OPEN, isLoading = true)), actions, false)!!.loading)
    }

    /**
     * Replays what the box sees: the user pulls through [gateState] (or not, when [pull] is false), then the screen's
     * flag runs through [flags]. Returns the `isRefreshing` after the pull and after each flag value.
     */
    private fun indicator(route: Route, gateState: AppUiState, pull: Boolean, vararg flags: AppUiState): List<Boolean> {
        val gate = route.pullRefresh(gateState, actions, false)!!
        var indicator = PullIndicator()
        if (pull && gate.enabled) indicator = indicator.start(gate.loading)
        val shown = mutableListOf(gate.refreshing(indicator))
        flags.forEach { state ->
            val refresh = route.pullRefresh(state, actions, false)!!
            indicator = indicator.observe(refresh.loading)
            shown += refresh.refreshing(indicator)
        }
        return shown
    }

    @Test
    fun aBackgroundLoadShowsNoPullIndicator() {
        loading.forEach { (route, state) ->
            assertEquals(route.name, listOf(false, false, false, false), indicator(route, idle, false, state, idle, state))
        }
    }

    @Test
    fun aPullShowsTheIndicatorUntilItsLoadEnds() {
        loading.forEach { (route, state) ->
            assertEquals(route.name, listOf(true, true, false, false), indicator(route, idle, true, state, idle, state))
        }
        val home = idle.copy(isLoading = true)
        val status = idle.copy(system = SystemState(status = SystemFeedState(isLoading = true)))
        assertEquals(listOf(true, true, true, false), indicator(Route.HOME, idle, true, home, status, idle))
    }

    @Test
    fun aClosedGatePullShowsNothing() {
        val closed = listOf(
            Route.HOME to idle.copy(isLoading = true),
            Route.DESKS to idle.copy(desks = DeskState(submitting = true)),
            Route.SIGNALS to idle.copy(signals = SignalsState(loading = true)),
            Route.HEALTH to idle.copy(user = admin.copy(effectivePermissions = emptyList())),
        )
        closed.forEach { (route, state) ->
            assertEquals(route.name, listOf(false, false), indicator(route, state, true, state))
        }
    }

    @Test
    fun aPullWhoseLoadNeverStartsExpiresAndALoadInFlightDoesNot() {
        val pulled = PullIndicator().start(loading = false)
        assertTrue(pulled.pulling)
        assertEquals(PullIndicator(), pulled.expire())
        assertEquals(pulled, pulled.observe(loading = false))
        val loadingPull = pulled.observe(loading = true)
        assertEquals(PullIndicator(pulling = true, sawLoading = true), loadingPull)
        assertEquals(loadingPull, loadingPull.expire())
        assertEquals(PullIndicator(), loadingPull.observe(loading = false))
        assertEquals(PullIndicator(pulling = true, sawLoading = true), PullIndicator().start(loading = true))
        assertEquals(PullIndicator(), PullIndicator().observe(loading = true))
        assertEquals(PullIndicator(), PullIndicator().expire())
    }

    @Test
    fun aClosedGateMakesThePullANoOp() {
        val closed = listOf(
            Route.HOME to idle.copy(isLoading = true),
            Route.POSITIONS to idle.copy(isLoading = true),
            Route.ALERTS to idle.copy(isLoading = true),
            Route.DESKS to idle.copy(desks = DeskState(submitting = true)),
            Route.PROCESSES to idle.copy(processes = ProcessesState(operations = mapOf("p" to ProcessOperation(pending = true)))),
            Route.NOTIFICATIONS to idle.copy(notificationDefaults = NotificationDefaultsState(active = false)),
            Route.NOTIFICATIONS to idle.copy(notificationDefaults = NotificationDefaultsState(
                rows = listOf(NotificationDefaultRow("order_rejected", pending = true)), active = true,
            )),
            Route.SIGNALS to idle.copy(signals = SignalsState(loading = true)),
            Route.ACCOUNTS to idle.copy(venueAccounts = VenueAccountsState(loading = true)),
            Route.AI_REVIEWS to idle.copy(aiReviews = AiReviewsState(auditLoading = true)),
            Route.HEALTH to idle.copy(user = admin.copy(effectivePermissions = emptyList())),
            Route.BACKTESTS to idle.copy(user = admin.copy(activeWalletPublicId = null)),
            Route.USERS to idle.copy(system = SystemState(users = SystemFeedState(isLoading = true))),
        )
        closed.forEach { (route, state) ->
            val refresh = route.pullRefresh(state, actions, false)!!
            assertFalse(route.name, refresh.enabled)
            assertEquals(route.name, emptyList<String>(), pulled(route, state))
        }
        assertEquals(emptyList<String>(), pulled(Route.POSITIONS, idle.copy(pnl = PnlState(loading = true)), timeline = true))
        assertEquals(emptyList<String>(), pulled(Route.ORDERS, idle.copy(records = RecordsState(OrderSegment.FILLS, isLoading = true))))
    }
}
