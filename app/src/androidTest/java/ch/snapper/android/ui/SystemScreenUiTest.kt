package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.*
import ch.snapper.android.features.system.*
import java.math.BigDecimal
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The five iOS-parity detail screens: Health, Backtests, Strategies, Users and AI Delegates. */
class SystemScreenUiTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private fun text(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private val health = SystemHealthCheckDataDto("health", "degraded", "fixture-version", SystemConnectionStatsDto(11, 12, 13, 14, 15),
        SystemHealthTopicsDto(16), SystemGapDetectionStatsDto(SystemGapStatsDto(21, 22, 23, 24, 25), mapOf("fixture" to SystemGapStatsDto())))
    private val backtest = SystemBacktestRunDataDto(publicId = "backtest-fixture", walletPublicId = "wallet", strategyName = "Backtest fixture",
        instrumentPublicId = "instrument-fallback", exchange = "source-venue", timeframe = "1h", startDate = "2026-10-01", endDate = "2026-10-02",
        initialCash = BigDecimal("123.123456789"), status = "failed", targetExecutionExchange = "target-venue", error = "Fixture execution error")
    private val strategies = listOf(
        SystemStrategyProcessDto("s1", "strategy_zeta_eth", false, false, "live"),
        SystemStrategyProcessDto("s2", "strategy_alpha_btc", true, true, "paper", "ExampleClass", "owner", "Fixture coordinator", true),
    )
    private val users = listOf(
        SystemUserProfileDto("u3", "zed", role = "viewer", isActive = false, createdAt = "2026-10-03T12:00:00Z"),
        SystemUserProfileDto("u1", "amy", "amy@example.invalid", "admin", true, "2026-10-01T12:00:00Z"),
        SystemUserProfileDto("u2", "mia", role = "operator", createdAt = "2026-10-02T12:00:00Z"),
    )
    private val delegates = listOf(
        SystemDelegateReadDto("d2", "revoked-agent", "Revoked fixture", "u1", "2026-10-02T12:00:00Z", false, SystemDelegateCapsBodyDto()),
        SystemDelegateReadDto("d1", "fixture-agent", "Fixture delegate", "u1", "2026-10-01T12:00:00Z", true,
            SystemDelegateCapsBodyDto(maxOpenOrders = 7, maxDailyNotionalUsd = BigDecimal("987.123456789"))),
    )

    private fun populated(permissions: Set<String> = SystemFeed.entries.flatMap { it.surface.anyOf }.toSet()) = SystemState(
        permissions = permissions,
        status = SystemFeedState(SystemSystemStatusDataDto("status", SystemProcessStatusDto("trader-ready"), emptyMap(), emptyList())),
        health = SystemFeedState(health),
        strategies = SystemFeedState(strategies),
        backtests = SystemFeedState(listOf(backtest)),
        users = SystemFeedState(users),
        delegates = SystemFeedState(delegates),
    )

    private fun render(locale: Locale = Locale.US, zone: ZoneId = ZoneOffset.UTC, screen: LazyListScope.() -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalNumberLocale provides locale, LocalDisplayTimeZone provides zone) {
            LazyColumn(Modifier.testTag("system-list")) { screen() }
        }
    }

    private fun top(tag: String): Float = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
    private fun bottom(tag: String): Float = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
    private fun inRow(tag: String, value: String) = compose.onNode(hasText(value) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)

    @Test fun healthShowsTheSeverityHeaderThenConnectionsThenGapDetectionAndNoTraderStatus() {
        val state = mutableStateOf(populated())
        render { healthScreen(state.value, SystemActions {}) }
        inRow("health.severity", text(R.string.backtests_status_unknown)).assertExists()
        compose.onNodeWithTag("health.severity.dot", useUnmergedTree = true).assertExists()
        inRow("health.summary", "fixture-version").assertExists()
        assertTrue(bottom("health.summary") <= top("health.connections"))
        assertTrue(bottom("health.connections") <= top("health.gaps"))
        compose.onNodeWithTag("health.connections.header", useUnmergedTree = true).assertTextEquals(text(R.string.health_section_connections))
        compose.onNodeWithTag("health.gaps.header", useUnmergedTree = true).assertTextEquals(text(R.string.health_section_gap_detection))
        inRow("health.connections", "16").assertExists()
        inRow("health.gaps", "25").assertExists()
        compose.onNodeWithText("trader-ready").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.system_trader)).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(health = SystemFeedState(health.copy(status = "HEALTHY"))) }
        inRow("health.severity", text(R.string.system_status_healthy)).assertExists()
    }

    @Test fun healthNeedsSystemStatusAndKeepsMissingCountersVisible() {
        val state = mutableStateOf(populated(setOf("read:system_status")).copy(health = SystemFeedState(
            SystemHealthCheckDataDto("h", "ok", "empty-counters", SystemConnectionStatsDto(), SystemHealthTopicsDto(0), SystemGapDetectionStatsDto(SystemGapStatsDto())))))
        render { healthScreen(state.value, SystemActions {}) }
        compose.onAllNodesWithText("—").assertCountEquals(10)
        compose.runOnIdle { state.value = state.value.copy(permissions = setOf("read:strategies", "read:users")) }
        compose.onNodeWithTag("health.summary").assertDoesNotExist()
        compose.onNodeWithTag("system.health.empty").assertDoesNotExist()
        compose.onNodeWithTag("system.health.refresh").assertDoesNotExist()
    }

    @Test fun healthLoadsThenFailsWithRetryThenShowsTheEmptyView() {
        val requests = mutableListOf<SystemFeed>()
        val state = mutableStateOf(SystemState(permissions = setOf("read:system_status"), health = SystemFeedState(isLoading = true)))
        render { healthScreen(state.value, SystemActions { requests.add(it) }) }
        compose.onNodeWithTag("system.health.loading").assertExists()
        compose.onNodeWithTag("system.health.refresh").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(health = SystemFeedState(error = UiError.NETWORK)) }
        inRow("system.health.error", text(R.string.system_load_failed_title)).assertExists()
        compose.onNodeWithTag("error.action").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(SystemFeed.HEALTH), requests) }
        compose.runOnIdle { state.value = state.value.copy(health = SystemFeedState()) }
        inRow("system.health.empty", text(R.string.health_empty_title)).assertExists()
        compose.onNodeWithTag("system.health.refresh").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(SystemFeed.HEALTH, SystemFeed.HEALTH), requests) }
    }

    @Test fun backtestRowShowsTheIosContentWithAStatusCapsule() {
        render { backtestsScreen(populated(), SystemActions {}) }
        val row = "system.backtests.row.backtest-fixture"
        listOf("Backtest fixture", text(R.string.backtests_status_failed), "instrument-fallback", "source-venue", "→ target-venue", "1h",
            BacktestPresentation.initialCash(BigDecimal("123.123456789"), Locale.US), "backtest-fix", "Fixture execution error",
        ).forEach { inRow(row, it).assertExists() }
        assertTrue(top("system.backtests.list") < top("system.backtests.refresh"))
    }

    @Test fun backtestsNeedReadBacktestsAndKeepRowsAfterAFailedRefresh() {
        val state = mutableStateOf(populated(setOf("read:backtests")).copy(backtests = SystemFeedState(listOf(backtest), error = UiError.NETWORK)))
        render { backtestsScreen(state.value, SystemActions {}) }
        compose.onNodeWithText("Backtest fixture").assertExists()
        compose.onNodeWithTag("system.backtests.error").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(backtests = SystemFeedState(emptyList())) }
        inRow("system.backtests.empty", text(R.string.backtests_empty_title)).assertExists()
        compose.runOnIdle { state.value = state.value.copy(permissions = setOf("read:system_status"), backtests = SystemFeedState(listOf(backtest))) }
        compose.onNodeWithText("Backtest fixture").assertDoesNotExist()
        compose.onNodeWithTag("system.backtests.empty").assertDoesNotExist()
    }

    @Test fun pendingBacktestCancellationIsNeitherCancelledNorUnknown() {
        val state = SystemState(permissions = SystemFeed.BACKTESTS.surface.anyOf,
            backtests = SystemFeedState(listOf(backtest.copy(status = "cancel_requested", error = null))))
        render { backtestsScreen(state, SystemActions {}) }
        compose.onNodeWithText(text(R.string.backtests_status_cancel_requested)).assertExists()
        compose.onNodeWithText(text(R.string.backtests_status_cancelled)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.backtests_status_unknown)).assertDoesNotExist()
    }

    @Test fun backtestCountryFormattingKeepsUtcDatesAndUsdWhileStatusUsesInterfaceLanguage() {
        val locale = mutableStateOf(Locale.US)
        val zone = mutableStateOf<ZoneId>(ZoneId.of("Pacific/Kiritimati"))
        val row = backtest.copy(status = "COMPLETED", startDate = "2026-10-02T00:30:00+02:00", endDate = "2026-10-02T23:30:00-02:00",
            initialCash = BigDecimal("1234.125"), error = null)
        val state = mutableStateOf(SystemState(permissions = setOf("read:backtests"), backtests = SystemFeedState(listOf(row))))
        compose.setContent {
            CompositionLocalProvider(LocalNumberLocale provides locale.value, LocalDisplayTimeZone provides zone.value) {
                LazyColumn { backtestsScreen(state.value, SystemActions {}) }
            }
        }
        compose.onNodeWithText("Completed").assertExists()
        compose.onNodeWithText("Oct 1, 2026 – Oct 3, 2026").assertExists()
        compose.onNodeWithText("$1,234.12").assertExists()
        compose.runOnIdle { locale.value = Locale.GERMANY; zone.value = ZoneId.of("America/Los_Angeles") }
        compose.onNodeWithText("Completed").assertExists()
        compose.onNodeWithText("01.10.2026 – 03.10.2026").assertExists()
        compose.onNodeWithText(BacktestPresentation.initialCash(row.initialCash, Locale.GERMANY)).assertExists()
        compose.runOnIdle { state.value = state.value.copy(backtests = SystemFeedState(listOf(row.copy(status = "future-status", startDate = "invalid", endDate = "unknown")))) }
        compose.onNodeWithText("Unknown").assertExists()
        compose.onNodeWithText("invalid – unknown").assertExists()
    }

    @Test fun strategiesAreNameSortedWithDisplayNamesRunningAndAutostartCapsules() {
        render { strategiesScreen(populated(), SystemActions {}) }
        assertTrue(top("system.strategies.row.s2") < top("system.strategies.row.s1"))
        inRow("system.strategies.row.s2", "ALPHA BTC").assertExists()
        inRow("system.strategies.row.s2", text(R.string.system_running)).assertExists()
        inRow("system.strategies.row.s2", text(R.string.system_autostart)).assertExists()
        inRow("system.strategies.row.s2", text(R.string.paper)).assertExists()
        inRow("system.strategies.row.s1", "ZETA ETH").assertExists()
        inRow("system.strategies.row.s1", text(R.string.strategies_status_stopped)).assertExists()
        inRow("system.strategies.row.s1", text(R.string.system_autostart)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.system_status_not_running)).assertDoesNotExist()
        compose.onNodeWithText("Fixture coordinator").assertDoesNotExist()
    }

    @Test fun strategiesNeedReadStrategiesAndShowTheEmptyView() {
        val state = mutableStateOf(populated(setOf("read:strategies")).copy(strategies = SystemFeedState(emptyList())))
        render { strategiesScreen(state.value, SystemActions {}) }
        inRow("system.strategies.empty", text(R.string.strategies_empty_title)).assertExists()
        inRow("system.strategies.empty", text(R.string.strategies_empty_message)).assertExists()
        compose.runOnIdle { state.value = state.value.copy(permissions = setOf("read:backtests"), strategies = SystemFeedState(strategies)) }
        compose.onNodeWithText("ALPHA BTC").assertDoesNotExist()
        compose.onNodeWithTag("system.strategies.empty").assertDoesNotExist()
    }

    @Test fun usersAreUsernameSortedWithRoleAndStatusCapsulesAndCreatedDate() {
        render { usersScreen(populated(), SystemActions {}) }
        assertTrue(top("system.users.row.u1") < top("system.users.row.u2"))
        assertTrue(top("system.users.row.u2") < top("system.users.row.u3"))
        val amy = "system.users.row.u1"
        listOf("amy", "amy@example.invalid", text(R.string.settings_role_admin), text(R.string.system_active), "Oct 1, 2026")
            .forEach { inRow(amy, it).assertExists() }
        inRow("system.users.row.u3", text(R.string.system_inactive)).assertExists()
        inRow("system.users.row.u2", text(R.string.settings_role_operator)).assertExists()
        inRow("system.users.row.u2", text(R.string.system_active)).assertDoesNotExist()
        inRow("system.users.row.u2", text(R.string.system_inactive)).assertExists()
    }

    @Test fun usersAcceptTheLegacyManageGrantAndDisappearWhenRevoked() {
        val state = mutableStateOf(populated(setOf("manage:users")))
        render { usersScreen(state.value, SystemActions {}) }
        compose.onNodeWithText("amy").assertExists()
        compose.runOnIdle { state.value = state.value.copy(permissions = setOf("read:ai_integration")) }
        compose.onNodeWithText("amy").assertDoesNotExist()
        compose.onNodeWithTag("system.users.list").assertDoesNotExist()
    }

    @Test fun delegatesAreLabelSortedWithStatusCapsuleCapsAndCreatedDate() {
        render { delegatesScreen(populated(), SystemActions {}) }
        assertTrue(top("system.delegates.row.d1") < top("system.delegates.row.d2"))
        val active = "system.delegates.row.d1"
        listOf("Fixture delegate", text(R.string.system_active), "fixture-agent", "7", "$987", "Oct 1, 2026")
            .forEach { inRow(active, it).assertExists() }
        inRow("system.delegates.row.d2", text(R.string.system_revoked)).assertExists()
        compose.onAllNodes(hasText(text(R.string.system_default)) and hasAnyAncestor(hasTestTag("system.delegates.row.d2")), useUnmergedTree = true)
            .assertCountEquals(2)
    }

    @Test fun delegatesNeedReadAiIntegrationAndRetryOnlyTheirFeed() {
        val requests = mutableListOf<SystemFeed>()
        val state = mutableStateOf(populated(setOf("read:ai_integration")).copy(delegates = SystemFeedState(error = UiError.SERVICE)))
        render { delegatesScreen(state.value, SystemActions { requests.add(it) }) }
        compose.onNodeWithTag("error.action").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(SystemFeed.DELEGATES), requests) }
        compose.runOnIdle { state.value = state.value.copy(permissions = setOf("read:users")) }
        compose.onNodeWithTag("system.delegates.error").assertDoesNotExist()
        compose.onNodeWithTag("error.action").assertDoesNotExist()
    }
}
