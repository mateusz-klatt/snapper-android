package ch.snapper.android.features.market

import ch.snapper.android.MarketState
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.LiveMarketFrame
import ch.snapper.android.features.marketcontext.MarketMetrics
import java.math.BigDecimal
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant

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
    private val timeframeDurations = mapOf(
        "1m" to Duration.ofMinutes(1), "5m" to Duration.ofMinutes(5), "15m" to Duration.ofMinutes(15),
        "1h" to Duration.ofHours(1), "4h" to Duration.ofHours(4), "1d" to Duration.ofDays(1),
    )

    /** The delayed badge follows the latest tick of the displayed market only. */
    fun isDelayed(tick: LiveMarketFrame.Tick?, exchange: String, instrument: String): Boolean =
        tick != null && tick.matches(exchange, instrument) && tick.isDelayed

    /**
     * Folds the last traded price into the still-forming latest candle: close becomes the price and the high/low
     * widen when exceeded. Complete candles, ticks outside the candle's interval and ticks older than the candle's
     * own stamp leave the list untouched (same instance), so a stale tick can never rewrite history.
     */
    fun applyTick(candles: List<CandleDto>, tick: LiveMarketFrame.Tick?, timeframe: String): List<CandleDto> {
        val price = tick?.last ?: return candles
        val latest = candles.lastOrNull() ?: return candles
        if (latest.complete == true || !tick.matches(latest.exchange, latest.instrument)) return candles
        val duration = timeframeDurations[timeframe] ?: return candles
        val openAt = parse(latest.openAt) ?: return candles
        val at = tick.stamp.timestamp
        if (at < openAt || at >= openAt.plus(duration)) return candles
        val stamped = latest.timestamp?.let(::parse)
        if (stamped != null && stamped > at) return candles
        val high = if (price > latest.high) price else latest.high
        val low = if (price < latest.low) price else latest.low
        if (price.compareTo(latest.close) == 0 && high === latest.high && low === latest.low) return candles
        return candles.dropLast(1) + latest.copy(close = price, high = high, low = low)
    }

    private fun parse(value: String): Instant? = try { Instant.parse(value) } catch (_: DateTimeException) { null }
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
