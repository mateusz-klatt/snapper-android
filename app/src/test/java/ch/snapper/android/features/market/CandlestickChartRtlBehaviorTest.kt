package ch.snapper.android.features.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandlestickChartRtlBehaviorTest {
    @Test fun lockedRtlCountriesSwapTheAxisToTheLeadingSide() {
        listOf("AE", "IL", "IR", "ae").forEach {
            assertTrue(ChartRtlBehavior.isRtl(it, layoutIsRtl = false))
            assertEquals(ChartEdge.LEADING, ChartRtlBehavior.yAxisEdge(it, layoutIsRtl = false))
        }
    }

    @Test fun otherCountriesKeepTheAxisTrailing() {
        listOf("US", "CH", "", "SA").forEach {
            assertFalse(ChartRtlBehavior.isRtl(it, layoutIsRtl = false))
            assertEquals(ChartEdge.TRAILING, ChartRtlBehavior.yAxisEdge(it, layoutIsRtl = false))
        }
    }

    @Test fun rtlLayoutDirectionSwapsTheAxisEvenWithoutAnRtlCountry() {
        assertEquals(ChartEdge.LEADING, ChartRtlBehavior.yAxisEdge("US", layoutIsRtl = true))
    }
}
