package ch.snapper.android.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NavigationShellTest : ComposeUiTest() {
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
        compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(R.string.notification_preferences_nav_title))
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

    private fun showMutable(permissions: List<String>): MutableState<AppUiState> {
        val state = mutableStateOf(AppUiState(user = user(permissions), isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions()) } }
        return state
    }

    private fun title(id: Int) = compose.onNodeWithTag("nav.title").assertTextEquals(context.getString(id))

    @Test fun revokedScreenIsPrunedForGoodAndDoesNotReopenWhenRegranted() {
        val state = showMutable(listOf("read:market_data"))
        compose.openHomeEntry("market")
        title(R.string.market)
        compose.runOnIdle { state.value = state.value.copy(user = user(emptyList())) }
        title(R.string.home)
        compose.runOnIdle { state.value = state.value.copy(user = user(listOf("read:market_data"))) }
        title(R.string.home)
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
    }

    @Test fun anotherIdentityStartsFromAFreshRoot() {
        val state = showMutable(listOf("read:positions"))
        compose.openTab("positions")
        compose.tapNav("positions.segment.timeline")
        compose.openTab("settings")
        compose.onNodeWithTag("settings.desks").performScrollTo().performClick()
        compose.runOnIdle { state.value = state.value.copy(user = state.value.user?.copy(publicId = "other")) }
        compose.onNodeWithTag("nav.home").assertIsSelected()
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.openTab("settings")
        title(R.string.settings)
        compose.openTab("positions")
        compose.onNodeWithTag("positions.segment.current").assertIsSelected()
    }

    @Test fun overflowTabMovingOntoTheBarIsSelectedThere() {
        val state = showMutable(allTabs)
        compose.openTab("accounts")
        compose.onNodeWithTag("nav.more").assertIsSelected()
        compose.runOnIdle { state.value = state.value.copy(user = user(allTabs - "read:positions")) }
        compose.onNodeWithTag("nav.accounts").assertIsSelected()
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        title(R.string.venue_accounts_title)
        compose.tapNav("nav.more")
        compose.onNodeWithTag("more.signals").assertExists()
    }

    @Test fun segmentIsPinnedAndEachScreenKeepsItsOwnScroll() {
        show(listOf("read:positions", "read:market_data"))
        compose.openTab("settings")
        compose.onNodeWithTag("settings.logout").performScrollTo().assertIsDisplayed()
        compose.tapNav("nav.home")
        compose.onNodeWithTag("home.entry.market").assertIsDisplayed()
        compose.openTab("positions")
        compose.onNodeWithTag("positions.segments").assertIsDisplayed()
        compose.onNodeWithTag("dashboard.refresh").performScrollTo()
        compose.onNodeWithTag("positions.segments").assertIsDisplayed()
        compose.tapNav("nav.settings")
        compose.onNodeWithTag("settings.logout").assertIsDisplayed()
    }

    private fun scrollOffset(): Float =
        compose.onNodeWithTag("nav.list").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test fun savedNavigationIsDiscardedWhenRestoredUnderAnotherIdentity() {
        val restoration = StateRestorationTester(compose)
        var signedIn = user(allTabs)
        restoration.setContent { SnapperTheme { SnapperApp(AppUiState(user = signedIn, isRestoring = false), actions()) } }
        compose.openTab("positions")
        compose.tapNav("positions.segment.timeline")
        compose.openTab("settings")
        compose.onNodeWithTag("settings.desks").performScrollTo().performClick()
        signedIn = signedIn.copy(publicId = "someone-else")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("nav.home").assertIsSelected()
        compose.onNodeWithTag("nav.back").assertDoesNotExist()
        compose.tapNav("nav.more")
        title(R.string.nav_more)
        compose.openTab("positions")
        compose.onNodeWithTag("positions.segment.current").assertIsSelected()
    }

    @Test fun pushingARouteAgainAfterPopToRootStartsAtTheTop() {
        show(allTabs)
        compose.openTab("settings")
        compose.onNodeWithTag("settings.logout").performScrollTo()
        compose.runOnIdle { assertTrue(scrollOffset() > 0f) }
        compose.tapNav("nav.more")
        compose.onNodeWithTag("more.settings").performClick()
        compose.runOnIdle { assertEquals(0f, scrollOffset()) }
    }

    @Test fun pushingARouteAgainAfterItWasPrunedStartsAtTheTop() {
        val state = showMutable(allTabs)
        compose.openTab("settings")
        compose.onNodeWithTag("settings.logout").performScrollTo()
        compose.runOnIdle { assertTrue(scrollOffset() > 0f) }
        compose.runOnIdle { state.value = state.value.copy(user = user(allTabs - "read:signals" - "read:account_state")) }
        compose.onNodeWithTag("nav.more").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user(allTabs)) }
        compose.openTab("settings")
        compose.runOnIdle { assertEquals(0f, scrollOffset()) }
    }

    /**
     * A selected tab that moves into More and back keeps its stack and scroll position (#34, #62), as iOS keeps the
     * selection under More. Before #34 the shell fell back to Home and reopened the tab at the top.
     */
    @Test fun aTabThatLeavesTheBarAndReturnsKeepsItsScrollPosition() {
        val direct = listOf("read:positions", "read:orders", "read:notifications")
        val state = showMutable(direct)
        compose.tapNav("nav.settings")
        compose.onNodeWithTag("settings.logout").performScrollTo()
        compose.runOnIdle { assertTrue(scrollOffset() > 0f) }
        compose.runOnIdle { state.value = state.value.copy(user = user(direct + "read:account_state" + "read:signals")) }
        compose.onNodeWithTag("nav.settings").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user(direct)) }
        compose.tapNav("nav.settings")
        compose.runOnIdle { assertTrue(scrollOffset() > 0f) }
    }
}
