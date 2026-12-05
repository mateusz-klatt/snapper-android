package ch.snapper.android.features.market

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
                .takeWhile { it <= limit }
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
 * back to a unit span centred on [min] so a degenerate market renders at the plot's vertical midpoint.
 * [tickCount] is clamped to at least 2, where the step formula would otherwise divide by zero.
 */
fun niceAxis(min: Double, max: Double, tickCount: Int): NiceAxis {
    if (!(max > min) || !min.isFinite() || !max.isFinite()) {
        return NiceAxis(lowerBound = min - 0.5, upperBound = min + 0.5, step = 1.0)
    }
    val safeTickCount = tickCount.coerceAtLeast(2)
    val range = niceNumber(max - min, round = false)
    val step = niceNumber(range / (safeTickCount - 1), round = true)
    return NiceAxis(
        lowerBound = floor(min / step) * step,
        upperBound = ceil(max / step) * step,
        step = step,
    )
}
