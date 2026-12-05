package ch.snapper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.data.RelatedMarketGroupDto
import ch.snapper.android.data.RelatedMarketPayloadDto
import ch.snapper.android.features.market.MarketKpis
import ch.snapper.android.features.marketcontext.MarketContextActions
import ch.snapper.android.features.marketcontext.MarketContextState
import java.math.BigDecimal
import java.time.Instant

/** 2x2 KPI grid mirroring iOS `MarketMetricGrid`; the last price follows the live [tick] of the same market. */
@Composable
fun MarketMetricGrid(state: MarketContextState, actions: MarketContextActions, tick: LiveMarketFrame.Tick? = null) {
    if (!state.permitted) {
        Text(stringResource(R.string.order_forbidden), Modifier.testTag("marketContext.denied"))
        return
    }
    val selection = state.selection ?: return
    val kpis = MarketKpis.from(state.metrics, tick, selection.exchange, selection.symbol)
    Column(Modifier.fillMaxWidth().testTag("marketContext"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.metricsLoading) Text(stringResource(R.string.loading), Modifier.testTag("marketContext.metrics.loading"))
        if (state.metricsFailed) MarketContextError("metrics", actions.retryMetrics)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MarketMetricCard(stringResource(R.string.market_context_last), kpis.lastPrice, "last", Modifier.weight(1f))
            MarketMetricCard(stringResource(R.string.market_context_change), kpis.changePercent, "change", Modifier.weight(1f), "%", colored = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MarketMetricCard(stringResource(R.string.market_context_high), kpis.high, "high", Modifier.weight(1f))
            MarketMetricCard(stringResource(R.string.market_context_low), kpis.low, "low", Modifier.weight(1f))
        }
        state.metrics?.asOfMillis?.let { timestamp ->
            Text(stringResource(R.string.market_context_as_of, Instant.ofEpochMilli(timestamp).toString().displayTimestamp()),
                Modifier.testTag("marketContext.metrics.asOf"), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MarketMetricCard(
    label: String, value: BigDecimal?, tag: String, modifier: Modifier, suffix: String = "", colored: Boolean = false,
) {
    val rendered = if (value == null) "—" else value.display() + suffix
    Surface(modifier.testTag("marketContext.metric.$tag").semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(rendered, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace, maxLines = 1,
                color = if (colored) financialColor(value) else Color.Unspecified)
        }
    }
}

/** Horizontal clusters of related-instrument chips mirroring iOS `RelatedInstrumentsRowView`. */
@Composable
fun RelatedInstrumentsRow(state: MarketContextState, actions: MarketContextActions) {
    if (!state.permitted || state.selection == null) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.relatedLoading) Text(stringResource(R.string.loading), Modifier.testTag("marketContext.related.loading"))
        if (state.relatedFailed) MarketContextError("related", actions.retryRelated)
        state.related?.let { related ->
            RelatedUnderlying(related)
            if (related.groups.isEmpty()) Text(stringResource(R.string.market_context_related_empty,
                related.selected.nativeSymbol, related.selected.exchange), Modifier.testTag("marketContext.related.empty"),
                style = MaterialTheme.typography.bodySmall)
            else RelatedGroups(related, actions)
        }
    }
}

@Composable
private fun RelatedUnderlying(related: RelatedMarketPayloadDto) {
    related.underlying?.let { underlying ->
        Text("${underlying.ticker} · ${underlying.name}", Modifier.testTag("marketContext.underlying"))
        underlying.sector?.let { Text(it) }
        underlying.description?.let { Text(it) }
    }
}

@Composable
private fun RelatedGroups(related: RelatedMarketPayloadDto, actions: MarketContextActions) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        related.groups.forEach { group ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(clusterHeader(group), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    group.items.forEach { item ->
                        val selected = item.isSelected || (item.exchange == related.selected.exchange && item.nativeSymbol == related.selected.nativeSymbol)
                        val enabled = !selected && item.instrumentPublicId.isNotBlank() && item.exchange.isNotBlank() &&
                            item.nativeSymbol.isNotBlank() && item.exchange.length <= 128 && item.nativeSymbol.length <= 256
                        Surface(onClick = { actions.selectRelated(item) }, enabled = enabled, shape = CircleShape,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.testTag("marketContext.related.${item.instrumentPublicId}")) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(item.nativeSymbol, style = MaterialTheme.typography.labelMedium)
                                Text(stringResource(R.string.market_related_exchange_separator, item.exchange),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Known relationship types are localized; an unknown type falls back to the backend label like iOS. */
@Composable
private fun clusterHeader(group: RelatedMarketGroupDto): String {
    val type = when (group.relationshipType) {
        "derivative" -> R.string.market_related_type_derivative
        "exact" -> R.string.market_related_type_exact
        "proxy" -> R.string.market_related_type_proxy
        else -> null
    }?.let { stringResource(it) }?.takeIf(String::isNotBlank) ?: group.label
    return stringResource(R.string.market_related_label_separator, type)
}

@Composable
private fun MarketContextError(feed: String, retry: () -> Unit) {
    Text(stringResource(R.string.error_service), Modifier.testTag("marketContext.$feed.error"))
    Button(onClick = retry, modifier = Modifier.testTag("marketContext.$feed.retry")) { Text(stringResource(R.string.retry)) }
}
