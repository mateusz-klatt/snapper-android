package ch.snapper.android.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.desks.DeskActions
import ch.snapper.android.features.desks.DeskState
import ch.snapper.android.features.records.OrderSegment
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import kotlinx.coroutines.delay

/**
 * The iOS `.refreshable` of one screen: [loading] is that screen's own loading flag, which background work (heartbeats,
 * polls, live events) also sets, so it only ends a pull's indicator and never shows one ([PullIndicator]); [enabled] is
 * the gate of the screen's visible Refresh control, and [onRefresh] is a no-op while it is closed.
 */
internal class PullRefresh(val tag: String, val loading: Boolean, val enabled: Boolean, private val refresh: () -> Unit) {
    fun onRefresh() {
        if (enabled) refresh()
    }

    /** The `isRefreshing` of this screen's box under [pull]: shown only for the user's own pull, until its load ends. */
    fun refreshing(pull: PullIndicator): Boolean = pull.pulling && (loading || !pull.sawLoading)
}

/**
 * The pull indicator of one screen, driven only by the user's own pull (#39 review): a pull through an open gate
 * [start]s it, the screen's loading flag going true and then false again [observe]s the end of that load, and a pull
 * whose load never started within [PULL_START_WINDOW_MS] [expire]s, so the indicator can never stick. A load the user
 * did not start never sets [pulling]; those screens keep their inline progress for it.
 */
internal data class PullIndicator(val pulling: Boolean = false, val sawLoading: Boolean = false) {
    /** A pull just passed the gate; a load already in flight counts as its load. */
    fun start(loading: Boolean): PullIndicator = PullIndicator(pulling = true, sawLoading = loading)

    fun observe(loading: Boolean): PullIndicator = when {
        !pulling -> this
        loading -> copy(sawLoading = true)
        sawLoading -> PullIndicator()
        else -> this
    }

    fun expire(): PullIndicator = if (pulling && !sawLoading) PullIndicator() else this
}

/** How long a pull waits for its screen's loading flag to turn true before its indicator is cleared. */
internal const val PULL_START_WINDOW_MS = 1_000L

/** The Desks pull-to-refresh: iOS `DeskView` reloads the catalogue, offered while [DeskState.canReload]. */
internal fun deskPullRefresh(state: DeskState, actions: DeskActions): PullRefresh =
    PullRefresh("desk.pullToRefresh", state.loading, state.canReload, actions.reload)

/**
 * The pull-to-refresh of [this] screen, or null where iOS has no `.refreshable` (Market, Settings, More, Alert Detail).
 * Each refresh is exactly the action behind the screen's visible Refresh control (Home's `refresh` already reloads the
 * trader status after the snapshot); [timeline] selects the Positions P&L view, whose pull reloads only the P&L.
 */
internal fun Route.pullRefresh(state: AppUiState, actions: AppActions, timeline: Boolean): PullRefresh? {
    val id = "$tag.pullToRefresh"
    val snapshot = PullRefresh(id, state.isLoading, !state.isLoading, actions.refresh)
    return when (this) {
        Route.HOME -> PullRefresh(id, state.isLoading || state.system.status.isLoading, !state.isLoading, actions.refresh)
        Route.POSITIONS -> if (timeline) PullRefresh(id, state.pnl.loading, !state.pnl.loading, actions.pnl.refresh) else snapshot
        Route.ORDERS -> if (state.records.segment == OrderSegment.FILLS) {
            val loading = state.records.isLoading || state.isLoading
            PullRefresh(id, loading, !state.records.isLoading) { actions.refresh(); actions.records.refreshExecutions() }
        } else snapshot
        Route.ALERTS -> snapshot
        Route.ACCOUNTS -> PullRefresh(id, state.venueAccounts.loading, !state.venueAccounts.loading, actions.refreshVenueAccounts)
        Route.SIGNALS -> PullRefresh(id, state.signals.loading, !state.signals.loading, actions.signals.refresh)
        Route.PROCESSES -> state.processes.let { processes ->
            PullRefresh(id, processes.loading, !processes.loading && processes.operations.values.none { it.pending }, actions.processes.refresh)
        }
        Route.AI_REVIEWS -> state.aiReviews.let { reviews ->
            val loading = reviews.auditLoading || reviews.pendingLoading
            PullRefresh(id, loading, !loading, actions.aiReviews.refresh)
        }
        Route.DESKS -> deskPullRefresh(state.desks, actions.desks)
        Route.NOTIFICATIONS -> state.notificationDefaults.let { defaults ->
            PullRefresh(id, defaults.loading, defaults.active && !defaults.loading && defaults.rows.none { it.pending }, actions.notificationDefaults.refresh)
        }
        Route.HEALTH, Route.BACKTESTS, Route.STRATEGIES, Route.USERS, Route.DELEGATES -> feed?.let { feed ->
            val loading = state.system.feedState(feed).isLoading
            PullRefresh(id, loading, !loading && feed.isAllowed(Capabilities.of(state.user))) { actions.system.refresh(feed) }
        }
        Route.MARKET, Route.SETTINGS, Route.MORE, Route.ALERT_DETAIL -> null
    }
}

private fun SystemState.feedState(feed: SystemFeed): SystemFeedState<*> = when (feed) {
    SystemFeed.HEALTH -> health
    SystemFeed.STATUS -> status
    SystemFeed.STRATEGIES -> strategies
    SystemFeed.BACKTESTS -> backtests
    SystemFeed.USERS -> users
    SystemFeed.DELEGATES -> delegates
}

/**
 * Wraps the scrolling host of a screen in a Material 3 pull-to-refresh box driven by [refresh]. It must surround the
 * scrollable container, not a lazy item, so the pull gesture reaches it via nested scroll. `isRefreshing` follows the
 * [PullIndicator] of this screen ([PullRefresh.refreshing]), never its raw loading flag. A closed-gate pull leaves it false, so Material 3's
 * `onRelease` animates the indicator back to hidden and it settles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PullToRefresh(refresh: PullRefresh, content: @Composable () -> Unit) {
    var indicator by remember(refresh.tag) { mutableStateOf(PullIndicator()) }
    val loading by rememberUpdatedState(refresh.loading)
    LaunchedEffect(refresh.tag) { snapshotFlow { loading }.collect { indicator = indicator.observe(it) } }
    LaunchedEffect(indicator) {
        if (indicator.pulling && !indicator.sawLoading) {
            delay(PULL_START_WINDOW_MS)
            indicator = indicator.expire()
        }
    }
    PullToRefreshBox(
        isRefreshing = refresh.refreshing(indicator),
        onRefresh = {
            if (refresh.enabled) {
                indicator = indicator.start(loading)
                refresh.onRefresh()
            }
        },
        modifier = Modifier.fillMaxSize().testTag(refresh.tag),
    ) { content() }
}
