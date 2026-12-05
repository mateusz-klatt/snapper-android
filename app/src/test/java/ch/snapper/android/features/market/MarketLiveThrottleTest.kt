package ch.snapper.android.features.market

import ch.snapper.android.MarketState
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.data.LiveSelection
import ch.snapper.android.data.LiveStamp
import ch.snapper.android.features.live.LiveConnectionStatus
import java.math.BigDecimal
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketLiveThrottleTest {
    @Test fun firstUpdateIsShownImmediately() = assertEquals(0L, MarketLiveThrottle.delayMillis(null, 1_000L))

    @Test fun updateInsideTheWindowWaitsForTheRemainder() {
        assertEquals(150L, MarketLiveThrottle.delayMillis(1_000L, 1_050L))
        assertEquals(1L, MarketLiveThrottle.delayMillis(1_000L, 1_199L))
    }

    @Test fun updateAfterTheWindowIsImmediate() {
        assertEquals(0L, MarketLiveThrottle.delayMillis(1_000L, 1_200L))
        assertEquals(0L, MarketLiveThrottle.delayMillis(1_000L, 5_000L))
    }

    @Test fun backwardsClockNeverStallsThePresentation() = assertEquals(0L, MarketLiveThrottle.delayMillis(5_000L, 1_000L))

    @Test fun windowMatchesIos() = assertEquals(200L, MarketLiveThrottle.WINDOW_MILLIS)

    private val selection = LiveSelection("kraken", "BTC-USD", "1m")
    private val candle = CandleDto("BTC-USD", "kraken", "1m", "2026-07-01T10:00:00Z",
        BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO)
    private val tick = LiveMarketFrame.Tick(selection, LiveStamp("s", 1, "t", Instant.parse("2026-07-01T10:00:10Z")),
        BigDecimal("2"), null, null, BigDecimal.ZERO, false, null)
    private val shown = MarketState("kraken", "BTC-USD", "1m", listOf(candle), liveStatus = LiveConnectionStatus.SUBSCRIBED)

    @Test fun candleAndTickChangesAreThrottled() {
        assertTrue(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(candles = listOf(candle.copy(close = BigDecimal.TEN)))))
        assertTrue(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(tick = tick)))
    }

    @Test fun selectionLoadingErrorAndStatusChangesApplyAtOnce() {
        assertFalse(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(timeframe = "5m")))
        assertFalse(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(instrument = "ETH-USD")))
        assertFalse(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(isLoading = true)))
        assertFalse(MarketLiveThrottle.isLiveOnlyChange(shown, shown.copy(liveStatus = LiveConnectionStatus.FAILED)))
    }
}
