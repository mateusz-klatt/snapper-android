package ch.snapper.android.features.market

import kotlin.math.abs
import kotlin.math.round
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NiceAxisTest {
    private fun assertAxis(axis: NiceAxis, lower: Double, upper: Double, step: Double) {
        assertEquals(lower, axis.lowerBound, 1e-9)
        assertEquals(upper, axis.upperBound, 1e-9)
        assertEquals(step, axis.step, 1e-9)
    }

    @Test fun zeroToHundredUsesStepTwenty() = assertAxis(niceAxis(0.0, 100.0, 5), 0.0, 100.0, 20.0)

    @Test fun narrowBtcRangeSnapsToTens() =
        assertAxis(niceAxis(76519.34, 76548.70, 5), 76510.0, 76550.0, 10.0)

    @Test fun symmetricRangeAroundZero() = assertAxis(niceAxis(-100.0, 100.0, 5), -100.0, 100.0, 50.0)

    @Test fun flatRangeFallsBackToUnitSpanAroundValue() = assertAxis(niceAxis(42.0, 42.0, 5), 41.5, 42.5, 1.0)

    @Test fun invertedRangeFallsBackToUnitSpanAroundMinimum() = assertAxis(niceAxis(100.0, 0.0, 5), 99.5, 100.5, 1.0)

    @Test fun tickCountBelowTwoIsClamped() {
        assertEquals(niceAxis(0.0, 100.0, 2), niceAxis(0.0, 100.0, 1))
        assertEquals(niceAxis(0.0, 100.0, 2), niceAxis(0.0, 100.0, 0))
        assertEquals(niceAxis(0.0, 100.0, 2), niceAxis(0.0, 100.0, -3))
    }

    @Test fun millionsUseANiceStep() {
        val axis = niceAxis(1_000_000.0, 1_100_000.0, 5)
        assertTrue(axis.step in listOf(10_000.0, 20_000.0, 25_000.0, 50_000.0))
        assertTrue(axis.lowerBound <= 1_000_000.0 && axis.upperBound >= 1_100_000.0)
    }

    @Test fun microRangeKeepsPrecision() {
        val axis = niceAxis(0.000012, 0.000018, 5)
        assertTrue(axis.lowerBound <= 0.000012 && axis.upperBound >= 0.000018)
        assertTrue(axis.step > 0.0 && axis.step < 0.00001)
    }

    @Test fun boundsAreMultiplesOfTheStepAndContainTheRange() {
        listOf(0.0 to 1.0, 3.3 to 97.1, 76519.34 to 76548.70, -7.5 to 12.25, 0.00012 to 0.0045).forEach { (min, max) ->
            val axis = niceAxis(min, max, 5)
            assertTrue(axis.lowerBound <= min && axis.upperBound >= max)
            listOf(axis.lowerBound, axis.upperBound).forEach {
                val ratio = it / axis.step
                assertTrue("$it is not a multiple of ${axis.step}", abs(ratio - round(ratio)) < 1e-6)
            }
        }
    }

    @Test fun ticksCoverTheAxisInclusively() {
        assertEquals(listOf(0.0, 20.0, 40.0, 60.0, 80.0, 100.0), niceAxis(0.0, 100.0, 5).ticks)
        assertEquals(listOf(41.5, 42.5), niceAxis(42.0, 42.0, 5).ticks)
    }

    private fun assertSane(axis: NiceAxis) {
        assertTrue("bounds must be finite: $axis", axis.lowerBound.isFinite() && axis.upperBound.isFinite())
        assertTrue("step must be finite and positive: $axis", axis.step.isFinite() && axis.step > 0.0)
        assertTrue("span must be positive: $axis", axis.upperBound > axis.lowerBound)
        val ticks = axis.ticks
        assertTrue("ticks must be distinct and ascending: $ticks", ticks.zipWithNext().all { (a, b) -> b > a })
        assertTrue(ticks.isNotEmpty() && ticks.all { it.isFinite() })
    }

    @Test fun flatRangeAtOneE20KeepsAPositiveSpanAndDistinctTicks() {
        val axis = niceAxis(1e20, 1e20, 5)
        assertSane(axis)
        assertTrue(axis.lowerBound < 1e20 && axis.upperBound > 1e20)
        assertEquals(2, axis.ticks.size)
    }

    @Test fun flatRangeKeepsTheUnitSpanWhereItIsRepresentable() = assertAxis(niceAxis(70_000.0, 70_000.0, 5), 69_999.5, 70_000.5, 1.0)

    @Test fun nonFiniteInputsFallBackToAFiniteAxis() {
        listOf(
            Double.NaN to Double.NaN, Double.NaN to 5.0, 5.0 to Double.NaN,
            Double.POSITIVE_INFINITY to Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY,
            0.0 to Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY to 0.0,
        ).forEach { (min, max) -> assertSane(niceAxis(min, max, 5)) }
    }

    @Test fun hugeSpansStayFiniteAndContainTheRange() {
        listOf(0.0 to 1e300, -1e300 to 1e300, 1e307 to 1.2e308).forEach { (min, max) ->
            val axis = niceAxis(min, max, 5)
            assertSane(axis)
            assertTrue("$axis must contain $min..$max", axis.lowerBound <= min && axis.upperBound >= max)
        }
    }

    @Test fun overflowingSpanIsLaidOutOnTheHalvedRange() {
        val axis = niceAxis(-1e308, 1e308, 5)
        assertSane(axis)
        assertTrue(axis.lowerBound <= -1e308 && axis.upperBound >= 1e308)
        assertSane(niceAxis(-Double.MAX_VALUE, Double.MAX_VALUE, 5))
    }

    @Test fun largestFiniteFlatValueFallsBackToAUnitDomain() {
        assertSane(niceAxis(Double.MAX_VALUE, Double.MAX_VALUE, 5))
    }

    @Test fun adjacentLargeDoublesNeverRepeatTicks() {
        val low = 1e20
        assertSane(niceAxis(low, Math.nextUp(low), 5))
    }

    @Test fun subnormalSpansStayUsable() {
        assertSane(niceAxis(0.0, java.lang.Double.MIN_VALUE, 5))
    }
}
