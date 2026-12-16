package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import ch.snapper.android.MarketState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.*
import ch.snapper.android.features.live.LiveConnectionStatus
import ch.snapper.android.features.live.MarketStreamState
import ch.snapper.android.features.market.MarketCatalogState
import ch.snapper.android.features.marketcontext.MarketContextSelection
import ch.snapper.android.features.marketcontext.MarketContextState
import ch.snapper.android.features.marketcontext.MarketMetrics
import java.math.BigDecimal
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MarketLiveRecordsUiTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()

    private val catalog = MarketCatalogState(
        exchanges = listOf("kraken"), exchange = "kraken", instrument = "ETH-USD", timeframe = "5m",
        instruments = listOf(InstrumentDto("instrument", "symbol", "ETH-USD", "kraken", false, true,
            canMarketData = true, instrumentKind = "spot")),
    )
    private val candle = CandleDto("ETH-USD", "kraken", "5m", "2026-10-16T10:00:00Z",
        BigDecimal("12.123456789012345678"), BigDecimal("14"), BigDecimal("10"),
        BigDecimal("13.987654321098765432"), BigDecimal("0.000000123456789123"))
    private val context = MarketContextState(MarketContextSelection("kraken", "ETH-USD"), permitted = true,
        metrics = MarketMetrics(BigDecimal("13.987654321098765432"), BigDecimal("1.250000000000000001"),
            BigDecimal("14.5"), BigDecimal("9.5")))

    private fun populated() = MarketState("kraken", "ETH-USD", "5m", listOf(candle))

    private fun tick(price: String, delayed: Boolean = false) = LiveMarketFrame.Tick(LiveSelection("kraken", "ETH-USD", "5m"),
        LiveStamp("session", 7, "tick", Instant.parse("2026-10-16T10:01:00Z")), BigDecimal(price), null, null,
        BigDecimal.ONE, delayed, null)

    private fun show(screen: () -> MarketState, load: (String, String, String) -> Unit = { _, _, _ -> error("Rendering must not load") }) {
        compose.setContent {
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen(), load, catalog, context = context)
                } }
            }
        }
    }

    @Test fun candlesRenderAsAChartWithExactKpisAndNoPlainTextDump() {
        show(screen = { populated() })
        compose.onNodeWithTag("market.load").assertDoesNotExist()
        compose.onNodeWithTag("market.chart").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("marketContext.metric.last").performScrollTo()
            .assertTextContains("13.987654321098765432", substring = true)
        compose.onNodeWithTag("marketContext.metric.change").assertTextContains("1.250000000000000001%", substring = true)
        compose.onNodeWithTag("marketContext.metric.high").assertTextContains("14.5", substring = true)
        compose.onNodeWithTag("marketContext.metric.low").assertTextContains("9.5", substring = true)
        compose.onNodeWithText("kraken · ETH-USD · 5m").assertDoesNotExist()
        compose.onNodeWithText("12.123456789012345678").assertDoesNotExist()
        compose.onNodeWithText("0.000000123456789123").assertDoesNotExist()
        compose.onNodeWithTag("order.new").assertDoesNotExist()
    }

    @Test fun liveTickUpdatesTheLastPriceKpiAndTheDotFollowsOnlyTheStreamState() {
        val screen = mutableStateOf(populated().copy(liveStatus = LiveConnectionStatus.SUBSCRIBED, stream = MarketStreamState.LIVE,
            tick = tick("13.111111111111111111")))
        val labels = mutableMapOf<MarketStreamState, String>()
        compose.setContent {
            MarketStreamState.entries.forEach { labels[it] = stringResource(it.labelRes()) }
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> error("Connection presentation cannot request REST") }, catalog, context = context)
                } }
            }
        }
        compose.onNodeWithTag("marketContext.metric.last").performScrollTo()
            .assertTextContains("13.111111111111111111", substring = true)
        // The connection status alone never moves the dot: it follows the derived stream state.
        listOf(LiveConnectionStatus.SUBSCRIBED, LiveConnectionStatus.RECONNECTING,
            LiveConnectionStatus.FAILED, LiveConnectionStatus.STOPPED).forEach { status ->
            compose.runOnIdle { screen.value = screen.value.copy(liveStatus = status) }
            assertStream(MarketStreamState.LIVE, labels)
            compose.onNodeWithTag("market.connection").assertDoesNotExist()
            compose.onNodeWithTag("market.chart").assertExists()
        }
    }

    @Test fun streamDotColourAndLabelForEveryState() {
        val screen = mutableStateOf(populated())
        val labels = mutableMapOf<MarketStreamState, String>()
        compose.setContent {
            MarketStreamState.entries.forEach { labels[it] = stringResource(it.labelRes()) }
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> }, catalog, context = context)
                } }
            }
        }
        compose.runOnIdle { assertEquals(MarketStreamState.entries.size, labels.values.toSet().size) }
        // Not started is grey Offline.
        assertStream(MarketStreamState.DISCONNECTED, labels)
        listOf(MarketStreamState.LIVE, MarketStreamState.STALE, MarketStreamState.RECONNECTING,
            MarketStreamState.DISCONNECTED, MarketStreamState.LIVE).forEach { stream ->
            compose.runOnIdle { screen.value = screen.value.copy(stream = stream) }
            assertStream(stream, labels)
        }
        // Like iOS isReady before, zero candles do not hide the dot; it is the stream that decides.
        compose.runOnIdle { screen.value = screen.value.copy(candles = emptyList()) }
        assertStream(MarketStreamState.LIVE, labels)
    }

    @Test fun statusRowKeepsLoadingAndSnapshotErrorAheadOfTheStreamDot() {
        val screen = mutableStateOf(populated().copy(isLoading = true, stream = MarketStreamState.LIVE))
        var loading = ""
        val labels = mutableMapOf<MarketStreamState, String>()
        compose.setContent {
            loading = stringResource(R.string.loading)
            MarketStreamState.entries.forEach { labels[it] = stringResource(it.labelRes()) }
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> }, catalog, context = context)
                } }
            }
        }
        compose.onNodeWithTag("market.loading").performScrollTo().assertTextEquals(loading)
        compose.onNodeWithTag("market.stream").assertDoesNotExist()
        compose.onNodeWithTag("error.action").assertDoesNotExist()

        // iOS MarketStatusRow: a snapshot error takes the row even while the stream is live.
        compose.runOnIdle { screen.value = screen.value.copy(isLoading = false, error = UiError.NETWORK) }
        compose.onNodeWithTag("error.action").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.loading").assertDoesNotExist()
        compose.onNodeWithTag("market.stream").assertDoesNotExist()

        // No successful snapshot is needed: without loading or error the row shows the stream.
        compose.runOnIdle { screen.value = screen.value.copy(error = null) }
        assertStream(MarketStreamState.LIVE, labels)
        compose.onNodeWithTag("market.loading").assertDoesNotExist()
        compose.onNodeWithTag("error.action").assertDoesNotExist()
    }

    private fun MarketStreamState.labelRes(): Int = when (this) {
        MarketStreamState.LIVE -> R.string.market_status_live
        MarketStreamState.STALE -> R.string.market_status_stale
        MarketStreamState.RECONNECTING -> R.string.market_status_reconnecting
        MarketStreamState.DISCONNECTED -> R.string.market_status_offline
    }

    /** Expected sRGB values, written out here rather than read from the production palette. */
    private fun expectedArgb(stream: MarketStreamState): Int = when (stream) {
        MarketStreamState.LIVE -> 0xFF16A34A.toInt()
        MarketStreamState.STALE, MarketStreamState.RECONNECTING -> 0xFFFF9500.toInt()
        MarketStreamState.DISCONNECTED -> 0xFF8E8E93.toInt()
    }

    private fun assertStream(stream: MarketStreamState, labels: Map<MarketStreamState, String>) {
        compose.onNodeWithTag("market.stream").performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, labels.getValue(stream)))
        val pixels = compose.onNodeWithTag("market.stream.dot", useUnmergedTree = true).captureToImage().toPixelMap()
        assertEquals("dot colour for $stream", Integer.toHexString(expectedArgb(stream)),
            Integer.toHexString(pixels[pixels.width / 2, pixels.height / 2].toArgb()))
        compose.onNodeWithTag("market.live").assertDoesNotExist()
    }

    @Test fun anExchangeSwitchNeverInheritsTheOldSubscriptionsDot() {
        // The socket still feeds ETH-USD on kraken while the coinbase catalog loads, is empty, or failed.
        val screen = mutableStateOf(populated().copy(stream = MarketStreamState.LIVE, tick = tick("13.1")))
        val selection = mutableStateOf(catalog)
        val labels = mutableMapOf<MarketStreamState, String>()
        compose.setContent {
            MarketStreamState.entries.forEach { labels[it] = stringResource(it.labelRes()) }
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> }, selection.value, context = context)
                } }
            }
        }
        assertStream(MarketStreamState.LIVE, labels)
        listOf(
            MarketCatalogState(exchanges = listOf("kraken", "coinbase"), exchange = "coinbase", instrument = "", isLoading = true),
            MarketCatalogState(exchanges = listOf("kraken", "coinbase"), exchange = "coinbase", instrument = ""),
            MarketCatalogState(exchanges = listOf("kraken", "coinbase"), exchange = "coinbase", instrument = "", error = UiError.NETWORK),
            catalog.copy(instrument = "BTC-USD"),
        ).forEach { other ->
            compose.runOnIdle { selection.value = other }
            assertStream(MarketStreamState.DISCONNECTED, labels)
            compose.onNodeWithTag("market.delayed").assertDoesNotExist()
            // A live frame for the old market keeps arriving; the dot still belongs to the screen's selection.
            compose.runOnIdle { screen.value = screen.value.copy(tick = tick("13.2")) }
            assertStream(MarketStreamState.DISCONNECTED, labels)
        }
        compose.runOnIdle { selection.value = catalog }
        assertStream(MarketStreamState.LIVE, labels)
    }

    @Test fun successiveTicksConvergeOnTheLatestPriceThroughTheThrottle() {
        val screen = mutableStateOf(populated().copy(tick = tick("13.1")))
        show({ screen.value })
        compose.onNodeWithTag("marketContext.metric.last").performScrollTo().assertTextContains("13.1", substring = true)
        compose.runOnIdle { screen.value = screen.value.copy(tick = tick("13.2")) }
        compose.runOnIdle { screen.value = screen.value.copy(tick = tick("13.3")) }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("marketContext.metric.last") and hasText("13.3", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun failedRefreshRetainsTheChartAndExplicitRetryUsesSelectedTupleOnce() {
        val screen = mutableStateOf(populated().copy(error = UiError.NETWORK, liveStatus = LiveConnectionStatus.FAILED))
        val requests = mutableListOf<Triple<String, String, String>>()
        show({ screen.value }, { exchange, instrument, timeframe ->
            requests += Triple(exchange, instrument, timeframe)
            screen.value = screen.value.copy(error = null, isLoading = true)
        })
        compose.onNodeWithTag("market.chart").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<Triple<String, String, String>>(), requests) }
        compose.onNodeWithTag("error.action").performScrollTo().performClick()
        compose.onNodeWithTag("error.action").assertDoesNotExist()
        compose.onNodeWithTag("market.loading").assertExists()
        compose.onNodeWithTag("market.chart").assertExists()
        compose.runOnIdle { assertEquals(listOf(Triple("kraken", "ETH-USD", "5m")), requests) }
    }
}
