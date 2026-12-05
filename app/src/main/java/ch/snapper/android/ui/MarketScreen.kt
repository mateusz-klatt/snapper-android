package ch.snapper.android.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ch.snapper.android.MarketState
import ch.snapper.android.R
import ch.snapper.android.features.live.MarketStreamState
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

/**
 * iOS MarketStatusRow: a loading spinner, the snapshot error with retry, or the market stream dot, followed by the
 * trailing "Delayed" capsule. The dot follows the market WebSocket stream (decision D3), not the REST snapshot.
 */
@Composable
private fun MarketStatusRow(state: MarketState, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            when {
                state.isLoading -> MarketStatusLabel(R.string.loading, "market.loading") {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                state.error != null -> ErrorCard(state.error, retry)
                else -> MarketStreamIndicator(state.stream)
            }
        }
        if (MarketLiveUpdates.isDelayed(state.tick, state.exchange, state.instrument)) DelayedBadge()
    }
}

@Composable
private fun MarketStatusLabel(label: Int, tag: String, indicator: @Composable () -> Unit) {
    Row(Modifier.testTag(tag).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        indicator()
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** iOS system orange and system gray, as used by the Home connection badge and the alert tones. */
private val StreamOrange = Color(0xFFFF9500)
private val StreamGrey = Color(0xFF8E8E93)

private enum class StreamTone(val color: Color, val tag: String) {
    GREEN(FinancialGreen, "green"), ORANGE(StreamOrange, "orange"), GREY(StreamGrey, "grey"),
}

private fun MarketStreamState.tone(): StreamTone = when (this) {
    MarketStreamState.LIVE -> StreamTone.GREEN
    MarketStreamState.STALE, MarketStreamState.RECONNECTING -> StreamTone.ORANGE
    MarketStreamState.DISCONNECTED -> StreamTone.GREY
}

private fun MarketStreamState.label(): Int = when (this) {
    MarketStreamState.LIVE -> R.string.market_status_live
    MarketStreamState.STALE -> R.string.market_status_stale
    MarketStreamState.RECONNECTING -> R.string.market_status_reconnecting
    MarketStreamState.DISCONNECTED -> R.string.market_status_offline
}

/** The dot and its label announce the stream state once, as the row's state description. */
@Composable
private fun MarketStreamIndicator(stream: MarketStreamState) {
    val label = stringResource(stream.label())
    val tone = stream.tone()
    Row(Modifier.testTag("market.stream").semantics(mergeDescendants = true) { stateDescription = label },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.testTag("market.stream.dot.${tone.tag}").size(8.dp).background(tone.color, CircleShape))
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DelayedBadge() {
    val red = MaterialTheme.colorScheme.error
    Surface(Modifier.testTag("market.delayed").semantics(mergeDescendants = true) {}, shape = RoundedCornerShape(6.dp),
        color = red.copy(alpha = 0.15f)) {
        Text(stringResource(R.string.market_status_delayed), Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = red)
    }
}
