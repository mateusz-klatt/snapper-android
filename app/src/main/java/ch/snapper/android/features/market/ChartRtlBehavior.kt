package ch.snapper.android.features.market

import java.util.Locale

enum class ChartEdge { LEADING, TRAILING }

/**
 * Chart axis orientation, mirroring iOS `ChartRTLBehavior`. The RTL country set is the locked iOS set
 * {AE, IL, IR}; the layout direction is honoured as well so system RTL languages mirror the axis too.
 * "Leading" is the physical left edge of the canvas, because chart drawing does not mirror.
 */
object ChartRtlBehavior {
    private val rtlCountries = setOf("AE", "IL", "IR")

    fun isRtl(country: String, layoutIsRtl: Boolean): Boolean =
        layoutIsRtl || country.uppercase(Locale.ROOT) in rtlCountries

    fun yAxisEdge(country: String, layoutIsRtl: Boolean): ChartEdge =
        if (isRtl(country, layoutIsRtl)) ChartEdge.LEADING else ChartEdge.TRAILING
}
