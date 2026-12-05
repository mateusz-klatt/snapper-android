package ch.snapper.android.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.desks.DeskActions
import ch.snapper.android.features.notifications.NotificationDefaultsActions
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NavigationShellTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val allTabs = listOf("read:positions", "read:orders", "read:notifications", "read:account_state", "read:signals", "read:market_data")
    private fun user(permissions: List<String>) = UserDto("u", "viewer", "u", effectivePermissions = permissions)
    private fun actions() = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })
    private fun show(permissions: List<String>, actions: AppActions = actions()) =
        compose.setContent { SnapperTheme { SnapperApp(AppUiState(user = user(permissions), isRestoring = false), actions) } }

    @Test fun sevenTabsCollapseTheTrailingThreeIntoMore() {
        show(allTabs)
        listOf("home", "positions", "orders", "alerts", "more").forEach { compose.onNodeWithTag("nav.$it").assertExists() }
        listOf("accounts", "signals", "settings").forEach { compose.onNodeWithTag("nav.$it").assertDoesNotExist() }
        compose.tapNav("nav.more")
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.nav_more))
        listOf("accounts", "signals", "settings").forEach { compose.onNodeWithTag("more.$it").assertExists() }
        compose.onNodeWithTag("more.settings").performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.settings))
        compose.onNodeWithTag("nav.more").assertIsSelected()
        compose.onNodeWithTag("nav.back").performClick()
        compose.onNodeWithTag("more.settings").assertExists()
    }

    @Test fun fiveOrFewerTabsAreAllShownDirectly() {
        show(listOf("read:positions", "read:orders", "read:notifications"))
        listOf("home", "positions", "orders", "alerts", "settings").forEach { compose.onNodeWithTag("nav.$it").assertExists() }
        compose.onNodeWithTag("nav.more").assertDoesNotExist()
    }

    @Test fun pushedScreenPopsWithBackArrowAndSystemBack() {
        var catalogReads = 0
        show(listOf("read:market_data"), actions().copy(loadCatalog = { catalogReads++ }))
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.openHomeEntry("market")
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.market))
        compose.onNodeWithTag("nav.back").performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.home))
        compose.openHomeEntry("market")
        compose.onNodeWithTag("nav.back").assertExists()
        Espresso.pressBack()
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.onNodeWithTag("home.entry.market").assertExists()
        compose.runOnIdle { assertEquals(2, catalogReads) }
    }

    @Test fun reselectingTheCurrentTabPopsToRootWhileOtherTabsKeepTheirStacks() {
        show(emptyList())
        compose.openTab("settings")
        compose.onNodeWithTag("settings.desks").performScrollTo().performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.desk_nav_title))
        compose.tapNav("nav.home")
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.tapNav("nav.settings")
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.desk_nav_title))
        compose.tapNav("nav.settings")
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.settings))
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
    }

    @Test fun positionsSegmentSwitchesBetweenCurrentAndTimeline() {
        show(listOf("read:positions"))
        compose.openTab("positions")
        compose.onNodeWithTag("positions.segment.current").assertIsSelected()
        compose.onNodeWithTag("pnl.noWallet").assertDoesNotExist()
        compose.tapNav("positions.segment.timeline")
        compose.onNodeWithTag("positions.segment.timeline").assertIsSelected()
        compose.onNodeWithTag("pnl.noWallet").assertExists()
        compose.onNodeWithTag("dashboard.refresh").assertDoesNotExist()
        compose.tapNav("positions.segment.current")
        compose.onNodeWithTag("pnl.noWallet").assertDoesNotExist()
        compose.onNodeWithTag("dashboard.refresh").assertExists()
    }

    @Test fun settingsOpensDesksAndNotificationPreferences() {
        var deskReloads = 0
        var defaultsRefreshes = 0
        show(emptyList(), actions().copy(
            desks = DeskActions({ deskReloads++ }, {}, {}, {}),
            notificationDefaults = NotificationDefaultsActions({ defaultsRefreshes++ }, { _, _ -> }, { _, _ -> }, {}),
        ))
        compose.openTab("settings")
        compose.onNodeWithTag("settings.notificationPreferences").performScrollTo().performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.notification_defaults_title))
        compose.runOnIdle { assertEquals(1, defaultsRefreshes) }
        compose.onNodeWithTag("nav.back").performClick()
        val before = compose.runOnIdle { deskReloads }
        compose.onNodeWithTag("settings.desks").performScrollTo().performClick()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.desk_nav_title))
        compose.runOnIdle { assertEquals(before + 1, deskReloads) }
    }

    @Test fun stacksAndSegmentSurviveRecreation() {
        val restoration = StateRestorationTester(compose)
        val state = mutableStateOf(AppUiState(user = user(allTabs), isRestoring = false))
        restoration.setContent { SnapperTheme { SnapperApp(state.value, actions()) } }
        compose.openTab("settings")
        compose.onNodeWithTag("settings.desks").performScrollTo().performClick()
        compose.openTab("positions")
        compose.tapNav("positions.segment.timeline")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("nav.positions").assertIsSelected()
        compose.onNodeWithTag("positions.segment.timeline").assertIsSelected()
        compose.tapNav("nav.more")
        compose.onNodeWithTag("nav.positions").assertIsNotSelected()
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.desk_nav_title))
    }
}
