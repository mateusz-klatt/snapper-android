package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.AiPendingReviewDto
import ch.snapper.android.data.ConfiguredProcessDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.ProcessCategoryDto
import ch.snapper.android.data.ProcessSummaryDto
import ch.snapper.android.data.ProcessSummaryRowDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.aireviews.AiReviewIdentity
import ch.snapper.android.features.aireviews.AiReviewsActions
import ch.snapper.android.features.aireviews.AiReviewsState
import ch.snapper.android.features.operations.ProcessesActions
import ch.snapper.android.features.operations.ProcessesState
import java.time.Instant
import org.junit.Rule
import org.junit.Test

/**
 * D9 / G-40 on device: Home cards, More rows and routes follow the token's effective permissions together, a revoked
 * screen is pruned from the stack, and mutating buttons need their own permission. Users carry role "admin" throughout,
 * so nothing here can pass by reading the role.
 */
class CapabilityGatesTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val actions = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })
    private val admin = UserDto("root", "admin", "root-id", activeWalletPublicId = "w1", effectivePermissions = emptyList())
    private val gates = linkedMapOf(
        "market" to setOf("read:market_data"),
        "health" to setOf("read:system_status"),
        "backtests" to setOf("read:backtests"),
        "processes" to setOf("read:processes"),
        "ai_reviews" to setOf("read:ai_reviews"),
        "strategies" to setOf("read:strategies"),
        "users" to setOf("read:users", "manage:users"),
        "delegates" to setOf("read:ai_integration"),
    )
    private val everyGate = gates.values.flatten()

    private fun user(permissions: Collection<String>, delegate: String? = null) =
        admin.copy(effectivePermissions = permissions.toList(), delegatePublicId = delegate)

    @Test fun homeCardsAppearAndDisappearWithTheirOwnPermission() {
        val state = mutableStateOf(AppUiState(user = user(emptyList()), isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions) } }
        gates.keys.forEach { compose.onNodeWithTag("home.entry.$it").assertDoesNotExist() }
        gates.forEach { (entry, permissions) ->
            permissions.forEach { permission ->
                compose.runOnIdle { state.value = state.value.copy(user = user(listOf(permission))) }
                compose.onNodeWithTag("home.entry.$entry").assertExists()
                (gates.keys - entry).forEach { compose.onNodeWithTag("home.entry.$it").assertDoesNotExist() }
            }
        }
        compose.runOnIdle { state.value = state.value.copy(user = user(listOf("read:system_status"))) }
        compose.onNodeWithTag("home.entry.processes").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user(listOf("read:signals"), delegate = "d")) }
        compose.onNodeWithTag("home.entry.ai_reviews").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user(listOf("read:signals", "submit:ai_review_decision"), delegate = "d")) }
        compose.onNodeWithTag("home.entry.ai_reviews").assertExists()
    }

    @Test fun revokingAnOpenScreensGatePrunesItBackToHome() {
        val state = mutableStateOf(AppUiState(user = user(everyGate), isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions) } }
        gates.forEach { (entry, permissions) ->
            compose.runOnIdle { state.value = state.value.copy(user = user(everyGate)) }
            compose.openHomeEntry(entry)
            compose.onNodeWithTag("nav.back").assertExists()
            compose.runOnIdle { state.value = state.value.copy(user = user(everyGate - permissions)) }
            compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.home))
            compose.onNodeWithTag("nav.back").assertDoesNotExist()
            compose.onNodeWithTag("home.entry.$entry").assertDoesNotExist()
        }
    }

    @Test fun moreRowsFollowTheTabGatesAndARevokedMoreTabIsPruned() {
        val tabs = listOf("read:positions", "read:orders", "read:notifications", "read:account_state", "read:signals")
        val state = mutableStateOf(AppUiState(user = user(tabs), isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions) } }
        compose.tapNav("nav.more")
        listOf("accounts", "signals", "settings").forEach { compose.onNodeWithTag("more.$it").assertExists() }
        compose.onNodeWithTag("more.signals").performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.signals_title))
        compose.runOnIdle { state.value = state.value.copy(user = user(tabs - "read:signals" + "read:market_data")) }
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.nav_more))
        compose.onNodeWithTag("more.signals").assertDoesNotExist()
        compose.onNodeWithTag("more.accounts").assertExists()
        compose.runOnIdle { state.value = state.value.copy(user = user(tabs - "read:account_state" - "read:signals")) }
        compose.onNodeWithTag("nav.more").assertDoesNotExist()
        compose.onNodeWithTag("nav.accounts").assertDoesNotExist()
    }

    @Test fun newOrderButtonNeedsCreateOrders() {
        val state = mutableStateOf(AppUiState(user = user(listOf("read:orders", "read:market_data")), isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions) } }
        compose.openTab("orders")
        compose.onNodeWithTag("order.new").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user(listOf("read:orders", "read:market_data", "create:orders"))) }
        compose.onNodeWithTag("order.new").assertExists()
    }

    @Test fun aiDecisionButtonsNeedSubmitPermission() {
        val row = AiPendingReviewDto("review", "d", "w1", 1, "pending", "2026-10-16T12:01:00Z", "2026-10-16T12:00:00Z", "BTC-USD")
        fun reviews(permissions: Set<String>) = AiReviewsState(
            identity = AiReviewIdentity(OrderScope("root-id", "root", "w1", permissions), "d"),
            pending = listOf(row), now = Instant.parse("2026-10-16T12:00:00Z"),
        )
        val state = mutableStateOf(reviews(setOf("read:ai_reviews", "read:signals")))
        compose.setContent { SnapperTheme { LazyColumn { aiReviewsScreen(state.value, AiReviewsActions()) } } }
        compose.onNodeWithTag("ai.approve.review").assertDoesNotExist()
        compose.onNodeWithTag("ai.reject.review").assertDoesNotExist()
        compose.runOnIdle { state.value = reviews(setOf("read:ai_reviews", "read:signals", "submit:ai_review_decision")) }
        compose.onNodeWithTag("ai.approve.review").assertExists()
        compose.onNodeWithTag("ai.reject.review").assertExists()
    }

    @Test fun processesListConfiguredRowsUnderReadProcessesAndSummaryOnlyWithSystemStatus() {
        val count = ProcessCategoryDto(1, 1)
        val summary = ProcessSummaryDto(count, count, count, count, listOf(ProcessSummaryRowDto("ingest", true, true, "core", "long_running")))
        val reader = ProcessesState(
            permissions = setOf("read:processes"), summary = summary,
            configured = mapOf("ingest" to ConfiguredProcessDto("ingest", true, true, "core", "instance", false)),
        )
        val state = mutableStateOf(reader)
        compose.setContent { SnapperTheme { LazyColumn(Modifier.testTag("process-list")) { processesScreen(state.value, ProcessesActions({}, { _, _ -> }, {}, {})) } } }
        compose.onNodeWithTag("process.summary").assertDoesNotExist()
        compose.onNodeWithTag("process-list").performScrollToIndex(1)
        compose.onNodeWithText("ingest").assertExists()
        compose.runOnIdle { state.value = reader.copy(permissions = setOf("read:processes", "read:system_status")) }
        compose.onNodeWithTag("process-list").performScrollToIndex(0)
        compose.onNodeWithTag("process.summary").assertExists()
    }

    @Test fun processControlsNeedManageProcesses() {
        val count = ProcessCategoryDto(1, 1)
        val processes = ProcessesState(
            permissions = setOf("read:processes", "read:system_status"),
            summary = ProcessSummaryDto(count, count, count, count, listOf(ProcessSummaryRowDto("feed", true, true, "feed", "long_running"))),
            configured = mapOf("feed" to ConfiguredProcessDto("feed", true, true, "feed", "instance", false)),
        )
        val state = mutableStateOf(processes)
        compose.setContent { SnapperTheme { LazyColumn(Modifier.testTag("process-list")) { processesScreen(state.value, ProcessesActions({}, { _, _ -> }, {}, {})) } } }
        compose.onNodeWithTag("process-list").performScrollToIndex(1)
        compose.onNodeWithTag("process.feed.stop").assertDoesNotExist()
        compose.runOnIdle { state.value = processes.copy(permissions = processes.permissions + "manage:processes") }
        compose.onNodeWithTag("process.feed.stop").assertExists()
    }
}
