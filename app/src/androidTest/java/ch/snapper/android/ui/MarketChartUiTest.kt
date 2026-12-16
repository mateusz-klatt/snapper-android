package ch.snapper.android.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import ch.snapper.android.MarketState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.*
import ch.snapper.android.features.live.MarketStreamState
import ch.snapper.android.features.market.MarketCatalogActions
import ch.snapper.android.features.market.MarketCatalogState
import ch.snapper.android.features.market.MarketSelection
import ch.snapper.android.features.marketcontext.MarketContextSelection
import ch.snapper.android.features.marketcontext.MarketContextState
import ch.snapper.android.features.marketcontext.MarketMetrics
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsSelection
import ch.snapper.android.features.marketdiagnostics.MarketDiagnosticsState
import java.math.BigDecimal
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MarketChartUiTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()

    private fun instrument(symbol: String, tradable: Boolean = true) =
        InstrumentDto(symbol, symbol, symbol, "kraken", tradable, true, canMarketData = true, instrumentKind = "spot")

    private fun candles(count: Int = 30) = List(count) { index ->
        val base = BigDecimal("100") + BigDecimal(index % 7)
        CandleDto("BTC-USD", "kraken", "1h", Instant.parse("2026-10-16T00:00:00Z").plusSeconds(3_600L * index).toString(),
            base, base + BigDecimal("3.123456"), base - BigDecimal("2.5"), base + BigDecimal(if (index % 2 == 0) 1 else -1), BigDecimal.TEN)
    }

    private fun tick(delayed: Boolean, symbol: String = "BTC-USD") = LiveMarketFrame.Tick(LiveSelection("kraken", symbol, "1h"),
        LiveStamp("session", 1, "tick", Instant.parse("2026-10-16T00:30:00Z")), BigDecimal("101.5"), null, null,
        BigDecimal.ONE, delayed, null)

    private val catalog = MarketCatalogState(exchanges = listOf("kraken"), exchange = "kraken", instrument = "BTC-USD",
        timeframe = "1h", instruments = listOf(instrument("BTC-USD"), instrument("ETH-USD", tradable = false)))
    private val context = MarketContextState(MarketContextSelection("kraken", "BTC-USD"), permitted = true,
        metrics = MarketMetrics(BigDecimal("101"), BigDecimal("-1.5"), BigDecimal("110"), BigDecimal("95")))

    private fun showScreen(state: () -> MarketState, catalogState: () -> MarketCatalogState = { catalog },
        actions: MarketCatalogActions = MarketCatalogActions(), contextState: () -> MarketContextState = { context },
        diagnostics: MarketDiagnosticsState = MarketDiagnosticsState()) {
        compose.setContent {
            CompositionLocalProvider(LocalNumberLocale provides Locale.US) {
                MaterialTheme { LazyColumn {
                    marketScreen(state(), { _, _, _ -> }, catalogState(), actions, contextState(), diagnostics = diagnostics)
                } }
            }
        }
    }

    @Test fun candlesRenderAsAChartAndNeverAsPlainTextRows() {
        val rows = candles()
        showScreen({ MarketState("kraken", "BTC-USD", "1h", rows) })
        compose.onNodeWithTag("market.chart").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.chart.empty").assertDoesNotExist()
        compose.onNodeWithTag("market.load").assertDoesNotExist()
        compose.onNodeWithText("kraken · BTC-USD · 1h").assertDoesNotExist()
        rows.forEach { row ->
            compose.onNodeWithText(row.high.stripTrailingZeros().toPlainString()).assertDoesNotExist()
            compose.onNodeWithText(row.openAt).assertDoesNotExist()
        }
    }

    @Test fun emptyMarketShowsThePlaceholderInsteadOfTheChart() {
        var message = ""
        compose.setContent {
            message = stringResource(R.string.no_candles)
            MaterialTheme { Surface { CandlestickChart(emptyList(), "1h") } }
        }
        compose.onNodeWithTag("market.chart.empty").assertIsDisplayed()
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithTag("market.chart").assertDoesNotExist()
    }

    @Test fun sectionsFollowTheIosOrderAndKpisFormATwoByTwoGrid() {
        val peer = RelatedMarketInstrumentDto("peer", "ETH-USD", "kraken", "crypto", "proxy", isSelected = false)
        val related = RelatedMarketPayloadDto(RelatedMarketSelectionDto("kraken", "BTC-USD"),
            RelatedMarketUnderlyingDto("underlying", "BTC", "Bitcoin", "crypto"),
            listOf(RelatedMarketGroupDto("proxy", "Proxies", listOf(peer))))
        val diagnostics = MarketDiagnosticsState(permitted = true, selection = MarketDiagnosticsSelection("kraken", "BTC-USD", "1h"),
            pairs = listOf(MarketPairStatsDto("kraken:BTC-USD", "kraken:ETH-USD", BigDecimal("0.9"), 25, null, BigDecimal("0.01"), null, null, 25, true)),
            pairsLoaded = true)
        showScreen({ MarketState("kraken", "BTC-USD", "1h", candles(), tick = tick(delayed = false),
            stream = MarketStreamState.LIVE) },
            contextState = { context.copy(related = related) }, diagnostics = diagnostics)
        fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot
        val last = top("marketContext.metric.last")
        val change = top("marketContext.metric.change")
        val high = top("marketContext.metric.high")
        val low = top("marketContext.metric.low")
        assertEquals(last.y, change.y, 1f)
        assertEquals(high.y, low.y, 1f)
        assertEquals(last.x, high.x, 1f)
        assertEquals(change.x, low.x, 1f)
        assertTrue(high.y > last.y && change.x > last.x)
        // iOS MarketDataView order: selector, related instruments, pair stats, KPI grid, chart card, status.
        val order = listOf(
            "market.instrument", "marketContext.related.peer", "marketDiagnostics.peer.kraken.ETH-USD",
            "marketContext.metric.last", "market.chart", "market.stream",
        ).map { it to top(it).y }
        assertEquals(order.toString(), order.sortedBy { it.second }.map { it.first }, order.map { it.first })
        assertTrue(order.zipWithNext().all { (above, below) -> above.second < below.second })
    }

    @Test fun staleMarketOfAnotherExchangeIsNeverShownForTheCurrentSelection() {
        val catalogState = mutableStateOf(catalog)
        val market = MarketState("kraken", "BTC-USD", "1h", candles(), tick = tick(delayed = true))
        showScreen({ market }, { catalogState.value })
        compose.onNodeWithTag("market.chart").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.delayed").assertExists()
        compose.onNodeWithTag("marketContext.metric.last").assertTextContains("101.5", substring = true)
        // Switching to an exchange whose catalog is empty or failed never starts a load for the new selection.
        compose.runOnIdle {
            catalogState.value = catalog.copy(exchange = "coinbase", exchanges = listOf("kraken", "coinbase"), instrument = "",
                instruments = emptyList(), error = UiError.NETWORK)
        }
        compose.onNodeWithTag("market.chart").assertDoesNotExist()
        compose.onNodeWithTag("market.chart.empty").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.delayed").assertDoesNotExist()
        compose.onNodeWithTag("marketContext.metric.last").assertTextContains("—", substring = true)
        compose.onNodeWithTag("marketContext.metric.high").assertTextContains("—", substring = true)
        compose.runOnIdle { catalogState.value = catalog }
        compose.onNodeWithTag("market.chart").performScrollTo().assertIsDisplayed()
    }

    @Test fun delayedBadgeShowsOnlyForADelayedTickOfTheDisplayedMarket() {
        var delayed = ""
        val tick = mutableStateOf<LiveMarketFrame.Tick?>(tick(delayed = true))
        compose.setContent {
            delayed = stringResource(R.string.market_status_delayed)
            CompositionLocalProvider(LocalNumberLocale provides Locale.US) {
                MaterialTheme { LazyColumn {
                    marketScreen(MarketState("kraken", "BTC-USD", "1h", candles(), tick = tick.value), { _, _, _ -> }, catalog, context = context)
                } }
            }
        }
        compose.onNodeWithTag("market.delayed").performScrollTo().assertIsDisplayed().assertTextEquals(delayed)
        compose.runOnIdle { tick.value = tick(delayed = false) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("market.delayed").fetchSemanticsNodes().isEmpty() }
        // Present a delayed tick of the displayed market first, so its replacement by another market's tick is observable.
        compose.runOnIdle { tick.value = tick(delayed = true) }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("market.delayed").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { tick.value = tick(delayed = true, symbol = "ETH-USD") }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("market.delayed").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("market.delayed").assertDoesNotExist()
    }

    @Test fun pickerSheetOpensSearchesAndSelects() {
        val catalogState = mutableStateOf(catalog)
        val actions = MarketCatalogActions(
            search = { catalogState.value = catalogState.value.copy(query = it) },
            selectInstrument = { catalogState.value = MarketSelection.instrument(catalogState.value, it) },
        )
        showScreen({ MarketState("kraken", "BTC-USD", "1h", candles()) }, { catalogState.value }, actions)
        compose.onNodeWithTag("market.picker").assertDoesNotExist()
        compose.onNodeWithTag("market.instrument").performClick()
        compose.onNodeWithTag("market.picker").assertIsDisplayed()
        compose.onNodeWithTag("market.picker.row.BTC-USD").assertExists()
        compose.onNodeWithTag("market.search").performTextInput("eth")
        compose.onNodeWithTag("market.picker.row.BTC-USD").assertDoesNotExist()
        compose.onNodeWithTag("market.picker.row.ETH-USD").performClick()
        compose.onNodeWithTag("market.picker").assertDoesNotExist()
        compose.runOnIdle { assertEquals("ETH-USD", catalogState.value.instrument) }
        compose.onNodeWithTag("market.instrument").assertTextEquals("ETH-USD")
    }

    private fun axisRun(layout: LayoutDirection, locale: Locale): Pair<Int, Int> {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layout, LocalNumberLocale provides locale) {
                MaterialTheme { Surface(color = Color.White) { CandlestickChart(candles(), "1h", Modifier.width(360.dp)) } }
            }
        }
        val pixels = compose.onNodeWithTag("market.chart").captureToImage().toPixelMap()
        fun ink(x: Int, y: Int) = pixels[x, y].let { abs(it.red - 1f) + abs(it.green - 1f) + abs(it.blue - 1f) > 0.03f }
        val plotRows = 0 until pixels.height - (XAxisLabelHeightDp * compose.density.density).toInt()
        // A grid line is the only thing that paints a long unbroken horizontal run inside the plot area.
        val best = plotRows.map { y ->
            var bestStart = 0; var bestLength = 0; var start = -1
            for (x in 0..pixels.width) {
                if (x < pixels.width && ink(x, y)) { if (start < 0) start = x }
                else if (start >= 0) { if (x - start > bestLength) { bestLength = x - start; bestStart = start }; start = -1 }
            }
            bestStart to bestLength
        }.maxByOrNull { it.second }!!
        return best.first to best.first + best.second
    }

    private val gutterDp = 56
    private val XAxisLabelHeightDp = 20

    @Test fun rtlLayoutPlacesTheYAxisGutterOnTheLeft() {
        val (start, end) = axisRun(LayoutDirection.Rtl, Locale.US)
        val gutter = gutterDp * compose.density.density
        assertEquals(gutter, start.toFloat(), 3f)
        assertTrue(end > start)
    }

    @Test fun rtlCountryPlacesTheYAxisGutterOnTheLeftEvenInAnLtrLayout() {
        val (start, _) = axisRun(LayoutDirection.Ltr, Locale.forLanguageTag("ar-AE"))
        assertEquals(gutterDp * compose.density.density, start.toFloat(), 3f)
    }

    @Test fun ltrPlacesTheYAxisGutterOnTheRight() {
        val (start, end) = axisRun(LayoutDirection.Ltr, Locale.US)
        val width = compose.onNodeWithTag("market.chart").fetchSemanticsNode().size.width
        assertEquals(0f, start.toFloat(), 3f)
        assertEquals(width - gutterDp * compose.density.density, end.toFloat(), 3f)
    }
}
