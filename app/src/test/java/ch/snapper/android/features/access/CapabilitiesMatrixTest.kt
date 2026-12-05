package ch.snapper.android.features.access

import ch.snapper.android.AppUiState
import ch.snapper.android.data.ConfiguredProcessDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.aireviews.AiReviewIdentity
import ch.snapper.android.features.home.HomeGlanceReducer
import ch.snapper.android.features.operations.ProcessControlMode
import ch.snapper.android.features.operations.processControlMode
import ch.snapper.android.features.live.LiveRefreshTarget
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.ui.NavStacks
import ch.snapper.android.ui.Route
import ch.snapper.android.ui.allowed
import ch.snapper.android.ui.isAllowed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D9 / G-40 gate matrix: one permission set per row, and what Home, the bar, More, the route allowed-set and the
 * action buttons must expose for it. Every row runs with role "admin", so a pass proves the gates read the token's
 * effective permissions and never the role.
 */
class CapabilitiesMatrixTest {
    private data class Row(
        val name: String,
        val permissions: Set<String>,
        val entries: Set<Route> = emptySet(),
        val tabs: Set<Route> = setOf(Route.HOME, Route.SETTINGS),
        val actions: Set<Capability> = emptySet(),
        val decide: Boolean = false,
        val delegate: String? = null,
        val wallet: String? = null,
    )

    private val strategyActions = setOf(Capability.STRATEGY_START, Capability.STRATEGY_STOP, Capability.STRATEGY_CONFIGURE)
    private val userActions = setOf(Capability.USER_CREATE, Capability.USER_UPDATE, Capability.USER_DELETE)

    private val rows = listOf(
        Row("nothing", emptySet()),
        Row("ai audit reader", setOf("read:ai_reviews"), entries = setOf(Route.AI_REVIEWS)),
        Row("ai decision without inbox identity", setOf("read:ai_reviews", "submit:ai_review_decision"),
            entries = setOf(Route.AI_REVIEWS), actions = setOf(Capability.AI_REVIEW_DECIDE)),
        Row("delegate inbox reader cannot decide: hidden like iOS", setOf("read:signals"), delegate = "d",
            tabs = setOf(Route.HOME, Route.SIGNALS, Route.SETTINGS), actions = setOf(Capability.STRATEGY_SIGNALS)),
        Row("delegate that can decide", setOf("read:signals", "submit:ai_review_decision"), delegate = "d",
            entries = setOf(Route.AI_REVIEWS), tabs = setOf(Route.HOME, Route.SIGNALS, Route.SETTINGS),
            actions = setOf(Capability.STRATEGY_SIGNALS, Capability.AI_REVIEW_DECIDE), decide = true),
        Row("decision permission without delegate identity", setOf("submit:ai_review_decision"),
            actions = setOf(Capability.AI_REVIEW_DECIDE)),
        Row("strategies reader", setOf("read:strategies"), entries = setOf(Route.STRATEGIES)),
        Row("strategies operator", setOf("read:strategies", "read:signals", "start:strategies", "stop:strategies", "configure:strategies"),
            entries = setOf(Route.STRATEGIES), tabs = setOf(Route.HOME, Route.SIGNALS, Route.SETTINGS),
            actions = strategyActions + Capability.STRATEGY_SIGNALS),
        Row("strategy commands without read", setOf("start:strategies", "stop:strategies"),
            actions = setOf(Capability.STRATEGY_START, Capability.STRATEGY_STOP)),
        Row("users reader", setOf("read:users"), entries = setOf(Route.USERS)),
        Row("users manager alone (OR rule)", setOf("manage:users"), entries = setOf(Route.USERS), actions = userActions),
        Row("system status alone opens Health, not Processes", setOf("read:system_status"), entries = setOf(Route.HEALTH)),
        Row("processes reader", setOf("read:processes"), entries = setOf(Route.PROCESSES)),
        Row("processes manager", setOf("read:processes", "manage:processes"), entries = setOf(Route.PROCESSES),
            actions = setOf(Capability.PROCESS_CONTROL)),
        Row("backtests without wallet", setOf("read:backtests")),
        Row("backtests with wallet", setOf("read:backtests"), wallet = "w", entries = setOf(Route.BACKTESTS)),
        Row("delegates reader", setOf("read:ai_integration"), entries = setOf(Route.DELEGATES)),
        Row("market reader", setOf("read:market_data"), entries = setOf(Route.MARKET)),
        Row("orders trader", setOf("read:orders", "create:orders", "cancel:orders"), tabs = setOf(Route.HOME, Route.ORDERS, Route.SETTINGS),
            actions = setOf(Capability.ORDER_CREATE, Capability.ORDER_CANCEL, Capability.POSITION_PROTECT)),
        Row("positions and alerts readers", setOf("read:positions", "read:notifications", "manage:self_account", "manage:desk_memberships"),
            tabs = setOf(Route.HOME, Route.POSITIONS, Route.ALERTS, Route.SETTINGS),
            actions = setOf(Capability.NOTIFICATION_DEFAULTS_EDIT, Capability.DESK_MANAGE)),
        Row("narrowed admin token", setOf("read:positions"), tabs = setOf(Route.HOME, Route.POSITIONS, Route.SETTINGS)),
    )

