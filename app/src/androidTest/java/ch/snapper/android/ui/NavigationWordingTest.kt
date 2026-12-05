package ch.snapper.android.ui

import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the English tab labels, screen titles and drill-down rows to the iOS wording (G-31). The expected values are the
 * English entries of the iOS `Localizable.xcstrings` keys named next to them; the actual values come from the packaged
 * resources the shell renders, so a resource edit that drifts from iOS fails here.
 */
class NavigationWordingTest {
    private val english = InstrumentationRegistry.getInstrumentation().targetContext.let { context ->
        context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) })
    }

    private fun text(id: Int): String = english.getString(id)

    @Test fun tabLabelsMatchIosTabItems() {
        val expected = mapOf(
            Route.HOME to "Home", // tabs.home
            Route.POSITIONS to "Positions", // tabs.positions
            Route.ORDERS to "Orders", // tabs.orders
            Route.ALERTS to "Alerts", // tabs.alerts
            Route.ACCOUNTS to "Accounts", // tabs.accounts
            Route.SIGNALS to "Signals", // tabs.signals
            Route.SETTINGS to "Settings", // tabs.settings
        )
        assertEquals(Route.TABS, expected.keys.toList())
        assertEquals(expected, Route.TABS.associateWith { text(it.navLabel) })
    }

    @Test fun screenTitlesMatchIosNavigationTitles() {
        val expected = mapOf(
            Route.HOME to "Home", // tabs.home
            Route.POSITIONS to "Positions", // positions.navTitle
            Route.ORDERS to "Orders", // orders.navTitle
            Route.ALERTS to "Alerts", // alerts.navTitle
            Route.ACCOUNTS to "Venue Accounts", // accounts.page.title
            Route.SIGNALS to "Signals", // signals.navTitle
            Route.SETTINGS to "Settings", // tabs.settings
            Route.MARKET to "Market data", // market.data.navTitle
            Route.HEALTH to "System Health", // health.navTitle
            Route.BACKTESTS to "Backtests", // backtests.navTitle
            Route.PROCESSES to "Processes", // processes.navTitle
            Route.AI_REVIEWS to "AI Reviews", // aiReviews.navTitle
            Route.STRATEGIES to "Strategies", // strategies.navTitle
            Route.USERS to "Users", // admin.navTitle
            Route.DELEGATES to "AI Delegates", // aiIntegration.navTitle
            Route.DESKS to "My desks", // desk.navTitle
            Route.NOTIFICATIONS to "Notification preferences", // notifications.prefs.navTitle
            Route.ALERT_DETAIL to "Alert detail", // alerts.detail.navTitle
        )
        assertEquals(expected, (Route.entries - Route.MORE).associateWith { text(it.title) })
    }

    @Test fun settingsRowsAndPositionsSegmentsMatchIos() {
        assertEquals("My desks", text(R.string.desk_nav_title)) // desk.navTitle
        assertEquals("Manage preferences", text(R.string.settings_notification_preferences)) // settings.notifications.managePreferences
        assertEquals("Current", text(R.string.positions_view_current)) // positions.view.current
        assertEquals("P&L Timeline", text(R.string.positions_view_timeline)) // positions.view.timeline
    }
}
