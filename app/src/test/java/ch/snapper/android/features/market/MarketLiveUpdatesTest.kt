package ch.snapper.android.features.market

import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.data.LiveSelection
import ch.snapper.android.data.LiveStamp
import ch.snapper.android.features.marketcontext.MarketMetrics
import java.math.BigDecimal
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketLiveUpdatesTest {
    private val selection = LiveSelection("kraken", "BTC-USD", "1m")
    private fun candle(openAt: String = "2026-07-01T10:00:00Z", complete: Boolean? = false, timestamp: String? = null) =
        CandleDto("BTC-USD", "kraken", "1m", openAt, BigDecimal("10"), BigDecimal("12"), BigDecimal("9"),
            BigDecimal("11"), BigDecimal.ONE, complete = complete, timestamp = timestamp)

    private fun tick(
        last: String? = "13", at: String = "2026-07-01T10:00:30Z", delayed: Boolean = false, sel: LiveSelection = selection,
    ) = LiveMarketFrame.Tick(sel, LiveStamp("s", 1, "t", Instant.parse(at)), last?.let(::BigDecimal), null, null,
        BigDecimal.ZERO, delayed, null)

    @Test fun tickMovesCloseAndWidensHigh() {
        val updated = MarketLiveUpdates.applyTick(listOf(candle()), tick("13"), "1m").single()
        assertEquals(BigDecimal("13"), updated.close)
        assertEquals(BigDecimal("13"), updated.high)
        assertEquals(BigDecimal("9"), updated.low)
        assertEquals(BigDecimal("10"), updated.open)
    }

    @Test fun tickBelowTheLowWidensLow() {
        val updated = MarketLiveUpdates.applyTick(listOf(candle()), tick("8.5"), "1m").single()
        assertEquals(BigDecimal("8.5"), updated.low)
        assertEquals(BigDecimal("12"), updated.high)
    }

    @Test fun tickInsideTheRangeOnlyMovesClose() {
        val updated = MarketLiveUpdates.applyTick(listOf(candle()), tick("10.5"), "1m").single()
        assertEquals(BigDecimal("10.5"), updated.close)
        assertEquals(BigDecimal("12"), updated.high)
        assertEquals(BigDecimal("9"), updated.low)
    }

    @Test fun onlyTheLatestCandleChanges() {
        val first = candle("2026-07-01T09:59:00Z")
        val result = MarketLiveUpdates.applyTick(listOf(first, candle()), tick("13"), "1m")
        assertSame(first, result.first())
        assertEquals(BigDecimal("13"), result.last().close)
    }

    @Test fun nothingChangesWithoutAPriceOrCandles() {
        val candles = listOf(candle())
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(last = null), "1m"))
        assertSame(candles, MarketLiveUpdates.applyTick(candles, null, "1m"))
        val none = emptyList<CandleDto>()
        assertSame(none, MarketLiveUpdates.applyTick(none, tick(), "1m"))
    }

    @Test fun completeCandlesAreNeverRewritten() {
        val candles = listOf(candle(complete = true))
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(), "1m"))
    }

    @Test fun ticksOfAnotherMarketAreIgnored() {
        val candles = listOf(candle())
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(sel = selection.copy(instrument = "ETH-USD")), "1m"))
    }

    @Test fun ticksOutsideTheCandleIntervalAreIgnored() {
        val candles = listOf(candle())
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(at = "2026-07-01T10:01:00Z"), "1m"))
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(at = "2026-07-01T09:59:59Z"), "1m"))
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(), "unknown"))
    }

    @Test fun ticksOlderThanTheCandleStampAreIgnored() {
        val candles = listOf(candle(timestamp = "2026-07-01T10:00:45Z"))
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick(at = "2026-07-01T10:00:30Z"), "1m"))
    }

    @Test fun unchangedPriceKeepsTheSameList() {
        val candles = listOf(candle())
        assertSame(candles, MarketLiveUpdates.applyTick(candles, tick("11"), "1m"))
    }

    @Test fun delayedBadgeFollowsTheDisplayedMarketOnly() {
        assertTrue(MarketLiveUpdates.isDelayed(tick(delayed = true), "kraken", "BTC-USD"))
        assertFalse(MarketLiveUpdates.isDelayed(tick(delayed = false), "kraken", "BTC-USD"))
        assertFalse(MarketLiveUpdates.isDelayed(tick(delayed = true), "kraken", "ETH-USD"))
        assertFalse(MarketLiveUpdates.isDelayed(null, "kraken", "BTC-USD"))
    }

    private val metrics = MarketMetrics(BigDecimal("100"), BigDecimal("1.5"), BigDecimal("120"), BigDecimal("90"))

    @Test fun kpiLastPriceFollowsTheMatchingTickAndKeepsTheRestCached() {
        val kpis = MarketKpis.from(metrics, tick("101.5"), "kraken", "BTC-USD")
        assertEquals(BigDecimal("101.5"), kpis.lastPrice)
        assertEquals(BigDecimal("1.5"), kpis.changePercent)
        assertEquals(BigDecimal("120"), kpis.high)
        assertEquals(BigDecimal("90"), kpis.low)
    }

    @Test fun kpiIgnoresTicksOfOtherMarketsAndMissingMetrics() {
        assertEquals(BigDecimal("100"), MarketKpis.from(metrics, tick("101.5"), "kraken", "ETH-USD").lastPrice)
        val empty = MarketKpis.from(null, null, "kraken", "BTC-USD")
        assertNull(empty.lastPrice); assertNull(empty.changePercent); assertNull(empty.high); assertNull(empty.low)
        assertEquals(BigDecimal("101.5"), MarketKpis.from(null, tick("101.5"), "kraken", "BTC-USD").lastPrice)
    }
}