    private fun Row.user() = UserDto("u", "admin", "u-id", activeWalletPublicId = wallet, effectivePermissions = permissions.toList(), delegatePublicId = delegate)

    @Test fun everyRowExposesExactlyItsCardsTabsRoutesAndActions() {
        rows.forEach { row ->
            val user = row.user()
            val capabilities = Capabilities.of(user)
            val entries = Route.HOME_ENTRIES.filter { it.isAllowed(user) }.toSet()
            assertEquals(row.name, row.entries, entries)
            val visible = Route.TABS.filter { it.isAllowed(user) }
            assertEquals(row.name, row.tabs, visible.toSet())
            assertEquals(row.name, Route.overflow(visible).toSet() + Route.bar(visible) - Route.MORE, visible.toSet())
            val allowed = Route.allowed(user)
            Route.HOME_ENTRIES.forEach { assertEquals("${row.name}: ${it.name} route vs card", it in entries, it in allowed) }
            Route.TABS.forEach { assertEquals("${row.name}: ${it.name} route vs tab", it in visible, it in allowed) }
            assertEquals(row.name, row.actions, Capability.entries.filter(capabilities::allows).toSet())
            assertEquals(row.name, row.decide, capabilities.canDecideAiReview)
            val home = HomeGlanceReducer.derive(AppUiState(user = user))
            assertEquals("${row.name}: AI Reviews card", Route.AI_REVIEWS in entries, home.showAiReviews)
            assertEquals("${row.name}: pending badge", Route.AI_REVIEWS in entries && capabilities.canReadAiReviewInbox, home.showPendingAiCount)
            val identity = AiReviewIdentity(OrderScope.from(user), user.delegatePublicId)
            assertEquals("${row.name}: decision buttons", row.decide, identity.canDecide)
            val target = ConfiguredProcessDto("feed", true, true, "feed", "instance", false)
            assertEquals("${row.name}: process controls", Capability.PROCESS_CONTROL in row.actions,
                processControlMode(target, row.permissions) != ProcessControlMode.NONE)
        }
    }

    @Test fun eachSystemFeedAndLiveTargetLoadsUnderItsScreensFullGate() {
        rows.forEach { row ->
            val user = row.user()
            val capabilities = Capabilities.of(user)
            Route.entries.mapNotNull { route -> route.feed?.let { route to it } }.forEach { (route, feed) ->
                assertEquals("${row.name}: ${feed.name}", route.isAllowed(user), feed.isAllowed(capabilities))
            }
            assertEquals(row.name, SystemFeed.HEALTH.isAllowed(capabilities), SystemFeed.STATUS.isAllowed(capabilities))
            val screens = mapOf(
                LiveRefreshTarget.ORDERS to Route.ORDERS, LiveRefreshTarget.SIGNALS to Route.SIGNALS,
                LiveRefreshTarget.AI_REVIEWS to Route.AI_REVIEWS, LiveRefreshTarget.PROCESSES to Route.PROCESSES,
                LiveRefreshTarget.STRATEGIES to Route.STRATEGIES, LiveRefreshTarget.SYSTEM to Route.HEALTH,
            )
            assertEquals(LiveRefreshTarget.entries.toSet(), screens.keys)
            screens.forEach { (target, route) -> assertEquals("${row.name}: live ${target.name}", route.isAllowed(user), capabilities.allows(target)) }
        }
    }

