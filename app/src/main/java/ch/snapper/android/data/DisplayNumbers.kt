package ch.snapper.android.data

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

/** Formatting never changes the exact domain value or rounds fractional financial digits. */
object DisplayNumbers {
    fun format(value: BigDecimal?, locale: Locale, minimumFractionDigits: Int = 0): String {
        val number = value?.stripTrailingZeros() ?: return "—"
        val minimum = minimumFractionDigits.coerceAtLeast(0)
        val plain = if (minimum > number.scale()) number.setScale(minimum).toPlainString() else number.toPlainString()
        if (locale == Locale.ROOT) return plain
        return runCatching {
            NumberFormat.getNumberInstance(locale).apply {
                maximumFractionDigits = number.scale().coerceAtLeast(minimum)
                this.minimumFractionDigits = minimum
                roundingMode = RoundingMode.UNNECESSARY
            }.format(number)
        }.getOrDefault(plain)
    }
}
