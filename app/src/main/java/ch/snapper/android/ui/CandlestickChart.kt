package ch.snapper.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.data.CandleDto
import ch.snapper.android.features.market.CandleAxisLabels
import ch.snapper.android.features.market.CandlestickGeometry
import ch.snapper.android.features.market.ChartEdge
import ch.snapper.android.features.market.ChartRtlBehavior
import ch.snapper.android.features.market.NiceAxis
import ch.snapper.android.features.market.niceAxis
import java.math.BigDecimal

private const val MAX_VISIBLE_CANDLES = 100
private val ChartHeight = 280.dp
private val YAxisGutter = 56.dp
private val XAxisLabelHeight = 20.dp
private val ChartPadding = 12.dp

private class ChartCandle(val open: Double, val high: Double, val low: Double, val close: Double)

private class ChartLabels(val y: List<Pair<Double, String>>, val x: List<Pair<Int, String>>)

/**
 * Chart-first candlestick canvas matching iOS `CandlestickChartView`: Heckbert nice Y ticks, four timeframe-aware
 * X labels, grid lines, wicks and rounded bodies, with the Y axis on the physical left under RTL.
 * Decimal candle values only become floating point here, to compute drawing coordinates.
 */
@Composable
internal fun CandlestickChart(candles: List<CandleDto>, timeframe: String, modifier: Modifier = Modifier) {
    if (candles.isEmpty()) {
        ChartEmptyState(modifier)
        return
    }
    val visible = remember(candles) { candles.takeLast(MAX_VISIBLE_CANDLES) }
    val locale = LocalNumberLocale.current
    val zone = LocalDisplayTimeZone.current
    val bestPattern = remember(locale) { { skeleton: String ->
        android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
    } }
    val geometry = remember(visible) {
        val rows = visible.map { ChartCandle(it.open.toDouble(), it.high.toDouble(), it.low.toDouble(), it.close.toDouble()) }
        rows to niceAxis(rows.minOf { it.low }, rows.maxOf { it.high }, CandleAxisLabels.Y_TICK_COUNT)
    }
    val (rows, domain) = geometry
    val labels = remember(visible, domain, timeframe, locale, zone) {
        ChartLabels(
            y = domain.ticks.map { it to CandleAxisLabels.yLabel(it, locale) },
            x = CandleAxisLabels.xTickIndices(visible.size).map { index ->
                index to CandleAxisLabels.xLabel(visible[index].openAt, timeframe, zone, locale, bestPattern)
            },
        )
    }
    val description = stringResource(R.string.market_chart_description, visible.size,
        visible.first().openAt.displayTimestamp(), visible.last().openAt.displayTimestamp())
    val onLeading = ChartRtlBehavior.yAxisEdge(locale.country, LocalLayoutDirection.current == LayoutDirection.Rtl) == ChartEdge.LEADING
    val rising = financialColor(BigDecimal.ONE)
    val falling = financialColor(BigDecimal.ONE.negate())
    val grid = MaterialTheme.colorScheme.outlineVariant
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(modifier.padding(ChartPadding)) {
        Canvas(Modifier.fillMaxWidth().height(ChartHeight - ChartPadding * 2).testTag("market.chart")
            .semantics { contentDescription = description }) {
            val gutter = YAxisGutter.toPx()
            val xLabelHeight = XAxisLabelHeight.toPx()
            val plot = Rect(if (onLeading) gutter else 0f, 0f, if (onLeading) size.width else size.width - gutter, size.height - xLabelHeight)
            if (plot.width <= 0f || plot.height <= 0f) return@Canvas
            clipRect(plot.left, plot.top, plot.right, plot.bottom) {
                drawGrid(domain, plot, grid)
                drawCandles(rows, domain, plot, rising, falling)
            }
            drawYLabels(labels.y, domain, plot, gutter, onLeading, measurer, labelStyle)
            drawXLabels(labels.x, rows.size, plot, measurer, labelStyle)
        }
    }
}

