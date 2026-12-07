package ch.snapper.android.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.UserDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Settings follows the iOS `SettingsView.swift` section order and grouping. */
class SettingsSectionsTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val user = UserDto("u", "viewer", "u", email = "u@example.com", effectivePermissions = emptyList())
    private fun actions() = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })

    /** Unclipped layout bounds: positionInRoot plus size, so rows partly outside the viewport still compare correctly. */
    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    }

    private fun show() {
        compose.setContent { SnapperTheme { SnapperApp(AppUiState(user = user, isRestoring = false), actions()) } }
        compose.openTab("settings")
    }

    @Test fun sectionHeadersFollowTheIosOrderWithLogoutLast() {
        show()
        val headers = listOf("language", "financialColor", "account", "connection", "notifications", "appInfo")
        val tops = headers.map { bounds("settings.section.$it.header").top } + bounds("settings.section.logout").top
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.distinct().size)
        compose.onNodeWithTag("settings.section.logout.header").assertDoesNotExist()
        compose.onNodeWithTag("settings.section.appInfo.header").assertTextEquals(context.getString(R.string.settings_section_app_info))
    }

    @Test fun rowsSitInsideTheirIosSections() {
        show()
        mapOf(
            "locale.switcher.trigger" to "language",
            "display.country" to "language",
            "display.financial.auto" to "financialColor",
            "settings.desks" to "account",
            "settings.backend" to "connection",
            "push.settings" to "notifications",
            "settings.notificationPreferences" to "notifications",
            "privacy.policy" to "appInfo",
            "settings.logout" to "logout",
        ).forEach { (row, section) ->
            val inner = bounds(row)
            val outer = bounds("settings.section.$section")
            assertTrue("$row in $section", inner.top >= outer.top && inner.bottom <= outer.bottom)
        }
    }

    @Test fun logoutStillAsksForConfirmation() {
        show()
        compose.onNodeWithTag("settings.logout").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.confirm").assertExists()
        compose.onNodeWithTag("settings.dismiss").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.confirm").assertDoesNotExist()
    }
}
