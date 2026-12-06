package ch.snapper.android.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.access.Surface
import ch.snapper.android.features.push.PushOpened
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Every screen the shell can show. The first seven are the iOS tab order (`MainTabView.swift`); [MORE] is the overflow
 * list; the rest are pushed onto a tab's stack. [title] names the top bar and the Home entry card, with the iOS
 * `navigationTitle` wording; [navLabel] names the bottom item or More row, with the iOS `tabs.*` wording.
 * A [walletScoped] screen shows the wallet picker in its top bar, except [HOME], which shows it inline like iOS.
 */
internal enum class Route(
    @param:StringRes val title: Int,
    @param:DrawableRes val icon: Int? = null,
    val surface: Surface = Surface.HOME,
    val walletScoped: Boolean = false,
    val feed: SystemFeed? = null,
    @param:StringRes val navLabel: Int = title,
) {
    HOME(R.string.home, R.drawable.ic_nav_home, walletScoped = true),
    POSITIONS(R.string.positions, R.drawable.ic_nav_positions, Surface.POSITIONS, walletScoped = true),
    ORDERS(R.string.orders_nav_title, R.drawable.ic_nav_orders, Surface.ORDERS, walletScoped = true, navLabel = R.string.orders),
    ALERTS(R.string.alerts_nav_title, R.drawable.ic_nav_alerts, Surface.ALERTS, navLabel = R.string.alerts),
    ACCOUNTS(R.string.venue_accounts_title, R.drawable.ic_nav_accounts, Surface.ACCOUNTS, walletScoped = true, navLabel = R.string.nav_accounts),
    SIGNALS(R.string.signals_title, R.drawable.ic_nav_signals, Surface.SIGNALS, walletScoped = true),
    SETTINGS(R.string.settings, R.drawable.ic_nav_settings, Surface.SETTINGS),
    MORE(R.string.nav_more, R.drawable.ic_nav_more),
    MARKET(R.string.market, surface = Surface.MARKET),
    HEALTH(R.string.system_health, surface = Surface.HEALTH, feed = SystemFeed.HEALTH),
    BACKTESTS(R.string.system_backtests, surface = Surface.BACKTESTS, feed = SystemFeed.BACKTESTS),
    PROCESSES(R.string.process_title, surface = Surface.PROCESSES),
    AI_REVIEWS(R.string.ai_reviews_nav_title, surface = Surface.AI_REVIEWS),
    STRATEGIES(R.string.system_strategies, surface = Surface.STRATEGIES, feed = SystemFeed.STRATEGIES),
    USERS(R.string.system_users, surface = Surface.USERS, feed = SystemFeed.USERS),
    DELEGATES(R.string.system_delegates, surface = Surface.DELEGATES, feed = SystemFeed.DELEGATES),
    DESKS(R.string.desk_nav_title, surface = Surface.DESKS),
    NOTIFICATIONS(R.string.notification_preferences_nav_title, surface = Surface.NOTIFICATION_PREFERENCES),
    /** iOS `AlertDetailView`, pushed on the Alerts stack and keyed by the alert public id; gated like [ALERTS]. */
    ALERT_DETAIL(R.string.alerts_detail_navtitle, surface = Surface.ALERTS);

    val tag: String get() = name.lowercase()

    companion object {
        val TABS = listOf(HOME, POSITIONS, ORDERS, ALERTS, ACCOUNTS, SIGNALS, SETTINGS)
        /** Screens that draw their own iOS loading, error and empty states instead of the shell's banner. */
        val ALERT_SCREENS = setOf(ALERTS, ALERT_DETAIL)
        /** iOS `HomeView.swift` entry order. */
        val HOME_ENTRIES = listOf(MARKET, HEALTH, BACKTESTS, PROCESSES, AI_REVIEWS, STRATEGIES, USERS, DELEGATES)
        private const val MAX_BAR_ITEMS = 5

        /** Bottom bar items: all visible tabs, or the first four plus [MORE] when more than five are visible, as on iPhone. */
        fun bar(visible: List<Route>): List<Route> = if (visible.size > MAX_BAR_ITEMS) visible.take(MAX_BAR_ITEMS - 1) + MORE else visible

        /** Tabs listed by the [MORE] screen. */
        fun overflow(visible: List<Route>): List<Route> = if (visible.size > MAX_BAR_ITEMS) visible.drop(MAX_BAR_ITEMS - 1) else emptyList()
    }
}

