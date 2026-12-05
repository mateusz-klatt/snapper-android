package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import ch.snapper.android.MarketState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.*
import ch.snapper.android.features.live.LiveConnectionStatus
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

class MarketLiveRecordsUiTest {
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

    private fun populated() = MarketState("kraken", "ETH-USD", "5m", listOf(candle), loaded = true)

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

    @Test fun liveTickUpdatesTheLastPriceKpiAndConnectionTransitionsKeepTheIosLiveDot() {
        val screen = mutableStateOf(populated().copy(liveStatus = LiveConnectionStatus.SUBSCRIBED, tick = tick("13.111111111111111111")))
        var live = ""
        compose.setContent {
            live = stringResource(R.string.market_status_live)
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> error("Connection presentation cannot request REST") }, catalog, context = context)
                } }
            }
        }
        compose.onNodeWithTag("marketContext.metric.last").performScrollTo()
            .assertTextContains("13.111111111111111111", substring = true)
        listOf(LiveConnectionStatus.SUBSCRIBED, LiveConnectionStatus.RECONNECTING,
            LiveConnectionStatus.FAILED, LiveConnectionStatus.STOPPED).forEach { status ->
            compose.runOnIdle { screen.value = screen.value.copy(liveStatus = status) }
            compose.onNodeWithTag("market.live").performScrollTo().assertTextEquals(live)
            compose.onNodeWithTag("market.connection").assertDoesNotExist()
            compose.onNodeWithTag("market.chart").assertExists()
        }
    }

    @Test fun statusRowMirrorsIosLoadingErrorAndLiveStates() {
        val screen = mutableStateOf(populated().copy(isLoading = true))
        var loading = ""
        compose.setContent {
            loading = stringResource(R.string.loading)
            CompositionLocalProvider(LocalNumberLocale provides Locale.ROOT) {
                MaterialTheme { LazyColumn(Modifier.testTag("market.records")) {
                    marketScreen(screen.value, { _, _, _ -> }, catalog, context = context)
                } }
            }
        }
        compose.onNodeWithTag("market.loading").performScrollTo().assertTextEquals(loading)
        compose.onNodeWithTag("market.live").assertDoesNotExist()
        compose.onNodeWithTag("error.action").assertDoesNotExist()

        compose.runOnIdle { screen.value = screen.value.copy(isLoading = false, error = UiError.NETWORK) }
        compose.onNodeWithTag("error.action").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.loading").assertDoesNotExist()
        compose.onNodeWithTag("market.live").assertDoesNotExist()

        // An untouched selection (no successful snapshot yet) is not ready.
        compose.runOnIdle { screen.value = screen.value.copy(error = null, loaded = false) }
        compose.onNodeWithTag("market.live").assertDoesNotExist()

        compose.runOnIdle { screen.value = screen.value.copy(loaded = true) }
        compose.onNodeWithTag("market.live").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("market.loading").assertDoesNotExist()
        compose.onNodeWithTag("error.action").assertDoesNotExist()

        // Like iOS isReady, a successful snapshot with zero candles is still Live.
        compose.runOnIdle { screen.value = screen.value.copy(candles = emptyList()) }
        compose.onNodeWithTag("market.live").performScrollTo().assertIsDisplayed()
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
