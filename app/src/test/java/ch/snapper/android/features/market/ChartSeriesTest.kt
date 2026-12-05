package ch.snapper.android.features.market

import ch.snapper.android.data.CandleDto
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSeriesTest {
    private fun candle(open: String, close: String, high: String = "200", low: String = "50") =
        CandleDto("BTC-USD", "kraken", "1m", "2026-07-01T10:00:00Z", BigDecimal(open), BigDecimal(high), BigDecimal(low),
            BigDecimal(close), BigDecimal.ONE)

    @Test fun directionIsDecidedOnExactDecimalsBelowDoublePrecision() {
        val up = candle("100.000000000000000001", "100.000000000000000002")
        val down = candle("100.000000000000000002", "100.000000000000000001")
        assertEquals(up.open.toDouble(), up.close.toDouble(), 0.0)
        val bars = ChartSeries.from(listOf(up, down), 5).bars
        assertTrue(bars[0].rising)
        assertFalse(bars[1].rising)
    }

    @Test fun flatCandleCountsAsRisingLikeIos() {
        assertTrue(ChartSeries.from(listOf(candle("10", "10.0")), 5).bars.single().rising)
    }

    @Test fun domainComesFromTheExtremeDecimalsOfTheWholeSeries() {
        val series = ChartSeries.from(listOf(candle("100", "101", high = "180", low = "90"), candle("100", "99", high = "120", low = "40")), 5)
        assertTrue(series.axis.lowerBound <= 40.0 && series.axis.upperBound >= 180.0)
        assertEquals(2, series.bars.size)
    }

    @Test fun emptySeriesYieldsAFiniteAxis() {
        val series = ChartSeries.from(emptyList(), 5)
        assertTrue(series.bars.isEmpty() && series.axis.upperBound > series.axis.lowerBound)
    }
}