/**
 * The one gate of a screen, read from the [Capabilities] table: the Home entry card, the bar item or More row and the
 * route allowed-set all call this, so a screen is shown, listed and openable under exactly the same permissions.
 */
internal fun Route.isAllowed(user: UserDto?): Boolean = Capabilities.of(user).allows(surface)

/** Every screen [user] may open; [NavSession.normalized] prunes any stack entry outside it. */
internal fun Route.Companion.allowed(user: UserDto?): Set<Route> = Route.entries.filter { it.isAllowed(user) }.toSet()

/**
 * One screen on a stack. [id] is unique per pushed entry, so its saved scroll state never leaks to a later push. [key]
 * names the record a detail screen shows, such as the alert public id of [Route.ALERT_DETAIL].
 */
internal data class NavEntry(val route: Route, val id: Long, val key: String? = null)

/**
 * Per-tab back stacks, kept free of Compose so it can be unit tested and saved as a string. Each stack starts with its
 * tab's root entry; a missing stack means the tab shows its root. Pushed entries take ids from [nextId], which only grows.
 */
internal data class NavStacks(
    val selected: Route = Route.HOME,
    val stacks: Map<Route, List<NavEntry>> = emptyMap(),
    val nextId: Long = 1,
    val tabs: Set<Route> = Route.TABS.toSet() + Route.MORE,
) {
    fun entries(tab: Route = selected): List<NavEntry> = stacks[tab]?.takeIf { it.firstOrNull() == root(tab) } ?: listOf(root(tab))

    fun stack(tab: Route = selected): List<Route> = entries(tab).map { it.route }

    val currentEntry: NavEntry get() = entries().last()

    val current: Route get() = currentEntry.route

    val canPop: Boolean get() = entries().size > 1

    /**
     * Ids still reachable: the roots of the tabs on the bar ([tabs], set by [normalized]) and the entries on their stacks.
     * A tab that leaves the bar loses its root's id, so its scroll state is dropped and it reopens at the top.
     */
    val liveIds: Set<Long> get() = tabs.map { root(it).id }.toSet() + stacks.filterKeys { it in tabs }.values.flatten().map { it.id }

    /** Selecting the current tab again pops it to its root, like iOS. */
    fun select(tab: Route): NavStacks = if (tab == selected) copy(stacks = stacks - tab) else copy(selected = tab)

    fun push(route: Route, key: String? = null): NavStacks = if (route == current && key == currentEntry.key) this else copy(
        stacks = stacks + (selected to entries() + NavEntry(route, nextId, key)),
        nextId = nextId + 1,
    )

    /** Opens the Alert Detail of [publicId] on top of the Alerts root, the target of an `/alerts/<id>` deep link. */
    fun showAlert(publicId: String): NavStacks = copy(selected = Route.ALERTS, stacks = stacks - Route.ALERTS).push(Route.ALERT_DETAIL, publicId)

    fun pop(): NavStacks = if (canPop) copy(stacks = stacks + (selected to entries().dropLast(1))) else this

    /**
     * Routes a notification tap like iOS `MainTabView.consumePendingDeepLink`: [showAlert] for the tapped alert when it
     * is still waiting to be routed, was opened for the signed-in [user] on [backendUrl], and [user] may read alerts
     * (`read:notifications`, the [Route.ALERTS] gate). Anything else leaves the stacks as they are, so a tap that belongs
     * to another account, or to a screen this session may not open, never opens it.
     */
    fun openPushed(opened: PushOpened?, user: UserDto?, backendUrl: String): NavStacks =
        if (opened != null && !opened.routed && opened.belongsTo(user, backendUrl) && Route.ALERT_DETAIL.isAllowed(user)) {
            showAlert(opened.alert.publicId)
        } else {
            this
        }

    /**
     * Drops tabs that left the bar and cuts each stack at its first screen the session may no longer open. A tab opened
     * under [Route.MORE] that is no longer in [overflow] is re-homed: More resets to its list, the tab takes along the
     * stack it built there ([returnedFromMore]), and, if More was showing, the tab is selected directly when it moved
     * onto the bar. The reverse follows iOS too: a selected tab that moves
     * from the bar into [overflow] stays selected under More, its stack (and so its scroll state) carried over.
     */
    fun normalized(bar: List<Route>, overflow: List<Route>, allowed: Set<Route>): NavStacks {
        val moreTab = stack(Route.MORE).getOrNull(1)
        val rehome = moreTab != null && moreTab !in overflow
        val wanted = if (rehome && selected == Route.MORE && moreTab in bar) moreTab else selected
        val kept = if (rehome && moreTab != null) stacks - Route.MORE + (moreTab to returnedFromMore(moreTab)) else stacks
        val intoMore = wanted !in bar && wanted in overflow && Route.MORE in bar
        val moved = if (intoMore) kept + (Route.MORE to listOf(root(Route.MORE)) + entries(wanted)) else kept
        return copy(
            selected = if (intoMore) Route.MORE else if (wanted in bar) wanted else bar.firstOrNull() ?: Route.HOME,
            stacks = moved.filterKeys { it in bar }.mapValues { (_, stack) -> stack.takeWhile { it.route in allowed } },
            tabs = bar.toSet(),
        )
    }

    /**
     * The stack [tab] built under More, re-rooted on its own tab: a tab carried into More already starts with its root;
     * one opened from the More list starts with that pushed entry, which its root replaces. Every entry above it keeps
     * its id, so the current screen and its scroll state survive the return.
     */
    private fun returnedFromMore(tab: Route): List<NavEntry> {
        val built = entries(Route.MORE).drop(1)
        return if (built.firstOrNull() == root(tab)) built else listOf(root(tab)) + built.drop(1)
    }

    fun encode(): String = (listOf(selected.name, nextId.toString()) +
        stacks.values.map { stack -> stack.joinToString(",", transform = ::encodeEntry) }).joinToString(";")

    companion object {
        /** Tab roots use fixed negative ids, so pushed ids never collide with them. */
        fun root(tab: Route): NavEntry = NavEntry(tab, -(tab.ordinal + 1L))

        fun decode(raw: String): NavStacks {
            val parts = raw.split(";")
            val stacks = parts.drop(2).map { part -> part.split(",").map(::entryOf).takeWhile { it != null }.filterNotNull() }
                .filter { it.isNotEmpty() }
            val nextId = maxOf(parts.getOrNull(1)?.toLongOrNull() ?: 1, (stacks.flatten().maxOfOrNull { it.id } ?: 0) + 1)
            return NavStacks(routeOf(parts.first()) ?: Route.HOME, stacks.associateBy { it.first().route }, nextId)
        }

        /** `ROUTE:id`, plus `:key` URL-encoded so a key never contains the `,` `;` `:` separators. */
        private fun encodeEntry(entry: NavEntry): String =
            "${entry.route.name}:${entry.id}" + entry.key?.let { ":" + URLEncoder.encode(it, Charsets.UTF_8.name()) }.orEmpty()

        private fun entryOf(raw: String): NavEntry? {
            val route = routeOf(raw.substringBefore(":")) ?: return null
            val parts = raw.split(":", limit = 3)
            val encodedKey = parts.getOrNull(2)
            /* A malformed escape in a restored key drops that entry (and, via takeWhile, the rest of its stack). */
            val key = encodedKey?.let { runCatching { URLDecoder.decode(it, Charsets.UTF_8.name()) }.getOrNull() ?: return null }
            return parts.getOrNull(1)?.toLongOrNull()?.let { NavEntry(route, it, key) }
        }

        private fun routeOf(name: String): Route? = Route.entries.firstOrNull { it.name == name }
    }
}

