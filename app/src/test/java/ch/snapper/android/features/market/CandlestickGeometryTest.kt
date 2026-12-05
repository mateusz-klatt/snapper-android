package ch.snapper.android.features.market

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandlestickGeometryTest {
    private val domain = NiceAxis(0.0, 100.0, 20.0)
    private val plot = Rect(56f, 0f, 356f, 200f)

    @Test fun candlesAreCentredInTheirSlots() {
        assertEquals(86f, CandlestickGeometry.pixelX(0, 5, 300f, 56f), 0.001f)
        assertEquals(326f, CandlestickGeometry.pixelX(4, 5, 300f, 56f), 0.001f)
        assertEquals(206f, CandlestickGeometry.pixelX(0, 0, 300f, 56f), 0.001f)
    }

    @Test fun higherPricesRenderHigher() {
        assertEquals(200f, CandlestickGeometry.pixelY(0.0, domain, 0f, 200f), 0.001f)
        assertEquals(0f, CandlestickGeometry.pixelY(100.0, domain, 0f, 200f), 0.001f)
        assertEquals(100f, CandlestickGeometry.pixelY(50.0, domain, 0f, 200f), 0.001f)
    }

    @Test fun zeroSpanMapsToTheMiddle() {
        assertEquals(100f, CandlestickGeometry.pixelY(5.0, NiceAxis(5.0, 5.0, 1.0), 0f, 200f), 0.001f)
    }

    @Test fun domainsNearTheDoubleLimitMapToFiniteOrderedPixels() {
        val huge = NiceAxis(-1e308, 1e308, 1e307)
        val low = CandlestickGeometry.pixelY(-1e308, huge, 0f, 200f)
        val mid = CandlestickGeometry.pixelY(0.0, huge, 0f, 200f)
        val high = CandlestickGeometry.pixelY(1e308, huge, 0f, 200f)
        assertTrue(low.isFinite() && mid.isFinite() && high.isFinite())
        assertEquals(200f, low, 0.001f)
        assertEquals(100f, mid, 0.001f)
        assertEquals(0f, high, 0.001f)
    }

    @Test fun bodyWidthIsCappedAndFloored() {
        assertEquals(5f, CandlestickGeometry.bodyWidth(300f, 3), 0.001f)
        assertEquals(1f, CandlestickGeometry.bodyWidth(300f, 1000), 0.001f)
        assertEquals(5f, CandlestickGeometry.bodyWidth(300f, 0), 0.001f)
        assertEquals(3.5f, CandlestickGeometry.bodyWidth(100f, 20), 0.001f)
    }

    @Test fun bodySpansOpenToClose() {
        val body = CandlestickGeometry.bodyRect(0, 5, 20.0, 80.0, domain, plot, 4f)
        assertEquals(40f, body.top, 0.001f)
        assertEquals(160f, body.bottom, 0.001f)
        assertEquals(4f, body.width, 0.001f)
    }

    @Test fun dojiKeepsAOnePixelBody() {
        val body = CandlestickGeometry.bodyRect(0, 5, 50.0, 50.0, domain, plot, 4f)
        assertTrue(body.height >= 1f)
    }

    @Test fun wickRunsFromHighToLowAtTheCandleCentre() {
        val (top, bottom) = CandlestickGeometry.wickEndpoints(2, 5, 90.0, 10.0, domain, plot)
        assertEquals(top.x, bottom.x, 0.001f)
        assertEquals(20f, top.y, 0.001f)
        assertEquals(180f, bottom.y, 0.001f)
    }
}
