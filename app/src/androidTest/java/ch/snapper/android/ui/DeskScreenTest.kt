package ch.snapper.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.R
import ch.snapper.android.data.DeskDto
import ch.snapper.android.features.desks.DeskActions
import ch.snapper.android.features.desks.DeskIssue
import ch.snapper.android.features.desks.DeskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private fun isHeading() = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

class DeskScreenTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int): String = context.getString(id)
    private fun bounds(tag: String): Rect {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, Size(node.size.width.toFloat(), node.size.height.toFloat()))
    }

    @Test
    fun sectionsPickerSubmittingAndPermissionGateMatchIosLayout() {
        val desks = listOf(
            DeskDto("a", "Alpha", "Primary trading desk"),
            DeskDto("b", "Beta"),
        )
        val state = mutableStateOf(
            DeskState(
                desks = desks,
                primaryOperatorPublicId = "a",
                selectedDeskPublicId = "a",
                canManage = true,
                loaded = true,
            )
        )
        var reloads = 0
        var submissions = 0
        val selected = mutableListOf<String>()
        val actions = DeskActions(
            reload = { reloads++ },
            selectDesk = { id ->
                selected += id
                state.value = state.value.copy(selectedDeskPublicId = id)
            },
            setUsername = { value -> state.value = state.value.copy(username = value) },
            attach = {
                submissions++
                state.value = state.value.copy(submitting = true)
            },
        )
        compose.setContent {
            SnapperTheme {
                DeskPullToRefresh(state.value, actions) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                        DeskScreen(state.value, actions)
                    }
                }
            }
        }

        // No in-content title and no per-desk attach buttons; the populated list keeps pull-to-refresh and a visible Refresh.
        compose.onNodeWithText(text(R.string.desk_nav_title)).assertDoesNotExist()
        compose.onNodeWithTag("desk.pullToRefresh").assertExists()
        compose.onNodeWithTag("desk.reload").performScrollTo().assertIsEnabled()
            .assertTextEquals(text(R.string.refresh)).performClick()
        compose.runOnIdle { assertEquals(1, reloads) }
        compose.onNodeWithTag("desk.select.a").assertDoesNotExist()
        compose.onNodeWithTag("desk.select.b").assertDoesNotExist()

        // Two headed sections in iOS order with footer beneath the attach button.
        compose.onNodeWithTag("desk.section.accessible.header", useUnmergedTree = true)
            .assertTextEquals(text(R.string.desk_section_accessible))
        compose.onNodeWithTag("desk.section.attach.header", useUnmergedTree = true)
            .assertTextEquals(text(R.string.desk_attach_button))
        compose.onNodeWithTag("desk.section.attach.footer", useUnmergedTree = true)
            .assertTextEquals(text(R.string.desk_attach_help))
        compose.onNodeWithTag("desk.section.accessible.header", useUnmergedTree = true).assert(isHeading())
        compose.onNodeWithTag("desk.section.attach.header", useUnmergedTree = true).assert(isHeading())
        compose.onNodeWithTag("desk.row.a").assertExists()
        compose.onNodeWithTag("desk.row.b").assertExists()
        compose.onNodeWithText(text(R.string.desk_primary_badge)).assertExists()
        compose.onNodeWithText("Primary trading desk").assertExists()
        compose.onNodeWithText(text(R.string.desk_description_unavailable)).assertExists()

        val accessible = bounds("desk.section.accessible")
        val attachSection = bounds("desk.section.attach")
        val picker = bounds("desk.picker")
        val attachButton = bounds("desk.attach")
        val footer = bounds("desk.section.attach.footer")
        assertTrue(accessible.bottom <= attachSection.top)
        assertTrue(picker.top >= attachSection.top && picker.bottom <= attachButton.top)
        assertTrue(attachButton.bottom <= footer.top && footer.bottom <= attachSection.bottom)

        // Single ExposedDropdownMenuBox picker selects a desk.
        compose.onNodeWithTag("desk.picker").performScrollTo().assertIsEnabled().assertTextContains("Alpha")
        compose.onNodeWithTag("desk.picker").performClick()
        compose.onNodeWithTag("desk.picker.option.a").assertExists()
        compose.onNodeWithTag("desk.picker.option.b").performClick()
        compose.runOnIdle { assertEquals(listOf("b"), selected) }
        compose.onNodeWithTag("desk.picker").assertTextContains("Beta")

        // Submitting and UNKNOWN disable the picker, username field and attach button.
        compose.onNodeWithTag("desk.attach").performScrollTo().assertTextEquals(text(R.string.desk_attach_button)).performClick()
        compose.onNodeWithTag("desk.attach").assertIsNotEnabled()
        compose.onNodeWithTag("desk.picker").assertIsNotEnabled()
        compose.onNodeWithTag("desk.username").assertIsNotEnabled()
        compose.onNodeWithTag("desk.reload").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, submissions)
            state.value = state.value.copy(submitting = false, issue = DeskIssue.UNKNOWN)
        }
        compose.onNodeWithTag("desk.attach").assertIsNotEnabled()
        compose.onNodeWithTag("desk.picker").assertIsNotEnabled()
        compose.onNodeWithTag("desk.username").assertIsNotEnabled()
        compose.onNodeWithTag("desk.error").assertTextEquals(text(R.string.order_unknown_outcome))

        // Revoking manage:desk_memberships hides only the attach section while keeping memberships visible.
        compose.runOnIdle { state.value = state.value.copy(canManage = false, issue = null) }
        compose.onNodeWithTag("desk.section.accessible").assertExists()
        compose.onNodeWithTag("desk.section.attach").assertDoesNotExist()
        compose.onNodeWithTag("desk.picker").assertDoesNotExist()
        compose.onNodeWithTag("desk.attach").assertDoesNotExist()

        // Load error shows Retry; empty state shows the iOS empty title/message; unloaded state shows loading.
        compose.runOnIdle { state.value = DeskState(loaded = true, issue = DeskIssue.LOAD) }
        compose.onNodeWithTag("desk.error").assertExists()
        compose.onNodeWithTag("error.action").performClick()
        compose.runOnIdle { assertEquals(2, reloads); state.value = DeskState(loaded = true) }
        compose.onNodeWithTag("desk.empty").assertExists()
        compose.onNodeWithText(text(R.string.device_rules_no_desks)).assertExists()
        compose.onNodeWithText(text(R.string.desk_empty_message)).assertExists()
        compose.onNodeWithTag("desk.reload").performClick()
        compose.runOnIdle { assertEquals(3, reloads) }

        // Pulling down reloads like the Refresh button, and is a no-op while a submission blocks reloading.
        // The pull's load runs and ends first, so the second pull meets a settled indicator and only the gate.
        compose.onNodeWithTag("desk.pullToRefresh").performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(4, reloads); state.value = DeskState(loaded = true, loading = true) }
        compose.runOnIdle { state.value = DeskState(loaded = true, submitting = true) }
        compose.onNodeWithTag("desk.pullToRefresh").performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(4, reloads) }

        // A non-load issue with a loaded empty catalogue keeps the empty state, never the load-failed page.
        for (issue in DeskIssue.entries - DeskIssue.LOAD) {
            compose.runOnIdle { state.value = DeskState(loaded = true, issue = issue) }
            compose.onNodeWithTag("desk.empty").assertExists()
            compose.onNodeWithTag("desk.error").assertDoesNotExist()
            compose.onNodeWithTag("error.action").assertDoesNotExist()
        }

        compose.runOnIdle { state.value = DeskState() }
        compose.onNodeWithTag("desk.section.accessible").assertDoesNotExist()
        compose.onNodeWithTag("desk.attach").assertDoesNotExist()
        compose.onNodeWithTag("desk.loading").assertExists()
    }
}
