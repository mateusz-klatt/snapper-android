package ch.snapper.android.features.market

import ch.snapper.android.data.CandleDto
import java.math.BigDecimal

/** One drawable candle: floating-point prices for pixel mapping, and the exact decimal up/down decision. */
class ChartBar(val open: Double, val high: Double, val low: Double, val close: Double, val rising: Boolean)

/**
 * Chart input derived from decimal candles. Direction and the min/max domain are decided on the exact
 * [BigDecimal] values, so candles that differ only below double precision (e.g. 100.000000000000000002 versus
 * ...001) keep the right colour; prices only become [Double] to compute drawing coordinates.
 */
class ChartSeries(val bars: List<ChartBar>, val axis: NiceAxis) {
    companion object {
        fun from(candles: List<CandleDto>, tickCount: Int): ChartSeries {
            val bars = candles.map {
                ChartBar(it.open.toDouble(), it.high.toDouble(), it.low.toDouble(), it.close.toDouble(), rising = it.close >= it.open)
            }
            val lowest = candles.minOfOrNull(CandleDto::low) ?: BigDecimal.ZERO
            val highest = candles.maxOfOrNull(CandleDto::high) ?: BigDecimal.ZERO
            return ChartSeries(bars, niceAxis(lowest.toDouble(), highest.toDouble(), tickCount))
        }
    }
}
