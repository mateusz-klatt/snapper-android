package ch.snapper.android.ui

import ch.snapper.android.AppUiState
import ch.snapper.android.UiError
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.push.PushOpened
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #46: after process restore, a saved stack with a pushed detail route is kept for the same identity while the session
 * restores, each detail shows its loading or not-found state, and only a session that is really gone reaches the login.
 */
class NavRestoreTest {
    private val backend = "https://snapper.example"

    private fun user(vararg permissions: String) = UserDto("alice", "viewer", "user-1", activeWalletPublicId = "wallet-a",
        effectivePermissions = permissions.toList())

    /** Saves [nav] as the process would, then walks it through the restoring phase into the session of [user]. */
    private fun restored(nav: NavStacks, user: UserDto, restoring: AppUiState = AppUiState()): NavSession {
        val saved = NavSession.decode(NavSession(navIdentity(user, backend), nav).encode())
        val held = saved.keptIn(shellPhase(restoring))
        assertEquals(ShellPhase.RESTORING, shellPhase(restoring))
        assertEquals(saved, held)
        val session = AppUiState(backendUrl = backend, user = user, isRestoring = false)
        assertEquals(ShellPhase.SESSION, shellPhase(session))
        val visible = Route.TABS.filter { it.isAllowed(user) }
        return held.forIdentity(navIdentity(user, backend)).normalized(visible, Route.allowed(user))
    }

    @Test fun onlyASessionThatIsReallyGoneReachesTheLogin() {
        val pending = AppUiState(isRestoring = false, restorePending = true, error = UiError.NETWORK)
        assertEquals(ShellPhase.RESTORING, shellPhase(AppUiState()))
        assertEquals(ShellPhase.RESTORING, shellPhase(pending))
        assertEquals(ShellPhase.SESSION, shellPhase(pending.copy(user = user())))
        assertEquals(ShellPhase.LOGIN, shellPhase(pending.copy(restorePending = false)))
        val saved = NavSession("id", NavStacks().select(Route.ALERTS).push(Route.ALERT_DETAIL, "a"))
        assertEquals(saved, saved.keptIn(ShellPhase.RESTORING))
        assertEquals(saved, saved.keptIn(ShellPhase.SESSION))
        assertEquals(NavSession(""), saved.keptIn(ShellPhase.LOGIN))
        assertEquals(NavStacks(), saved.keptIn(ShellPhase.LOGIN).forIdentity("id").nav)
    }

