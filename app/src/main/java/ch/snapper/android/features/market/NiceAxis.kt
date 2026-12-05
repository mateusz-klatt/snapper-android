package ch.snapper.android.features.market

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * "Nice" round-number axis layout (Heckbert 1990, Graphics Gems I). Mirrors iOS `NiceAxis.swift`:
 * `[lowerBound, upperBound]` always contains the requested range and every tick is a multiple of [step].
 */
data class NiceAxis(val lowerBound: Double, val upperBound: Double, val step: Double) {
    /** Tick prices at every [step]; a small slack on the upper bound absorbs floating-point drift. */
    val ticks: List<Double>
        get() {
            if (step <= 0.0 || !step.isFinite()) return listOf(lowerBound)
            val limit = upperBound + step * TICK_SLACK
            return generateSequence(0) { it + 1 }
                .map { lowerBound + it * step }
                .takeWhile { it.isFinite() && it <= limit }
                .take(MAX_TICKS)
                .toList()
        }

    private companion object {
        const val TICK_SLACK = 0.001
        const val MAX_TICKS = 64
    }
}

/** Closest nice value (1, 2, 5, 10 × a power of ten), or the smallest nice value ≥ [x] when [round] is false. */
private fun niceNumber(x: Double, round: Boolean): Double {
    val exponent = floor(log10(x))
    val fraction = x / 10.0.pow(exponent)
    val nice = if (round) {
        when {
            fraction < 1.5 -> 1.0
            fraction < 3.0 -> 2.0
            fraction < 7.0 -> 5.0
            else -> 10.0
        }
    } else {
        when {
            fraction <= 1.0 -> 1.0
            fraction <= 2.0 -> 2.0
            fraction <= 5.0 -> 5.0
            else -> 10.0
        }
    }
    return nice * 10.0.pow(exponent)
}

/**
 * Axis layout containing `[min, max]` with roughly [tickCount] round ticks. A flat or inverted range falls
 * back to a span centred on [min] (a unit span, or 1e-6 of the magnitude where a unit would be lost to
 * floating-point rounding) so a degenerate market renders at the plot's vertical midpoint. Inputs or results
 * that are not finite, overflow, or collapse into repeated ticks also fall back to that centred span, so the
 * returned axis always has finite bounds, a positive step and `upperBound > lowerBound`.
 * [tickCount] is clamped to at least 2, where the step formula would otherwise divide by zero.
 */
fun niceAxis(min: Double, max: Double, tickCount: Int): NiceAxis {
    if (!(max > min) || !min.isFinite() || !max.isFinite()) {
        return flatAxis(if (min.isFinite()) min else if (max.isFinite()) max else 0.0)
    }
    val safeTickCount = tickCount.coerceAtLeast(2)
    return layout(min, max, safeTickCount)
        ?: halvedLayout(min, max, safeTickCount) // the nice span or a bound overflowed: lay out half the range, then double it
        ?: flatAxis(min / 2 + max / 2)
}

private fun layout(min: Double, max: Double, tickCount: Int): NiceAxis? {
    val range = niceNumber(max - min, round = false)
    val step = niceNumber(range / (tickCount - 1), round = true)
    val axis = NiceAxis(
        lowerBound = minOf(floor(min / step) * step, min), // floating-point drift must never cut the range off
        upperBound = maxOf(ceil(max / step) * step, max),
        step = step,
    )
    return axis.takeIf { it.isUsable() }
}

private fun halvedLayout(min: Double, max: Double, tickCount: Int): NiceAxis? {
    val half = layout(min / 2, max / 2, tickCount) ?: return null
    return NiceAxis(half.lowerBound * 2, half.upperBound * 2, half.step * 2).takeIf { it.isUsable() }
}

private fun NiceAxis.isUsable(): Boolean =
    lowerBound.isFinite() && upperBound.isFinite() && step.isFinite() && step > 0.0 &&
        upperBound > lowerBound && lowerBound + step > lowerBound

private fun flatAxis(center: Double): NiceAxis {
    val half = maxOf(FLAT_HALF_SPAN, abs(center) * FLAT_RELATIVE_PADDING)
    val axis = NiceAxis(lowerBound = center - half, upperBound = center + half, step = 2 * half)
    return if (axis.isUsable()) axis else NiceAxis(lowerBound = -FLAT_HALF_SPAN, upperBound = FLAT_HALF_SPAN, step = 1.0)
}

private const val FLAT_HALF_SPAN = 0.5
private const val FLAT_RELATIVE_PADDING = 1e-6
