package ch.snapper.android.ui

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlertTimeTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")

    @Test fun spanUsesTheLargestWholeUnitLikeIos() {
        assertEquals(RelativeSpan(0, RelativeUnit.SECONDS, true), relativeSpan("2026-12-05T12:00:00Z", now))
        assertEquals(RelativeSpan(59, RelativeUnit.SECONDS, true), relativeSpan("2026-12-05T11:59:01Z", now))
        assertEquals(RelativeSpan(5, RelativeUnit.MINUTES, true), relativeSpan("2026-12-05T11:54:30Z", now))
        assertEquals(RelativeSpan(2, RelativeUnit.HOURS, true), relativeSpan("2026-12-05T11:00:00+01:00", now))
        assertEquals(RelativeSpan(6, RelativeUnit.DAYS, true), relativeSpan("2026-11-29T11:00:00Z", now))
        assertEquals(RelativeSpan(4, RelativeUnit.WEEKS, true), relativeSpan("2026-11-06T12:00:00Z", now))
        assertEquals(RelativeSpan(1, RelativeUnit.MONTHS, true), relativeSpan("2026-11-05T12:00:00Z", now))
        assertEquals(RelativeSpan(12, RelativeUnit.MONTHS, true), relativeSpan("2025-12-06T12:00:00Z", now))
        assertEquals(RelativeSpan(2, RelativeUnit.YEARS, true), relativeSpan("2024-12-01T12:00:00Z", now))
        assertEquals(RelativeSpan(3, RelativeUnit.MINUTES, false), relativeSpan("2026-12-05T12:03:00Z", now))
    }

    @Test fun unparseableOrZonelessTimestampsHaveNoSpan() {
        assertNull(relativeSpan(null, now))
        assertNull(relativeSpan("yesterday", now))
        assertNull(relativeSpan("2026-12-05T12:00:00", now))
    }

    @Test fun badgeToneFollowsIosPriorityColors() {
        assertEquals(AlertBadgeTone.RED, alertBadgeTone("high"))
        assertEquals(AlertBadgeTone.ORANGE, alertBadgeTone("medium"))
        assertEquals(AlertBadgeTone.BLUE, alertBadgeTone("low"))
        assertEquals(AlertBadgeTone.GRAY, alertBadgeTone("critical"))
        assertEquals(AlertBadgeTone.GRAY, alertBadgeTone("HIGH"))
    }
}
