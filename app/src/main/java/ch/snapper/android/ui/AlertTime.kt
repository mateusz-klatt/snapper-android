package ch.snapper.android.ui

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/** The units the iOS `RelativeDateTimeFormatter` steps through, smallest first. */
internal enum class RelativeUnit { SECONDS, MINUTES, HOURS, DAYS, WEEKS, MONTHS, YEARS }

/** "[amount] [unit] ago" when [past], else "in [amount] [unit]". */
internal data class RelativeSpan(val amount: Long, val unit: RelativeUnit, val past: Boolean)

/**
 * The span from an ISO timestamp with an explicit offset to [now], in the largest unit that is at least one, like the
 * iOS `AlertRow.relativeTimestamp`. Months count 30 days and years 365. Null when [source] does not parse, so the caller
 * can fall back to the absolute timestamp.
 */
internal fun relativeSpan(source: String?, now: Instant): RelativeSpan? {
    val instant = try {
        OffsetDateTime.parse(source ?: return null, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()
    } catch (_: DateTimeException) {
        return null
    }
    val delta = Duration.between(instant, now).seconds
    val seconds = abs(delta)
    val days = seconds / SECONDS_PER_DAY
    val (amount, unit) = when {
        seconds < 60 -> seconds to RelativeUnit.SECONDS
        seconds < 3_600 -> seconds / 60 to RelativeUnit.MINUTES
        seconds < SECONDS_PER_DAY -> seconds / 3_600 to RelativeUnit.HOURS
        days < 7 -> days to RelativeUnit.DAYS
        days < 30 -> days / 7 to RelativeUnit.WEEKS
        days < 365 -> days / 30 to RelativeUnit.MONTHS
        else -> days / 365 to RelativeUnit.YEARS
    }
    return RelativeSpan(amount, unit, delta >= 0)
}

private const val SECONDS_PER_DAY = 86_400L
