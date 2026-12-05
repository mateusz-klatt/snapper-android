package ch.snapper.android.features.market

import ch.snapper.android.MarketState
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.features.marketcontext.MarketContextSelection
import ch.snapper.android.features.marketcontext.MarketContextState
import ch.snapper.android.features.marketcontext.MarketMetrics
import java.math.BigDecimal

/**
 * Leading-edge throttle for live candle and tick presentation, mirroring the iOS `MarketDataViewModel`:
 * the first update in a 200 ms window is shown immediately and later ones wait for the window to reopen.
 * Presentation only; the live transport and reducer are untouched.
 */
object MarketLiveThrottle {
    const val WINDOW_MILLIS = 200L

    /** Milliseconds to hold back an update emitted at [nowMillis]; zero when no emission happened inside the window. */
    fun delayMillis(lastEmittedAtMillis: Long?, nowMillis: Long, windowMillis: Long = WINDOW_MILLIS): Long {
        val last = lastEmittedAtMillis ?: return 0L
        val elapsed = nowMillis - last
        if (elapsed < 0L) return 0L
        return (windowMillis - elapsed).coerceIn(0L, windowMillis)
    }

    /** Only streamed candles and ticks are throttled; selection, loading, error and status changes apply at once. */
    fun isLiveOnlyChange(shown: MarketState, incoming: MarketState): Boolean =
        incoming.copy(candles = shown.candles, tick = shown.tick) == shown
}

fun LiveMarketFrame.Tick.matches(exchange: String, instrument: String): Boolean =
    selection.exchange == exchange && selection.instrument == instrument

object MarketLiveUpdates {
    /** The delayed badge follows the latest tick of the displayed market only. */
    fun isDelayed(tick: LiveMarketFrame.Tick?, exchange: String, instrument: String): Boolean =
        tick != null && tick.matches(exchange, instrument) && tick.isDelayed

    /**
     * What the screen may show for [market] under the current catalog [selection]. Like iOS, which clears candles,
     * metrics and ticks whenever the exchange, instrument or timeframe changes, a market that belongs to another
     * selection (an exchange switch whose catalog is empty, still loading or failed never starts a new load) must not
     * leave its chart, KPIs or delayed badge behind: it is replaced by an empty placeholder state that keeps only the
     * connection status. Its stream dot is the default DISCONNECTED: the socket may still be feeding the old
     * market, which says nothing about the selection on screen.
     */
    fun forSelection(market: MarketState, selection: MarketCatalogState): MarketState =
        if (isCurrent(market, selection)) market
        else MarketState(selection.exchange, selection.instrument, selection.timeframe, liveStatus = market.liveStatus)

    fun isCurrent(market: MarketState, selection: MarketCatalogState): Boolean =
        market.exchange == selection.exchange && market.instrument == selection.instrument && market.timeframe == selection.timeframe

    /** The KPI metrics belong to the market they were calculated for; for any other selection the grid shows placeholders. */
    fun forSelection(context: MarketContextState, selection: MarketCatalogState): MarketContextState =
        if (context.selection == MarketContextSelection(selection.exchange, selection.instrument)) context
        else context.copy(metrics = null, metricsLoading = false, metricsFailed = false)
}

/** The 2x2 KPI grid values: the cached 24h metrics, with the last price following the live tick like iOS. */
data class MarketKpis(
    val lastPrice: BigDecimal?, val changePercent: BigDecimal?, val high: BigDecimal?, val low: BigDecimal?,
) {
    companion object {
        fun from(metrics: MarketMetrics?, tick: LiveMarketFrame.Tick?, exchange: String, symbol: String): MarketKpis {
            val livePrice = tick?.takeIf { it.matches(exchange, symbol) }?.last
            return MarketKpis(livePrice ?: metrics?.lastPrice, metrics?.changePercent, metrics?.high, metrics?.low)
        }
    }
}
