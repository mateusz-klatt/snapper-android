package ch.snapper.android.features.market

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class CandleAxisLabelsTest {
    private val pattern: (String) -> String = { if (it == "MMMd") "MMM d" else it }
    private val zone = ZoneId.of("Europe/Zurich")

    @Test fun fewCandlesAreAllLabelled() {
        assertEquals(emptyList<Int>(), CandleAxisLabels.xTickIndices(0))
        assertEquals(listOf(0, 1, 2), CandleAxisLabels.xTickIndices(3))
        assertEquals(listOf(0, 1, 2, 3), CandleAxisLabels.xTickIndices(4))
    }

    @Test fun manyCandlesGetFourSpreadLabels() {
        assertEquals(listOf(0, 1, 3, 4), CandleAxisLabels.xTickIndices(5))
        assertEquals(listOf(0, 33, 66, 99), CandleAxisLabels.xTickIndices(100))
    }

    @Test fun intradayFramesUseTwentyFourHourClockInTheDisplayZone() {
        listOf("1m", "5m", "15m", "1h").forEach {
            assertEquals("14:30", CandleAxisLabels.xLabel("2026-07-01T12:30:00Z", it, zone, Locale.US, pattern))
        }
    }

    @Test fun fourHourFramesShowDateAndHour() {
        assertEquals("Jul 1 14", CandleAxisLabels.xLabel("2026-07-01T12:30:00Z", "4h", zone, Locale.US, pattern))
    }

    @Test fun dailyFramesShowOnlyTheDate() {
        assertEquals("Jul 1", CandleAxisLabels.xLabel("2026-07-01T12:30:00Z", "1d", zone, Locale.US, pattern))
    }

    @Test fun digitsStayLatinInArabicLocales() {
        assertEquals("14:30", CandleAxisLabels.xLabel("2026-07-01T12:30:00Z", "1h", zone, Locale.forLanguageTag("ar-AE"), pattern))
    }

    @Test fun unparsableTimestampsAreShownAsReceived() {
        assertEquals("garbage", CandleAxisLabels.xLabel("garbage", "1h", zone, Locale.US, pattern))
    }

    @Test fun yLabelsDropBinaryFloatingPointNoise() {
        assertEquals("0.3", CandleAxisLabels.yLabel(0.1 + 0.2, Locale.US))
    }
}
