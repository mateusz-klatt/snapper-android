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
        assertEquals(NavStacks(Route.HOME), NavStacks.decode("GONE;x;GONE:3,MARKET:4"))
        assertEquals(Route.ALERTS, NavStacks(Route.ALERTS, mapOf(Route.ALERTS to listOf(NavStacks.root(Route.HOME)))).current)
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
        assertEquals(Route.HOME, narrowed.selected)
        assertEquals(listOf(Route.HOME), narrowed.stack())
        assertEquals(setOf(Route.HOME), narrowed.stacks.keys)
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
        assertEquals(nav.stacks, nav.normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all).stacks)
    }

    @Test
    fun selectedTabMovingIntoTheOverflowStaysSelectedUnderMore() {
        val all = Route.entries.toSet()
        val five = Route.TABS - Route.ACCOUNTS - Route.SETTINGS
        val signals = NavStacks().select(Route.SIGNALS).push(Route.MARKET).normalized(Route.bar(five), Route.overflow(five), all)
        val pushed = signals.currentEntry
        val moved = signals.normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all)
        assertEquals(Route.MORE, moved.selected)
        assertEquals(listOf(Route.MORE, Route.SIGNALS, Route.MARKET), moved.stack())
        assertEquals(pushed, moved.currentEntry)
        assertTrue(NavStacks.root(Route.SIGNALS).id in moved.liveIds)
        assertEquals(moved, moved.normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all))
        val revoked = moved.normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all - Route.MARKET)
        assertEquals(listOf(Route.MORE, Route.SIGNALS), revoked.stack())
        val background = signals.select(Route.HOME).normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all)
        assertEquals(Route.HOME, background.selected)
        assertEquals(listOf(Route.MORE), background.stack(Route.MORE))
        val back = moved.normalized(Route.bar(five), Route.overflow(five), all)
        assertEquals(Route.SIGNALS, back.selected)
        assertEquals(listOf(Route.SIGNALS, Route.MARKET), back.stack())
        assertEquals(pushed, back.currentEntry)
        assertEquals(listOf(Route.MORE), back.stack(Route.MORE))
    }

    @Test
    fun tabReturningFromMoreKeepsTheStackItBuiltThere() {
        val all = Route.entries.toSet()
        val underMore = NavStacks(Route.MORE).push(Route.SETTINGS).push(Route.NOTIFICATIONS)
            .normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all)
        val prefs = underMore.currentEntry
        val visible = Route.TABS - Route.ACCOUNTS - Route.SIGNALS
        val back = underMore.normalized(Route.bar(visible), Route.overflow(visible), all)
        assertEquals(Route.SETTINGS, back.selected)
        assertEquals(listOf(Route.SETTINGS, Route.NOTIFICATIONS), back.stack())
        assertEquals(prefs, back.currentEntry)
        assertTrue(back.canPop)
        assertEquals(Route.SETTINGS, back.pop().current)
        assertEquals(listOf(Route.MORE), back.stack(Route.MORE))
        assertEquals(back, back.normalized(Route.bar(visible), Route.overflow(visible), all))
        val background = underMore.select(Route.HOME).normalized(Route.bar(visible), Route.overflow(visible), all)
        assertEquals(Route.HOME, background.selected)
        assertEquals(listOf(Route.SETTINGS, Route.NOTIFICATIONS), background.stack(Route.SETTINGS))
        val revoked = underMore.normalized(Route.bar(visible), Route.overflow(visible), all - Route.NOTIFICATIONS)
        assertEquals(listOf(Route.SETTINGS), revoked.stack())
    }

    @Test
    fun pushAlertScrollsOnlyOnceAlertsIsTheCurrentScreen() {
        assertTrue(scrollsToFocusedAlert(Route.ALERTS, focusedAlert = true))
        assertFalse(scrollsToFocusedAlert(Route.ALERTS, focusedAlert = false))
        (Route.entries - Route.ALERTS).forEach { assertFalse(scrollsToFocusedAlert(it, focusedAlert = true)) }
        val onSignals = NavStacks().select(Route.SIGNALS)
        assertFalse(scrollsToFocusedAlert(onSignals.current, focusedAlert = true))
        val opened = onSignals.copy(selected = Route.ALERTS, stacks = onSignals.stacks - Route.ALERTS)
        assertTrue(scrollsToFocusedAlert(opened.current, focusedAlert = true))
    }

    @Test
    fun everyPushGetsAFreshIdAndDroppedEntriesLeaveTheLiveSet() {
        val first = NavStacks().push(Route.MARKET)
        val firstId = first.currentEntry.id
        assertTrue(firstId in first.liveIds)
        val again = first.select(Route.HOME).push(Route.MARKET)
        assertTrue(again.currentEntry.id > firstId)
        assertFalse(firstId in again.liveIds)
        assertFalse(firstId in first.pop().liveIds)
        val pruned = first.normalized(listOf(Route.HOME), emptyList(), setOf(Route.HOME))
        assertFalse(firstId in pruned.liveIds)
        assertEquals(again.nextId, NavStacks.decode(again.encode()).nextId)
        assertEquals(NavStacks.root(Route.HOME).id, NavStacks().currentEntry.id)
    }

    @Test
    fun sessionBelongsToOneIdentityAndOwnsOnlyLiveScrollKeys() {
        val session = NavSession("alice|https://a", NavStacks().push(Route.MARKET), timeline = true)
        assertEquals(session, NavSession.decode(session.encode()))
        assertEquals(session, session.forIdentity("alice|https://a"))
        assertEquals(NavSession("bob|https://a"), session.forIdentity("bob|https://a"))
        assertTrue(session.isLive(session.listKey))
        val popped = session.copy(nav = session.nav.pop())
        assertFalse(popped.isLive(session.listKey))
        assertTrue(popped.isLive(popped.listKey))
        assertFalse(session.forIdentity("bob|https://a").isLive(popped.listKey))
        assertFalse(session.isLive("garbage"))
    }

    @Test
    fun aTabLeavingTheBarLosesItsRootAndTheTimelineSegmentResetsWithPositions() {
        val all = Route.entries.toSet()
        val withSignals = listOf(Route.HOME, Route.POSITIONS, Route.SIGNALS, Route.SETTINGS)
        val session = NavSession("a", NavStacks(Route.SIGNALS), timeline = true).normalized(withSignals, all)
        val signalsKey = session.listKey
        assertTrue(session.isLive(signalsKey))
        val revoked = session.normalized(withSignals - Route.SIGNALS - Route.POSITIONS, all)
        assertFalse(revoked.isLive(signalsKey))
        assertFalse(revoked.nav.liveIds.contains(NavStacks.root(Route.POSITIONS).id))
        assertFalse(revoked.timeline)
        assertEquals(Route.HOME, revoked.nav.selected)
        val regranted = revoked.normalized(withSignals, all)
        assertFalse(regranted.timeline)
        assertTrue(regranted.isLive(signalsKey))
        val overflowed = NavStacks(Route.MORE).push(Route.SETTINGS).normalized(Route.bar(Route.TABS), Route.overflow(Route.TABS), all)
        assertFalse(NavStacks.root(Route.SETTINGS).id in overflowed.liveIds)
        assertTrue(overflowed.currentEntry.id in overflowed.liveIds)
        val noMore = overflowed.normalized(listOf(Route.HOME, Route.SETTINGS), emptyList(), all)
        assertFalse(overflowed.currentEntry.id in noMore.liveIds)
        assertFalse(NavStacks.root(Route.MORE).id in noMore.liveIds)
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
        assertFalse(Route.PROCESSES.isAllowed(user("read:system_status")))
        assertTrue(Route.AI_REVIEWS.isAllowed(user("read:signals", "submit:ai_review_decision", delegate = "d")))
        assertFalse(Route.AI_REVIEWS.isAllowed(user("read:signals", delegate = "d")))
        assertFalse(Route.AI_REVIEWS.isAllowed(user("read:signals", "submit:ai_review_decision")))
    }

    @Test
    fun alertDetailIsKeyedByPublicIdSurvivesEncodingAndIsGatedLikeAlerts() {
        val nav = NavStacks().select(Route.ALERTS).push(Route.ALERT_DETAIL, "a:1,b;c%")
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), nav.stack())
        assertEquals("a:1,b;c%", nav.currentEntry.key)
        assertEquals(nav, nav.push(Route.ALERT_DETAIL, "a:1,b;c%"))
        val other = nav.pop().push(Route.ALERT_DETAIL, "b")
        assertEquals("b", other.currentEntry.key)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL, Route.ALERT_DETAIL), nav.push(Route.ALERT_DETAIL, "b").stack())
        assertEquals(nav, NavStacks.decode(nav.encode()))
        assertEquals(NavEntry(Route.ALERT_DETAIL, 7), NavStacks.decode("ALERTS;8;ALERTS:-4,ALERT_DETAIL:7").currentEntry)

        val linked = NavStacks().push(Route.MARKET).select(Route.ALERTS).push(Route.ALERT_DETAIL, "old").showAlert("new")
        assertEquals(Route.ALERTS, linked.selected)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), linked.stack())
        assertEquals("new", linked.currentEntry.key)
        assertEquals(listOf(Route.HOME, Route.MARKET), linked.stack(Route.HOME))

        val reader = UserDto("u", "viewer", "id", effectivePermissions = listOf("read:notifications"))
        assertTrue(Route.ALERT_DETAIL.isAllowed(reader))
        assertFalse(Route.ALERT_DETAIL.isAllowed(reader.copy(effectivePermissions = listOf("read:alerts"))))
        val bar = listOf(Route.HOME, Route.ALERTS, Route.SETTINGS)
        val kept = linked.normalized(bar, emptyList(), setOf(Route.HOME, Route.ALERTS, Route.ALERT_DETAIL, Route.SETTINGS))
        assertEquals(Route.ALERT_DETAIL, kept.current)
        val pruned = linked.normalized(bar, emptyList(), setOf(Route.HOME, Route.ALERTS, Route.SETTINGS))
        assertEquals(Route.ALERTS, pruned.current)
        assertFalse(pruned.canPop)
    }

    @Test fun malformedRestoredKeyDropsOnlyThatEntryAndKeepsThePrefix() {
        val restored = NavStacks.decode("ALERTS;9;ALERTS:-4,ALERT_DETAIL:7:%E0%A4%A,ALERT_DETAIL:8:ok;HOME:-1,MARKET:5")
        assertEquals(Route.ALERTS, restored.current)
        assertEquals(NavStacks.root(Route.ALERTS), restored.currentEntry)
        assertEquals(NavEntry(Route.MARKET, 5), restored.select(Route.HOME).currentEntry)
        assertEquals(NavEntry(Route.ALERT_DETAIL, 3, "a%b"), NavStacks.decode("ALERTS;4;ALERTS:-4,ALERT_DETAIL:3:a%25b").currentEntry)
    }

    @Test fun navIdentityChangesWithUserDelegateAndBackendButNotDeskOrWallet() {
        val base = UserDto("u", "trader", "user-1", primaryOperatorPublicId = "op-1", delegatePublicId = "del-1")
        val id = navIdentity(base, "https://a")
        assertEquals(id, navIdentity(base.copy(activeWalletPublicId = "w-2", username = "renamed"), "https://a"))
        assertEquals(id, navIdentity(base.copy(primaryOperatorPublicId = "op-2"), "https://a"))
        assertEquals(id, navIdentity(base.copy(primaryOperatorPublicId = null), "https://a"))
        listOf(
            navIdentity(base.copy(publicId = "user-2"), "https://a"),
            navIdentity(base.copy(delegatePublicId = "del-2"), "https://a"),
            navIdentity(base.copy(delegatePublicId = null), "https://a"),
            navIdentity(base, "https://b"),
        ).forEach { assertTrue(it != id) }
    }
}
