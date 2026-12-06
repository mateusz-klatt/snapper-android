package ch.snapper.android.ui

import android.content.res.Configuration
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.push.PushActions
import ch.snapper.android.features.push.PushState
import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AlertRecordsUiTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val reader = UserDto("viewer", "viewer", "viewer", effectivePermissions = listOf("read:notifications"))
    private var refreshes = 0
    private var dismissed = 0

    private fun state(alerts: List<AlertDto> = emptyList(), loading: Boolean = false, error: UiError? = null, user: UserDto = reader) =
        AppUiState(user = user, isRestoring = false, isLoading = loading, error = error,
            snapshot = DashboardSnapshot(user, emptyList(), emptyList(), emptyList(), alerts))

    private fun alert(id: String, critical: Boolean = false) = AlertDto(
        id, "2026-10-16T10:00:00Z", "risk", "high", critical,
        "Alert $id", "Body $id", "thread-$id", "alerts.$id",
    )

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let {
        Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)
    }
    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    private fun title(id: Int) = compose.onNodeWithTag("nav.title").assertTextEquals(text(id))

    private fun list(screen: MutableState<AppUiState>, opened: MutableList<String> = mutableListOf()) = compose.setContent {
        MaterialTheme {
            LazyColumn(Modifier.testTag("alerts")) { alertsScreen(screen.value, { opened += it.publicId }, { refreshes++ }) }
        }
    }

    private fun app(screen: MutableState<AppUiState>) {
        val actions = AppActions({ _, _ -> }, { refreshes++ }, {}, {}, {}, {}, {}, { _, _, _ -> },
            push = PushActions(dismissAlert = {
                dismissed++
                screen.value = screen.value.copy(push = PushState())
            }))
        compose.setContent { SnapperTheme { SnapperApp(screen.value, actions) } }
        compose.openTab("alerts")
        title(R.string.alerts_nav_title)
    }

    @Test fun rowShowsBadgeTitleThreeLineBodyAndRelativeTimeInIosOrder() {
        val minutesAgo = Instant.now().minusSeconds(330).toString()
        val longBody = List(40) { "Body line $it of a long alert" }.joinToString(" ")
        val record = alert("a").copy(timestamp = minutesAgo, body = longBody)
        var locale = Locale.ROOT
        compose.setContent {
            locale = LocalConfiguration.current.locales[0]
            MaterialTheme { LazyColumn(Modifier.testTag("alerts")) { alertsScreen(state(listOf(record))) } }
        }
        val expected = RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), null, RelativeDateTimeFormatter.Style.SHORT,
            DisplayContext.CAPITALIZATION_NONE).format(5.0, RelativeDateTimeFormatter.Direction.LAST, RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        compose.onNodeWithTag("alert.row.a.title", useUnmergedTree = true).assertTextEquals("Alert a")
        compose.onNodeWithTag("alert.row.a.time", useUnmergedTree = true).assertTextEquals(expected)
        val badge = bounds("alert.row.a.badge")
        val titleBox = bounds("alert.row.a.title")
        val body = bounds("alert.row.a.body")
        val time = bounds("alert.row.a.time")
        assertTrue(badge.right <= titleBox.left)
        assertTrue(badge.top >= titleBox.top)
        assertEquals(10.dp.value * context.resources.displayMetrics.density, badge.width, 1f)
        assertTrue(titleBox.bottom <= body.top && body.bottom <= time.top)
        assertEquals(titleBox.left, body.left, 0.5f)
        assertEquals(titleBox.left, time.left, 0.5f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("alert.row.a.body", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(3, layouts.single().lineCount)
        assertTrue(layouts.single().hasVisualOverflow)
        compose.onNodeWithText(text(R.string.alerts_detail_thread)).assertDoesNotExist()
        compose.onNodeWithText("thread-a").assertDoesNotExist()
    }

    @Test fun onlySafetyCriticalRowsCarryALeadingRedBar() {
        list(mutableStateOf(state(listOf(alert("a", critical = true), alert("b")))))
        val row = bounds("alert.row.a")
        val bar = bounds("alert.row.a.critical")
        val density = context.resources.displayMetrics.density
        assertEquals(row.left, bar.left, 0.5f)
        assertEquals(3 * density, bar.width, 1f)
        assertEquals(row.top + 4 * density, bar.top, 1f)
        assertEquals(row.bottom - 4 * density, bar.bottom, 1f)
        assertTrue(bar.right <= bounds("alert.row.a.badge").left)
        compose.onNodeWithTag("alert.row.b.critical", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.safety_critical)).assertDoesNotExist()
    }

    @Test fun listShowsIosLoadingErrorAndEmptyStatesWithoutFootnote() {
        val screen = mutableStateOf(state(loading = true))
        list(screen)
        compose.onNodeWithTag("alerts.loading").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.alerts_loading)).assertIsDisplayed()
        compose.onNodeWithTag("alerts.empty").assertDoesNotExist()
        compose.runOnIdle { screen.value = state(error = UiError.NETWORK) }
        compose.onNodeWithText(text(R.string.alerts_error_loadfailed)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.error_network)).assertIsDisplayed()
        tap("error.action")
        compose.runOnIdle { assertEquals(1, refreshes); screen.value = state() }
        compose.onNodeWithTag("alerts.empty").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.alerts_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.alerts_empty_message)).assertIsDisplayed()
        compose.runOnIdle { screen.value = state(listOf(alert("arrived")), error = UiError.NETWORK) }
        compose.onNodeWithTag("alerts.empty").assertDoesNotExist()
        compose.onNodeWithTag("alert.row.arrived").assertIsDisplayed()
        compose.onNodeWithTag("error.action").assertExists()
        compose.onNodeWithText(text(R.string.snapshot_limit)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.empty)).assertDoesNotExist()
    }

    @Test fun tappingARowPushesItsDetailAndBackPopsIt() {
        val screen = mutableStateOf(state(listOf(alert("a", critical = true), alert("b"))))
        app(screen)
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.onAllNodes(hasText(text(R.string.alerts_nav_title)) and hasAnyAncestor(hasTestTag("nav.list"))).assertCountEquals(0)
        tap("alert.row.a")
        title(R.string.alerts_detail_navtitle)
        compose.onNodeWithTag("alert.detail.a").assertIsDisplayed()
        compose.onNodeWithTag("alert.row.a").assertDoesNotExist()
        val order = listOf("type", "priority", "safety", "timestamp", "thread", "source").map { bounds("alert.detail.field.$it").top }
        assertEquals(order.sorted(), order)
        compose.onNodeWithTag("alert.detail.field.safety", useUnmergedTree = true).assert(hasAnyDescendant(hasText(text(R.string.common_yes))))
        compose.onNodeWithTag("alert.detail.field.thread", useUnmergedTree = true).assert(hasAnyDescendant(hasText("thread-a")))
        compose.onNodeWithTag("alert.detail.field.source", useUnmergedTree = true).assert(hasAnyDescendant(hasText("alerts.a")))
        compose.onNodeWithTag("nav.back").performSemanticsAction(SemanticsActions.OnClick)
        title(R.string.alerts_nav_title)
        compose.onNodeWithTag("alert.row.a").assertExists()
        tap("alert.row.b")
        compose.onNodeWithTag("alert.detail.b").assertIsDisplayed()
        compose.onNodeWithTag("alert.detail.field.safety", useUnmergedTree = true).assert(hasAnyDescendant(hasText(text(R.string.common_no))))
        Espresso.pressBack()
        title(R.string.alerts_nav_title)
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, refreshes) }
    }

    @Test fun detailReResolvesByIdAndShowsNotFoundWhenTheAlertIsGone() {
        val screen = mutableStateOf(state(listOf(alert("a"), alert("b"))))
        app(screen)
        tap("alert.row.a")
        compose.onNodeWithText("Alert a").assertIsDisplayed()
        compose.runOnIdle { screen.value = state(listOf(alert("a").copy(title = "Renamed a"), alert("b"))) }
        compose.onNodeWithText("Renamed a").assertIsDisplayed()
        compose.runOnIdle { screen.value = state(listOf(alert("b")), loading = true) }
        compose.onNodeWithTag("alerts.loading").assertIsDisplayed()
        compose.runOnIdle { screen.value = state(listOf(alert("b"))) }
        title(R.string.alerts_detail_navtitle)
        compose.onNodeWithTag("alert.detail.missing").assertIsDisplayed()
        compose.onNodeWithText("Alert b").assertDoesNotExist()
        compose.onNodeWithTag("nav.back").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("alert.row.b").assertExists()
    }

    @Test fun detailHasNoActionsAndThePushedFocusKeepsItsCloseGate() {
        val target = alert("pushed")
        val screen = mutableStateOf(state(listOf(alert("a"))))
        app(screen)
        tap("alert.row.a")
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("nav.list"))).assertCountEquals(0)
        compose.onNodeWithTag("alert.focus.close").assertDoesNotExist()
        compose.runOnIdle { screen.value = screen.value.copy(push = PushState(alert = target)) }
        title(R.string.alerts_nav_title)
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.onNodeWithTag("alert.detail.pushed").assertIsDisplayed()
        compose.onNodeWithTag("alert.row.a").assertDoesNotExist()
        compose.onNodeWithTag("alert.focus.close").assertTextEquals(text(R.string.push_close)).performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("alert.row.a").assertExists()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun detailIsPrunedWhenTheAlertsPermissionIsRevoked() {
        val screen = mutableStateOf(state(listOf(alert("a"))))
        app(screen)
        tap("alert.row.a")
        title(R.string.alerts_detail_navtitle)
        compose.runOnIdle { screen.value = state(listOf(alert("a")), user = reader.copy(effectivePermissions = emptyList())) }
        title(R.string.home)
        compose.onNodeWithTag("nav.alerts").assertDoesNotExist()
        compose.onNodeWithTag("alert.detail.a").assertDoesNotExist()
        compose.runOnIdle { screen.value = state(listOf(alert("a"))) }
        title(R.string.home)
        compose.openTab("alerts")
        title(R.string.alerts_nav_title)
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
    }

    @Test fun missingMetadataUsesTypeAsTitleWithoutInventingThreadOrSource() {
        val record = alert("missing").copy(title = "", alertType = "backend_notice", threadKey = null, sourceTopic = null)
        app(mutableStateOf(state(listOf(record))))
        compose.onNodeWithTag("alert.row.missing.title", useUnmergedTree = true).assertTextEquals("backend_notice")
        tap("alert.row.missing")
        compose.onNodeWithTag("alert.detail.field.type", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("alert.detail.field.thread", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("alert.detail.field.source", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.alerts_detail_thread)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.alerts_detail_sourcetopic)).assertDoesNotExist()
    }

    @Test
    fun alertRerendersFromPackagedResourcesWhenOnlyTheAppLanguageChanges() {
        val english = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) })
        val polish = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("pl"))
        })
        val language = mutableStateOf(english)
        val dto = alert("localized").copy(
            titleLocKey = "alerts.title.order_fill_full", bodyLocKey = "alerts.body.order_fill_full_quoted",
            bodyLocArgs = listOf("BUY", "1.25", "BTC", "60 USD", "venue"),
        )
        val screen = state(listOf(dto))
        compose.setContent {
            val resources = language.value
            CompositionLocalProvider(LocalContext provides resources, LocalConfiguration provides resources.resources.configuration) {
                MaterialTheme { LazyColumn(Modifier.testTag("alerts")) { alertsScreen(screen) } }
            }
        }
        val title = "alert.row.localized.title"
        val body = "alert.row.localized.body"
        compose.onNodeWithTag(title, useUnmergedTree = true).assertTextEquals(english.getString(R.string.alert_title_order_fill_full))
        compose.onNodeWithTag(body, useUnmergedTree = true)
            .assertTextEquals(english.getString(R.string.alert_body_order_fill_full_quoted, "BUY", "1.25", "BTC", "60 USD", "venue"))
        compose.runOnIdle { language.value = polish }
        compose.onNodeWithTag(title, useUnmergedTree = true).assertTextEquals(polish.getString(R.string.alert_title_order_fill_full))
        compose.onNodeWithTag(body, useUnmergedTree = true)
            .assertTextEquals(polish.getString(R.string.alert_body_order_fill_full_quoted, "KUPNO", "1.25", "BTC", "60 USD", "venue"))
        compose.onNodeWithText("Body localized").assertDoesNotExist()
    }

    @Test fun backendTitleWinsBeforeLocalizedTypeAndUnknownTypeFallback() {
        val record = mutableStateOf(alert("fallback").copy(
            title = "Backend-provided title", alertType = "critical_system_error", priority = "critical",
        ))
        compose.setContent {
            MaterialTheme {
                LazyColumn(Modifier.testTag("alerts")) {
                    alertsScreen(state(listOf(record.value)))
                    alertDetailScreen(state(listOf(record.value)), "fallback") {}
                }
            }
        }
        val rowTitle = compose.onNodeWithTag("alert.row.fallback.title", useUnmergedTree = true)
        rowTitle.assertTextEquals("Backend-provided title")
        compose.onNodeWithTag("alert.detail.field.priority", useUnmergedTree = true)
            .assert(hasAnyDescendant(hasText(text(R.string.records_alert_priority_critical))))
        compose.onNodeWithTag("alert.detail.field.type", useUnmergedTree = true)
            .assert(hasAnyDescendant(hasText(text(R.string.records_alert_type_critical_system_error))))

        compose.runOnIdle { record.value = record.value.copy(title = " \t ") }
        rowTitle.assertTextEquals(text(R.string.records_alert_type_critical_system_error))

        compose.runOnIdle { record.value = record.value.copy(alertType = "future_backend_notice") }
        rowTitle.assertTextEquals("future_backend_notice")

        compose.runOnIdle { record.value = record.value.copy(title = "Portfolio drift resolved", alertType = "drift") }
        rowTitle.assertTextEquals("Portfolio drift resolved")
        compose.onNodeWithTag("alert.detail.field.type", useUnmergedTree = true)
            .assert(hasAnyDescendant(hasText(text(R.string.records_alert_type_drift))))
    }
}