    @Test fun revokingAnyScreensGatePrunesItFromEveryStack() {
        val everything = Permission::class.java.declaredFields.filter { it.type == String::class.java }
            .map { it.get(null) as String }.toSet()
        val full = UserDto("u", "admin", "u-id", activeWalletPublicId = "w", effectivePermissions = everything.toList(), delegatePublicId = "d")
        assertEquals(Route.entries.toSet(), Route.allowed(full))
        Route.entries.filter { it.surface.anyOf.isNotEmpty() }.forEach { route ->
            val inbox = if (route.surface == Surface.AI_REVIEWS) setOf(Permission.SUBMIT_AI_REVIEW_DECISION) else emptySet()
            val revoked = full.copy(effectivePermissions = (everything - route.surface.anyOf - inbox).toList(),
                activeWalletPublicId = full.activeWalletPublicId.takeUnless { route == Route.BACKTESTS })
            assertFalse("${route.name} must close without its gate", route.isAllowed(revoked))
            val opened = NavStacks().push(route)
            val fullVisible = Route.TABS.filter { it.isAllowed(full) }
            assertEquals(route, opened.normalized(Route.bar(fullVisible), Route.overflow(fullVisible), Route.allowed(full)).current)
            val visible = Route.TABS.filter { it.isAllowed(revoked) }
            val pruned = opened.normalized(Route.bar(visible), Route.overflow(visible), Route.allowed(revoked))
            assertEquals("${route.name} pruned from Home", Route.HOME, pruned.current)
            assertFalse(pruned.canPop)
        }
    }

    @Test fun restoredStackOnAnInactiveTabDropsARevokedRouteAndReselectingCannotReopenIt() {
        val full = UserDto("u", "admin", "u-id", activeWalletPublicId = "w",
            effectivePermissions = listOf("read:notifications", "read:ai_reviews", "read:processes", "read:positions"))
        val saved = NavStacks().push(Route.AI_REVIEWS).push(Route.PROCESSES).select(Route.ALERTS).push(Route.ALERT_DETAIL, "a")
        val restored = NavStacks.decode(saved.encode())
        assertEquals(saved, restored)
        val revoked = full.copy(effectivePermissions = full.effectivePermissions.orEmpty() - "read:ai_reviews")
        val visible = Route.TABS.filter { it.isAllowed(revoked) }
        val pruned = restored.normalized(Route.bar(visible), Route.overflow(visible), Route.allowed(revoked))
        assertEquals(Route.ALERTS, pruned.selected)
        assertEquals(listOf(Route.ALERTS, Route.ALERT_DETAIL), pruned.stack())
        assertEquals(listOf(Route.HOME), pruned.stack(Route.HOME))
        val home = pruned.select(Route.HOME)
        assertEquals(Route.HOME, home.current)
        assertFalse(home.canPop)
        assertEquals(Route.HOME, home.select(Route.HOME).current)
        val reencoded = NavStacks.decode(pruned.encode())
        assertTrue(reencoded.stacks.values.flatten().none { it.route == Route.AI_REVIEWS || it.route == Route.PROCESSES })
    }

    @Test fun narrowedTokenHidesWhatTheRoleWouldAllow() {
        val admin = UserDto("root", "admin", "u-id", activeWalletPublicId = "w", delegatePublicId = "d", effectivePermissions = listOf("read:positions"))
        assertTrue(Route.POSITIONS.isAllowed(admin))
        Route.HOME_ENTRIES.forEach { assertFalse(it.name, it.isAllowed(admin)) }
        assertTrue(Capability.entries.none(Capabilities.of(admin)::allows))
        assertFalse(Capabilities.of(admin).canDecideAiReview)
    }
}
