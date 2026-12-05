package ch.snapper.android.features.market

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure coordinate mapping for the candlestick canvas, mirroring iOS `CandlestickGeometry.swift`.
 * X is index based (candles are evenly spread over the plot); Y is price based and inverted because
 * canvas Y grows downwards while a higher price renders higher.
 */
object CandlestickGeometry {
    const val MAX_BODY_WIDTH = 5f
    const val MIN_BODY_WIDTH = 1f
    private const val BODY_SLOT_FRACTION = 0.7f

    /** Centre of candle [index]; edge candles sit half a slot inside the plot so they clear the axis gutter. */
    fun pixelX(index: Int, count: Int, plotWidth: Float, plotMinX: Float): Float {
        if (count <= 0) return plotMinX + plotWidth / 2f
        val slot = plotWidth / count
        return plotMinX + slot * (index + 0.5f)
    }

    /** Lower bound maps to [plotMaxY] (bottom), upper bound to [plotMinY] (top); a zero span maps to the centre. */
    fun pixelY(price: Double, domain: NiceAxis, plotMinY: Float, plotMaxY: Float): Float {
        // Halve before subtracting so domains near the Double limits cannot overflow to Infinity or NaN.
        val halfSpan = domain.upperBound / 2 - domain.lowerBound / 2
        if (!(halfSpan > 0.0) || !halfSpan.isFinite()) return (plotMinY + plotMaxY) / 2f
        val offset = (price / 2 - domain.lowerBound / 2) / halfSpan
        return plotMaxY - (plotMaxY - plotMinY) * offset.toFloat()
    }

    /** Body width derived from the candle slot, capped for sparse charts and floored for dense ones. */
    fun bodyWidth(plotWidth: Float, count: Int): Float {
        if (count <= 0) return MAX_BODY_WIDTH
        return (plotWidth / count * BODY_SLOT_FRACTION).coerceIn(MIN_BODY_WIDTH, MAX_BODY_WIDTH)
    }

    /** The `[open, close]` band centred on the candle; doji candles keep a one-pixel body so they stay visible. */
    fun bodyRect(
        index: Int, count: Int, open: Double, close: Double, domain: NiceAxis, plotRect: Rect, bodyWidth: Float,
    ): Rect {
        val centerX = pixelX(index, count, plotRect.width, plotRect.left)
        val openY = pixelY(open, domain, plotRect.top, plotRect.bottom)
        val closeY = pixelY(close, domain, plotRect.top, plotRect.bottom)
        val top = min(openY, closeY)
        val height = max(abs(openY - closeY), 1f)
        return Rect(centerX - bodyWidth / 2f, top, centerX + bodyWidth / 2f, top + height)
    }

    /** Vertical wick from [high] (first) to [low] (second). */
    fun wickEndpoints(
        index: Int, count: Int, high: Double, low: Double, domain: NiceAxis, plotRect: Rect,
    ): Pair<Offset, Offset> {
        val centerX = pixelX(index, count, plotRect.width, plotRect.left)
        return Offset(centerX, pixelY(high, domain, plotRect.top, plotRect.bottom)) to
            Offset(centerX, pixelY(low, domain, plotRect.top, plotRect.bottom))
    }
}
