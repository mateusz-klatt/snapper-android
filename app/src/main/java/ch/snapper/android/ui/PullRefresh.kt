package ch.snapper.android.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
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

/**
 * The iOS `.refreshable` of one screen: [refreshing] is that screen's own loading flag, so the indicator ends with the
 * load; [enabled] is the gate of the screen's visible Refresh control, and [onRefresh] is a no-op while it is closed.
 */
internal class PullRefresh(val tag: String, val refreshing: Boolean, val enabled: Boolean, private val refresh: () -> Unit) {
    fun onRefresh() {
        if (enabled) refresh()
    }
}

/** The Desks pull-to-refresh: iOS `DeskView` reloads the catalogue, offered while [DeskState.canReload]. */
internal fun deskPullRefresh(state: DeskState, actions: DeskActions): PullRefresh =
    PullRefresh("desk.pullToRefresh", state.loading, state.canReload, actions.reload)

/**
 * The pull-to-refresh of [this] screen, or null where iOS has no `.refreshable` (Market, Settings, More, Alert Detail).
 * Each refresh reuses the action behind the screen's visible Refresh control; [timeline] selects the Positions P&L view.
 */
internal fun Route.pullRefresh(state: AppUiState, actions: AppActions, timeline: Boolean): PullRefresh? {
    val id = "$tag.pullToRefresh"
    val snapshot = PullRefresh(id, state.isLoading, !state.isLoading, actions.refresh)
    return when (this) {
        Route.HOME -> PullRefresh(id, state.isLoading || state.system.status.isLoading, !state.isLoading) {
            actions.refresh(); actions.loadHome()
        }
        Route.POSITIONS -> if (timeline) {
            PullRefresh(id, state.pnl.loading || state.isLoading, !state.pnl.loading) { actions.pnl.refresh(); actions.refresh() }
        } else snapshot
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
 * scrollable container, not a lazy item, so the pull gesture reaches it via nested scroll.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PullToRefresh(refresh: PullRefresh, content: @Composable () -> Unit) {
    PullToRefreshBox(
        isRefreshing = refresh.refreshing,
        onRefresh = refresh::onRefresh,
        modifier = Modifier.fillMaxSize().testTag(refresh.tag),
    ) { content() }
}
