package ch.snapper.android.ui

import ch.snapper.android.data.UserDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavStacksTest {
    @Test
    fun pushPopAndReselectBehaveLikeIosNavigationStacks() {
        val home = NavStacks().push(Route.MARKET).push(Route.MARKET)
        assertEquals(listOf(Route.HOME, Route.MARKET), home.stack())
        assertTrue(home.canPop)
        val switched = home.select(Route.MORE).push(Route.SETTINGS).push(Route.DESKS)
        assertEquals(Route.DESKS, switched.current)
        assertEquals(Route.MARKET, switched.select(Route.HOME).current)
        assertEquals(Route.SETTINGS, switched.pop().current)
        assertEquals(Route.MORE, switched.select(Route.MORE).current)
        assertEquals(Route.MARKET, switched.select(Route.MORE).select(Route.HOME).current)
        assertEquals(Route.HOME, home.pop().pop().current)
        assertFalse(NavStacks().canPop)
    }

    @Test
    fun encodedStacksRestoreAndIgnoreUnknownRoutes() {
        val nav = NavStacks().push(Route.HEALTH).select(Route.MORE).push(Route.SETTINGS).push(Route.NOTIFICATIONS)
        assertEquals(nav, NavStacks.decode(nav.encode()))
        assertEquals(NavStacks(Route.HOME), NavStacks.decode("GONE;GONE,MARKET"))
        assertEquals(Route.ALERTS, NavStacks(Route.ALERTS, mapOf(Route.ALERTS to listOf(Route.HOME))).current)
    }

    @Test
    fun overflowMatchesIphoneMoreTab() {
        assertEquals(listOf(Route.HOME, Route.POSITIONS, Route.ORDERS, Route.ALERTS, Route.MORE), Route.bar(Route.TABS))
        assertEquals(listOf(Route.ACCOUNTS, Route.SIGNALS, Route.SETTINGS), Route.overflow(Route.TABS))
        val five = Route.TABS - Route.ACCOUNTS - Route.SIGNALS
        assertEquals(five, Route.bar(five))
        assertEquals(emptyList<Route>(), Route.overflow(five))
    }

    @Test
    fun normalizationDropsHiddenTabsAndRevokedScreens() {
        val nav = NavStacks().push(Route.MARKET).select(Route.MORE).push(Route.SIGNALS)
        val narrowed = nav.normalized(listOf(Route.HOME, Route.SETTINGS), emptyList(), setOf(Route.HOME, Route.SETTINGS))
        assertEquals(NavStacks(Route.HOME, mapOf(Route.HOME to listOf(Route.HOME))), narrowed)
        assertEquals(Route.HOME, narrowed.current)
        assertEquals(Route.SETTINGS, NavStacks(Route.MORE).normalized(listOf(Route.SETTINGS), emptyList(), emptySet()).selected)
    }

    @Test
    fun normalizationIsStableSoItCanBeWrittenBack() {
        val nav = NavStacks().push(Route.MARKET).push(Route.HEALTH)
        val allowed = setOf(Route.HOME, Route.HEALTH, Route.SETTINGS)
        val pruned = nav.normalized(listOf(Route.HOME, Route.SETTINGS), emptyList(), allowed)
        assertEquals(Route.HOME, pruned.current)
        assertEquals(pruned, pruned.normalized(listOf(Route.HOME, Route.SETTINGS), emptyList(), allowed + Route.MARKET))
    }

    @Test
    fun tabLeavingTheOverflowIsRehomedOntoTheBar() {
        val all = Route.entries.toSet()
        val nav = NavStacks(Route.MORE).push(Route.ACCOUNTS)
        val visible = Route.TABS - Route.POSITIONS
        val rehomed = nav.normalized(Route.bar(visible), Route.overflow(visible), all)
        assertEquals(Route.ACCOUNTS, rehomed.selected)
        assertEquals(Route.ACCOUNTS, rehomed.current)
        assertFalse(rehomed.canPop)
        val background = nav.select(Route.HOME).normalized(Route.bar(visible), Route.overflow(visible), all)
        assertEquals(Route.HOME, background.selected)
        assertEquals(listOf(Route.MORE), background.stack(Route.MORE))
        assertEquals(nav, nav.normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all))
    }

    @Test
    fun gatesFollowIosHomeEntries() {
        fun user(vararg permissions: String, wallet: String? = null, delegate: String? = null) =
            UserDto("u", "viewer", "id", activeWalletPublicId = wallet, effectivePermissions = permissions.toList(), delegatePublicId = delegate)
        assertTrue(Route.SETTINGS.isAllowed(user()))
        assertFalse(Route.MARKET.isAllowed(user()))
        assertTrue(Route.HEALTH.isAllowed(user("read:system_status")))
        assertFalse(Route.BACKTESTS.isAllowed(user("read:backtests")))
        assertTrue(Route.BACKTESTS.isAllowed(user("read:backtests", wallet = "w")))
        assertTrue(Route.USERS.isAllowed(user("manage:users")))
        assertTrue(Route.PROCESSES.isAllowed(user("read:processes")))
        assertTrue(Route.AI_REVIEWS.isAllowed(user("read:signals", delegate = "d")))
        assertFalse(Route.AI_REVIEWS.isAllowed(user("read:signals")))
    }
}
