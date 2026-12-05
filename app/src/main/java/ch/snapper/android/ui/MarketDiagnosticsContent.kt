package ch.snapper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.features.marketdiagnostics.ChartCacheStatus
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsActions
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsState
import ch.snapper.android.features.marketdiagnostics.MarketPairChip
import ch.snapper.android.features.marketdiagnostics.PairStatus
import java.math.BigDecimal

/** Cold-cache banner shown above the chart, like the iOS cache banner. */
@Composable
fun MarketCacheBanner(state: MarketDiagnosticsState, actions: MarketDiagnosticsActions) {
    if (!state.permitted || state.selection == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.cacheLoading) Text(stringResource(R.string.loading), Modifier.testTag("marketDiagnostics.cache.loading"))
        if (state.cacheFailed) ErrorCard(UiError.SERVICE, actions.retryCache)
        state.cache?.takeUnless { it.isWarm }?.let { CacheWarmingStatus(it) }
    }
}

/** Cointegration peers as styled capsules mirroring iOS `PairStatsRowView`. */
@Composable
fun PairStatsRow(state: MarketDiagnosticsState, actions: MarketDiagnosticsActions) {
    if (!state.permitted || state.selection == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("marketDiagnostics")) {
        if (state.pairsLoading) Text(stringResource(R.string.loading), Modifier.testTag("marketDiagnostics.pairs.loading"))
        if (state.pairsFailed) ErrorCard(UiError.SERVICE, actions.retryPairs)
        if (state.chips.isNotEmpty()) {
            Text(stringResource(R.string.market_pairstats_label), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.chips.forEach { chip -> PairStatisticsPill(chip) { actions.selectPeer(chip) } }
            }
        }
    }
}

@Composable
private fun CacheWarmingStatus(cache: ChartCacheStatus) {
    val source = when (cache.source) {
        "derived" -> R.string.market_cachebanner_sources_derived
        "db" -> R.string.market_cachebanner_sources_db
        else -> R.string.market_cachebanner_sources_cache
    }
    Text(stringResource(R.string.market_cachebanner_message, BigDecimal(cache.sampleCount).display(),
        BigDecimal(cache.expected).display(), stringResource(source)), Modifier.testTag("marketDiagnostics.cache.cold"),
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PairStatisticsPill(chip: MarketPairChip, select: () -> Unit) {
    val correlation = chip.pearsonR.display()
    val pvalue = chip.pvalue.display()
    val description = stringResource(R.string.market_pairstats_chiparialabel, chip.instrument, chip.exchange, correlation, pvalue)
    val status = stringResource(when (chip.status) {
        PairStatus.COLD -> R.string.market_pair_status_cold
        PairStatus.COINTEGRATED -> R.string.market_pair_status_cointegrated
        PairStatus.WARM -> R.string.market_pair_status_warm
    })
    val cointegrated = chip.status == PairStatus.COINTEGRATED
    val accent = if (cointegrated) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Surface(onClick = select, shape = CircleShape, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, accent),
        modifier = Modifier.alpha(if (chip.status == PairStatus.COLD) 0.6f else 1f)
            .testTag("marketDiagnostics.peer.${chip.exchange}.${chip.instrument}")
            .semantics { contentDescription = "$description · $status" }) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(chip.instrument, style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.market_pairstats_metric, correlation, pvalue), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (cointegrated) Text("✓", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = accent)
        }
    }
}