/**
 * Everything the shell saves for one signed-in [identity]. Restoring or composing under another identity discards it, so
 * a different user or backend always starts from fresh roots.
 */
internal data class NavSession(val identity: String, val nav: NavStacks = NavStacks(), val timeline: Boolean = false) {
    fun forIdentity(current: String): NavSession = if (identity == current) this else NavSession(current)

    /** Prunes the stacks against the [visible] tabs and [allowed] screens; the Timeline segment resets with Positions. */
    fun normalized(visible: List<Route>, allowed: Set<Route>): NavSession {
        val bar = Route.bar(visible)
        return copy(nav = nav.normalized(bar, Route.overflow(visible), allowed), timeline = timeline && Route.POSITIONS in bar)
    }

    /** Scroll-state key of the screen on top of the selected stack. */
    val listKey: String get() = listKey(nav.currentEntry.id, nav.current == Route.POSITIONS && timeline)

    fun listKey(id: Long, timeline: Boolean): String = "$identity|$id|$timeline"

    /** Whether a saved scroll-state [key] still belongs to an entry of this session. */
    fun isLive(key: String): Boolean {
        val id = key.substringBeforeLast("|").substringAfterLast("|").toLongOrNull()
        return key.startsWith("$identity|") && id != null && id in nav.liveIds
    }