    @Test fun restoredAlertDetailKeepsTheStackAndShowsLoadingThenNotFound() {
        val reader = user("read:notifications")
        val pending = AppUiState(isRestoring = false, restorePending = true, error = UiError.NETWORK)
        val session = restored(NavStacks().select(Route.ALERTS).push(Route.ALERT_DETAIL, "alert-a"), reader, pending)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), session.nav.stack())
        assertEquals("alert-a", session.nav.currentEntry.key)

        val signedIn = AppUiState(backendUrl = backend, user = reader, isRestoring = false)
        assertEquals(DetailPhase.LOADING, alertDetailPhase(signedIn.copy(isLoading = true), "alert-a"))
        assertEquals(DetailPhase.LOADING, alertDetailPhase(signedIn.copy(isRestoring = true), "alert-a"))
        assertEquals(DetailPhase.LOADING, alertDetailPhase(pending, "alert-a"))
        val alert = AlertDto("alert-a", "2026-12-06T10:00:00Z", "price", "high")
        val loaded = signedIn.copy(snapshot = DashboardSnapshot(reader, emptyList(), emptyList(), emptyList(), listOf(alert)))
        assertEquals(DetailPhase.READY, alertDetailPhase(loaded, "alert-a"))
        assertEquals(DetailPhase.EMPTY, alertDetailPhase(loaded, "alert-b"))
        assertEquals(DetailPhase.LOADING, alertDetailPhase(loaded.copy(isLoading = true), "alert-b"))
    }

    @Test fun restoredAlertDetailFailsWithRetryWhenTheLoadSettlesWithoutASnapshot() {
        val signedIn = AppUiState(backendUrl = backend, user = user("read:notifications"), isRestoring = false)
        assertEquals(DetailPhase.FAILED, alertDetailPhase(signedIn, "alert-a"))
        assertEquals(DetailPhase.FAILED, alertDetailPhase(signedIn.copy(error = UiError.SERVICE), "alert-a"))
        assertEquals(DetailPhase.FAILED, alertDetailPhase(signedIn.copy(error = UiError.NETWORK), "alert-a"))
    }

    @Test fun aTappedPushAlertShowsThroughAFailedRestoreButNeverForAnotherActor() {
        val alice = user("read:notifications")
        val pushed = AlertDto("alert-a", "2026-12-06T12:00:00Z", "order_filled", "high", false, "Filled", "Order filled")
        val opened = PushOpened(pushed, backend, alice.publicId, alice.delegatePublicId)
        val failed = AppUiState(backendUrl = backend, user = alice, isRestoring = false, error = UiError.NETWORK)
        val tapped = failed.copy(push = failed.push.copy(opened = opened))
        assertEquals(pushed, alertDetailTarget(tapped, "alert-a"))
        assertEquals(DetailPhase.READY, alertDetailPhase(tapped, "alert-a"))
        assertEquals(DetailPhase.READY, alertDetailPhase(tapped.copy(isRestoring = true, restorePending = true), "alert-a"))
        assertEquals(null, alertDetailTarget(tapped, "alert-b"))
        assertEquals(DetailPhase.FAILED, alertDetailPhase(tapped, "alert-b"))

        val otherActor = failed.copy(push = failed.push.copy(opened = opened.copy(actorPublicId = "user-2")))
        assertEquals(null, alertDetailTarget(otherActor, "alert-a"))
        assertEquals(DetailPhase.FAILED, alertDetailPhase(otherActor, "alert-a"))
        val otherBackend = failed.copy(push = failed.push.copy(opened = opened.copy(backend = "https://other.example")))
        assertEquals(DetailPhase.FAILED, alertDetailPhase(otherBackend, "alert-a"))
        val loadedWithout = otherActor.copy(error = null, snapshot = DashboardSnapshot(alice, emptyList(), emptyList(), emptyList(), emptyList()))
        assertEquals(DetailPhase.EMPTY, alertDetailPhase(loadedWithout, "alert-a"))
    }

    @Test fun restoredSystemDetailKeepsTheStackAndShowsLoadingBeforeItsFirstLoad() {
        val operator = user("read:system_status")
        val session = restored(NavStacks().push(Route.HEALTH), operator)
        assertEquals(listOf(Route.HOME, Route.HEALTH), session.nav.stack())

        val feed = SystemFeed.HEALTH
        val notYet = SystemState()
        assertEquals(DetailPhase.LOADING, systemDetailPhase(feed, notYet, notYet.health))
        assertEquals(DetailPhase.FAILED, systemDetailPhase(feed, notYet.copy(unavailable = true), notYet.health))
        val known = SystemState(setOf("read:system_status"))
        assertEquals(DetailPhase.LOADING, systemDetailPhase(feed, known, SystemFeedState<Unit>(isLoading = true)))
        assertEquals(DetailPhase.FAILED, systemDetailPhase(feed, known, SystemFeedState<Unit>(error = UiError.NETWORK)))
        assertEquals(DetailPhase.EMPTY, systemDetailPhase(feed, known, SystemFeedState<Unit>()))
        assertEquals(DetailPhase.READY, systemDetailPhase(feed, known, SystemFeedState(Unit)))
        assertEquals(DetailPhase.EMPTY, systemDetailPhase(SystemFeed.USERS, SystemState(setOf("read:users")), SystemFeedState(emptyList<String>())))
        assertEquals(DetailPhase.NONE, systemDetailPhase(SystemFeed.USERS, known, SystemFeedState(listOf("u"))))
    }

    @Test fun restoredMarketDetailKeepsTheStackWhileTheSessionRestores() {
        val viewer = user("read:market_data")
        val nav = NavStacks().push(Route.MARKET)
        val session = restored(nav, viewer)
        assertEquals(listOf(Route.HOME, Route.MARKET), session.nav.stack())
        assertEquals(nav.currentEntry, session.nav.currentEntry)
        val other = viewer.copy(publicId = "user-2")
        val visible = Route.TABS.filter { it.isAllowed(other) }
        val foreign = session.forIdentity(navIdentity(other, backend)).normalized(visible, Route.allowed(other))
        assertEquals(listOf(Route.HOME), foreign.nav.stack())
    }
}
