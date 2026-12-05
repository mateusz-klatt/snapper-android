package ch.snapper.android.features.market

import ch.snapper.android.data.DisplayNumbers
import java.math.BigDecimal
import java.math.MathContext
import java.time.DateTimeException
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale

/** Candlestick axis tick selection and labels, mirroring iOS `CandlestickChartView` (4 X ticks, 5 Y ticks). */
object CandleAxisLabels {
    const val X_TICK_COUNT = 4
    const val Y_TICK_COUNT = 5
    private const val INTRADAY_PATTERN = "HH:mm"
    private const val DAY_SKELETON = "MMMd"
    private const val FALLBACK_DAY_PATTERN = "MMM d"
    private const val TICK_SIGNIFICANT_DIGITS = 12

    /** Every candle is labelled when there are at most four; otherwise four labels at 0, n/3, 2n/3 and n-1. */
    fun xTickIndices(candleCount: Int): List<Int> =
        if (candleCount <= X_TICK_COUNT) (0 until candleCount).toList()
        else listOf(0, candleCount / 3, candleCount * 2 / 3, candleCount - 1)

    /**
     * Intraday frames show a 24-hour `HH:mm` (hourly labels collapse to repeated midnights otherwise), 4h shows the
     * abbreviated date plus hour, and daily frames only the abbreviated date. Digits are always Latin and the
     * instant is shown in [zone]. [bestPattern] resolves a locale's date field order for a skeleton.
     */
    fun xLabel(
        openAt: String, timeframe: String, zone: ZoneId, locale: Locale, bestPattern: (String) -> String,
    ): String {
        val instant = try {
            OffsetDateTime.parse(openAt, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
        } catch (_: DateTimeException) {
            return openAt
        }
        val pattern = when (timeframe) {
            "4h" -> "${bestPattern(DAY_SKELETON)} HH"
            "1d" -> bestPattern(DAY_SKELETON)
            else -> INTRADAY_PATTERN
        }
        return runCatching { format(pattern, locale, zone, instant) }
            .recoverCatching { format(FALLBACK_DAY_PATTERN, locale, zone, instant) }
            .getOrDefault(openAt)
    }

    private fun format(pattern: String, locale: Locale, zone: ZoneId, instant: java.time.Instant): String =
        DateTimeFormatter.ofPattern(pattern, locale).withDecimalStyle(DecimalStyle.STANDARD).withZone(zone).format(instant)

    /** Axis prices carry binary noise (0.30000000000000004); rounding to 12 significant digits restores the nice value. */
    fun yLabel(value: Double, locale: Locale): String {
        if (!value.isFinite()) return "—"
        return DisplayNumbers.format(BigDecimal.valueOf(value).round(MathContext(TICK_SIGNIFICANT_DIGITS)), locale)
    }
}