    fun encode(): List<String> = listOf(identity, nav.encode(), timeline.toString())

    companion object {
        fun decode(saved: List<String>): NavSession = NavSession(saved[0], NavStacks.decode(saved[1]), saved[2].toBoolean())
    }
}

/** Whether this tap was opened for [user] acting through the same delegate on [backendUrl]. */
internal fun PushOpened.belongsTo(user: UserDto?, backendUrl: String): Boolean =
    user != null && actorPublicId == user.publicId && delegatePublicId == user.delegatePublicId && backend == backendUrl

/**
 * The acting identity that saved navigation belongs to: the user and the delegate it acts as, on one backend. A change
 * in any of them starts navigation from fresh roots. Switching desk (primary operator) or wallet is a scope change
 * within the same identity: like on master, the open screen stays and reloads for the new scope.
 */
internal fun navIdentity(user: UserDto?, backendUrl: String): String =
    listOf(user?.publicId, user?.delegatePublicId, backendUrl).joinToString("|") { it.orEmpty() }

/** What the shell shows: the restoring view, the login, or the signed-in session. */
internal enum class ShellPhase { RESTORING, LOGIN, SESSION }

/**
 * The login is shown only once the session is really gone: never while it restores, and never while a restore that
 * could not reach the backend is pending a retry (#46).
 */
internal fun shellPhase(state: AppUiState): ShellPhase = when {
    state.isRestoring -> ShellPhase.RESTORING
    state.user != null -> ShellPhase.SESSION
    state.restorePending -> ShellPhase.RESTORING
    else -> ShellPhase.LOGIN
}

/**
 * The saved navigation the shell keeps in [phase]: all of it while the session restores or runs (a different identity is
 * still discarded by [NavSession.forIdentity]), none of it once the login shows, so a later sign-in starts from roots.
 */
internal fun NavSession.keptIn(phase: ShellPhase): NavSession = if (phase == ShellPhase.LOGIN) NavSession("") else this

/** What a detail screen shows while its data is resolved; [NONE] renders nothing. */
internal enum class DetailPhase { NONE, LOADING, FAILED, EMPTY, READY }

/** Whether the session or its snapshot is still being resolved, so a detail without its data may keep spinning. */
internal fun AppUiState.settling(): Boolean = isLoading || isRestoring || restorePending

/**
 * The alert Alert Detail shows: the snapshot's, else the one a notification tap opened for this same session (#64), so a
 * pushed alert shows at once even while a restore is still settling or has failed. Another actor's tap never shows.
 */
internal fun alertDetailTarget(state: AppUiState, publicId: String?): AlertDto? =
    state.snapshot?.alerts?.firstOrNull { it.publicId == publicId }
        ?: state.push.opened?.takeIf { it.alert.publicId == publicId && it.belongsTo(state.user, state.backendUrl) }?.alert

/**
 * Alert Detail: the alert once found; loading only while the session or snapshot is still [settling]; not-found
 * ([EMPTY]) only when a loaded snapshot lacks it. A load that settled without a snapshot, failed or silently skipped,
 * is [FAILED] with Retry, never an endless spinner or a false not-found (#63 review).
 */
internal fun alertDetailPhase(state: AppUiState, publicId: String?): DetailPhase = when {
    alertDetailTarget(state, publicId) != null -> DetailPhase.READY
    state.settling() -> DetailPhase.LOADING
    state.snapshot != null -> DetailPhase.EMPTY
    else -> DetailPhase.FAILED
}

/**
 * A System detail feed: before the first refresh of a restored screen its permissions are not known yet, which shows
 * loading rather than nothing until that refresh finds no session to read them from ([SystemState.unavailable]), which
 * fails with Retry. Once known, a feed they do not grant renders nothing. An empty list counts as no value.
 */
internal fun systemDetailPhase(feed: SystemFeed, system: SystemState, state: SystemFeedState<*>): DetailPhase {
    val permissions = system.permissions
    val value = state.value?.takeUnless { it is Collection<*> && it.isEmpty() }
    return when {
        permissions.isEmpty() -> if (system.unavailable) DetailPhase.FAILED else DetailPhase.LOADING
        !feed.isGranted(permissions) -> DetailPhase.NONE
        value != null -> DetailPhase.READY
        state.isLoading -> DetailPhase.LOADING
        state.error != null -> DetailPhase.FAILED
        else -> DetailPhase.EMPTY
    }
}