private fun DrawScope.drawGrid(domain: NiceAxis, plot: Rect, color: androidx.compose.ui.graphics.Color) {
    domain.ticks.forEach { tick ->
        val y = CandlestickGeometry.pixelY(tick, domain, plot.top, plot.bottom)
        drawLine(color, Offset(plot.left, y), Offset(plot.right, y), 0.5.dp.toPx())
    }
}

private fun DrawScope.drawCandles(
    rows: List<ChartCandle>, domain: NiceAxis, plot: Rect,
    rising: androidx.compose.ui.graphics.Color, falling: androidx.compose.ui.graphics.Color,
) {
    val bodyWidth = CandlestickGeometry.bodyWidth(plot.width / density, rows.size).dp.toPx()
    rows.forEachIndexed { index, candle ->
        val color = if (candle.close >= candle.open) rising else falling
        val (top, bottom) = CandlestickGeometry.wickEndpoints(index, rows.size, candle.high, candle.low, domain, plot)
        drawLine(color.copy(alpha = 0.7f), top, bottom, 1.5.dp.toPx())
        val body = CandlestickGeometry.bodyRect(index, rows.size, candle.open, candle.close, domain, plot, bodyWidth)
        drawRoundRect(color, body.topLeft, Size(body.width, body.height), CornerRadius(1.dp.toPx()))
    }
}

private fun DrawScope.drawYLabels(
    ticks: List<Pair<Double, String>>, domain: NiceAxis, plot: Rect, gutter: Float, onLeading: Boolean,
    measurer: TextMeasurer, style: TextStyle,
) {
    val inset = 4.dp.toPx()
    ticks.forEach { (price, text) ->
        val label = measurer.measure(text, style, overflow = TextOverflow.Ellipsis, maxLines = 1,
            constraints = Constraints(maxWidth = (gutter - inset * 2).toInt().coerceAtLeast(1)))
        val x = if (onLeading) gutter - inset - label.size.width else size.width - gutter + inset
        val y = CandlestickGeometry.pixelY(price, domain, plot.top, plot.bottom)
        drawText(label, topLeft = Offset(x, y - label.size.height / 2f))
    }
}

private fun DrawScope.drawXLabels(
    ticks: List<Pair<Int, String>>, count: Int, plot: Rect, measurer: TextMeasurer, style: TextStyle,
) {
    var previousEnd = Float.NEGATIVE_INFINITY
    ticks.forEach { (index, text) ->
        val label = measurer.measure(text, style, maxLines = 1)
        val center = CandlestickGeometry.pixelX(index, count, plot.width, plot.left)
        val x = (center - label.size.width / 2f).coerceIn(0f, (size.width - label.size.width).coerceAtLeast(0f))
        if (x >= previousEnd + 4.dp.toPx()) {
            drawText(label, topLeft = Offset(x, plot.bottom + (XAxisLabelHeight.toPx() - label.size.height) / 2f))
            previousEnd = x + label.size.width
        }
    }
}

@Composable
private fun ChartEmptyState(modifier: Modifier) {
    Box(modifier.fillMaxWidth().height(ChartHeight).testTag("market.chart.empty"), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val tint = MaterialTheme.colorScheme.onSurfaceVariant
            Canvas(Modifier.size(40.dp)) {
                val barWidth = size.width / 5f
                listOf(0.45f to 0.55f, 0.1f to 0.9f, 0.3f to 0.7f).forEachIndexed { index, (top, bottom) ->
                    drawRoundRect(tint, Offset(barWidth * (1 + index * 1.5f) - barWidth / 2f, size.height * top),
                        Size(barWidth * 0.7f, size.height * (bottom - top)), CornerRadius(2.dp.toPx()))
                }
            }
            Text(stringResource(R.string.no_candles), style = MaterialTheme.typography.bodyMedium, color = tint)
        }
    }
}
