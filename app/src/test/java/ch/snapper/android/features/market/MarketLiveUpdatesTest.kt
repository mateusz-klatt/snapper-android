package ch.snapper.android.features.market

import ch.snapper.android.MarketState
import ch.snapper.android.UiError
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.data.LiveSelection
import ch.snapper.android.data.LiveStamp
import ch.snapper.android.features.live.LiveConnectionStatus
import ch.snapper.android.features.live.MarketStreamState
import ch.snapper.android.features.marketcontext.MarketContextSelection
import ch.snapper.android.features.marketcontext.MarketContextState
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

    @Test fun marketOfTheCurrentSelectionIsShownUnchanged() {
        val market = MarketState("kraken", "BTC-USD", "1m", listOf(candle()), tick = tick(delayed = true), liveStatus = LiveConnectionStatus.SUBSCRIBED)
        val catalog = MarketCatalogState(exchange = "kraken", instrument = "BTC-USD", timeframe = "1m")
        assertSame(market, MarketLiveUpdates.forSelection(market, catalog))
        assertTrue(MarketLiveUpdates.isCurrent(market, catalog))
    }

    @Test fun marketOfAnotherSelectionIsReplacedByAnEmptyPlaceholder() {
        val market = MarketState("kraken", "BTC-USD", "1m", listOf(candle()), isLoading = true, error = UiError.NETWORK,
            tick = tick(delayed = true), liveStatus = LiveConnectionStatus.SUBSCRIBED, stream = MarketStreamState.LIVE)
        listOf(
            MarketCatalogState(exchange = "coinbase", instrument = ""), // exchange switch whose catalog is empty or failed
            MarketCatalogState(exchange = "kraken", instrument = "ETH-USD", timeframe = "1m"),
            MarketCatalogState(exchange = "kraken", instrument = "BTC-USD", timeframe = "1h"),
        ).forEach { catalog ->
            val shown = MarketLiveUpdates.forSelection(market, catalog)
            assertTrue(shown.candles.isEmpty())
            assertNull(shown.tick)
            assertNull(shown.error)
            assertFalse(shown.isLoading)
            assertFalse(MarketLiveUpdates.isDelayed(shown.tick, shown.exchange, shown.instrument))
            assertEquals(catalog.exchange, shown.exchange)
            assertEquals(catalog.instrument, shown.instrument)
            assertEquals(catalog.timeframe, shown.timeframe)
            assertEquals(LiveConnectionStatus.SUBSCRIBED, shown.liveStatus)
            // The old subscription keeps feeding its own market; the placeholder's dot must not inherit it.
            assertEquals(MarketStreamState.DISCONNECTED, shown.stream)
        }
    }

    @Test fun kpiMetricsAreHiddenUnlessTheyBelongToTheSelection() {
        val context = MarketContextState(MarketContextSelection("kraken", "BTC-USD"), permitted = true, metricsLoading = true,
            metricsFailed = true, metrics = metrics)
        val own = MarketCatalogState(exchange = "kraken", instrument = "BTC-USD")
        assertSame(context, MarketLiveUpdates.forSelection(context, own))
        val shown = MarketLiveUpdates.forSelection(context, own.copy(exchange = "coinbase", instrument = ""))
        assertNull(shown.metrics)
        assertFalse(shown.metricsLoading)
        assertFalse(shown.metricsFailed)
        assertEquals(context.selection, shown.selection)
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
