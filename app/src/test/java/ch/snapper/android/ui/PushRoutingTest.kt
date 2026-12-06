package ch.snapper.android.ui

import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.push.PushOpened
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A notification tap routes to the Alert Detail only for its own account, with the alerts permission, and only once. */
class PushRoutingTest {
    private val backend = "https://snapper.example"
    private val reader = UserDto("viewer", "viewer", "viewer", effectivePermissions = listOf("read:notifications", "read:positions"))
    private val alert = AlertDto("alert-1", "2026-12-06T10:00:00Z", "risk", "high")
    private val opened = PushOpened(alert, backend, "viewer", null)

    @Test
    fun coldStartOpensAlertDetailOnTopOfTheAlertsRoot() {
        val nav = NavStacks().openPushed(opened, reader, backend)
        assertEquals(Route.ALERTS, nav.selected)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), nav.stack())
        assertEquals("alert-1", nav.currentEntry.key)
    }

    @Test
    fun warmStartReplacesTheAlertsStackAndKeepsOtherTabs() {
        val before = NavStacks().select(Route.POSITIONS).select(Route.ALERTS).push(Route.ALERT_DETAIL, "older")
            .select(Route.HOME).push(Route.MARKET)
        val nav = before.openPushed(opened, reader, backend)
        assertEquals(Route.ALERTS, nav.selected)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), nav.stack())
        assertEquals("alert-1", nav.currentEntry.key)
        assertEquals(listOf(Route.HOME, Route.MARKET), nav.stack(Route.HOME))
        assertTrue(nav.currentEntry.id >= before.nextId)
    }

    @Test
    fun tapOpenedForAnotherIdentityLeavesNavigationAlone() {
        val nav = NavStacks().push(Route.MARKET)
        assertEquals(nav, nav.openPushed(opened.copy(actorPublicId = "someone-else"), reader, backend))
        assertEquals(nav, nav.openPushed(opened.copy(delegatePublicId = "delegate"), reader, backend))
        assertEquals(nav, nav.openPushed(opened, reader, "https://other.example"))
        assertEquals(nav, nav.openPushed(opened, null, backend))
        assertFalse(opened.belongsTo(reader.copy(publicId = "someone-else"), backend))
    }

    @Test
    fun missingAlertsPermissionLeavesNavigationAlone() {
        val nav = NavStacks()
        assertEquals(nav, nav.openPushed(opened, reader.copy(effectivePermissions = listOf("read:positions")), backend))
    }

    @Test
    fun routedOrAbsentTapDoesNothing() {
        val nav = NavStacks().push(Route.MARKET)
        assertEquals(nav, nav.openPushed(opened.copy(routed = true), reader, backend))
        assertEquals(nav, nav.openPushed(null, reader, backend))
    }
}
