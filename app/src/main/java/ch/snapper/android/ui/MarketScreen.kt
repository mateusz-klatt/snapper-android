package ch.snapper.android.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ch.snapper.android.MarketState
import ch.snapper.android.R
import ch.snapper.android.features.live.LiveConnectionStatus
import ch.snapper.android.features.market.MarketCatalogActions
import ch.snapper.android.features.market.MarketCatalogState
import ch.snapper.android.features.market.MarketLiveThrottle
import ch.snapper.android.features.market.MarketLiveUpdates
import ch.snapper.android.features.market.MarketSelectorBar
import ch.snapper.android.features.marketcontext.MarketContextSelection
import ch.snapper.android.features.marketcontext.MarketContextActions
import ch.snapper.android.features.marketcontext.MarketContextState
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsActions
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsSelection
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsState
import kotlinx.coroutines.delay

private val NoContextActions = MarketContextActions({}, {}, {})
private val NoDiagnosticsActions = MarketDiagnosticsActions({}, {}, {})

/** Market screen in the iOS MarketDataView order: selector, related instruments, pair stats, KPI grid, chart card, status. */
internal fun LazyListScope.marketScreen(
    state: MarketState,
    load: (String, String, String) -> Unit,
    catalog: MarketCatalogState = MarketCatalogState(),
    catalogActions: MarketCatalogActions = MarketCatalogActions(),
    context: MarketContextState = MarketContextState(),
    contextActions: MarketContextActions = NoContextActions,
    diagnostics: MarketDiagnosticsState = MarketDiagnosticsState(),
    diagnosticsActions: MarketDiagnosticsActions = NoDiagnosticsActions,
) {
    item {
        val market = MarketLiveUpdates.forSelection(rememberThrottledMarket(state), catalog)
        val kpiContext = MarketLiveUpdates.forSelection(context, catalog)
        // A cache probe describes the chart it was made for, so it hides together with a stale chart.
        val chartDiagnostics = if (diagnostics.selection == MarketDiagnosticsSelection(catalog.exchange, catalog.instrument, catalog.timeframe))
            diagnostics else diagnostics.copy(cache = null, cacheLoading = false, cacheFailed = false)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            MarketSelectorBar(catalog, catalogActions)
            // Related instruments and pair stats belong to the market they were loaded for: hide them for any other selection.
            RelatedInstrumentsRow(
                if (context.selection == MarketContextSelection(catalog.exchange, catalog.instrument)) context else context.copy(selection = null),
                contextActions,
            )
            PairStatsRow(
                if (diagnostics.selection?.let { it.exchange == catalog.exchange && it.instrument == catalog.instrument } == true) diagnostics
                else diagnostics.copy(selection = null),
                diagnosticsActions,
            )
            MarketMetricGrid(kpiContext, contextActions, market.tick)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
                tonalElevation = 1.dp) {
                Column {
                    Column(Modifier.padding(horizontal = 12.dp)) { MarketCacheBanner(chartDiagnostics, diagnosticsActions) }
                    CandlestickChart(market.candles, market.timeframe)
                }
            }
            MarketStatusRow(market) { load(catalog.exchange, catalog.instrument, catalog.timeframe) }
        }
    }
}

/**
 * Live candles and ticks are presented at most once per [MarketLiveThrottle.WINDOW_MILLIS]; every other change
 * (selection, loading, error, connection status) is shown at once.
 */
@Composable
internal fun rememberThrottledMarket(market: MarketState): MarketState {
    var shown by remember { mutableStateOf(market) }
    var lastEmittedAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(market) {
        if (market == shown) return@LaunchedEffect
        if (MarketLiveThrottle.isLiveOnlyChange(shown, market)) {
            val wait = MarketLiveThrottle.delayMillis(lastEmittedAt, nowMillis())
            if (wait > 0L) delay(wait)
        }
        shown = market
        lastEmittedAt = nowMillis()
    }
    return if (MarketLiveThrottle.isLiveOnlyChange(shown, market)) shown else market
}

private fun nowMillis(): Long = System.nanoTime() / 1_000_000L

@Composable
private fun MarketStatusRow(state: MarketState, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("market.loading"))
        state.error?.let { ErrorCard(it, retry) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MarketConnectionStatus(state, Modifier.weight(1f))
            if (MarketLiveUpdates.isDelayed(state.tick, state.exchange, state.instrument)) DelayedBadge()
        }
    }
}

@Composable
private fun MarketConnectionStatus(state: MarketState, modifier: Modifier) {
    val label = when (state.liveStatus) {
        LiveConnectionStatus.SUBSCRIBED -> R.string.market_live_connected
        LiveConnectionStatus.CONNECTING, LiveConnectionStatus.AUTHENTICATING, LiveConnectionStatus.RECONNECTING -> R.string.market_live_connecting
        LiveConnectionStatus.FAILED -> R.string.market_live_unavailable
        LiveConnectionStatus.STOPPED -> R.string.market_snapshot_mode
    }
    Text(stringResource(label), modifier.testTag("market.connection"), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun DelayedBadge() {
    Surface(Modifier.testTag("market.delayed").semantics(mergeDescendants = true) {}, shape = CircleShape, color = MaterialTheme.colorScheme.errorContainer) {
        Text(stringResource(R.string.market_status_delayed), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
    }
}
