package ch.snapper.android.ui

import ch.snapper.android.features.access.Capabilities
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.features.records.OrderSegment

private val NavSessionSaver = Saver<NavSession, List<String>>(save = { ArrayList(it.encode()) }, restore = NavSession::decode)

@Composable
fun SnapperApp(state: AppUiState, actions: AppActions) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            val top = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
            if (state.cancelCleared) {
                Surface(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                    tonalElevation = 2.dp) { CancelClearedNotice(actions.orders) }
            }
            Box(Modifier.weight(1f).then(if (state.cancelCleared) Modifier.consumeWindowInsets(top) else Modifier)) {
                ShellContent(state, actions)
            }
        }
    }
}

/**
 * Picks the shell's view by [shellPhase] and owns the saved navigation across all of them. The stacks and their scroll
 * states are hoisted here, above the phase switch, so a restored stack (pushed details included) is held while the
 * session restores and handed to [AuthenticatedSession] intact; they are discarded only when the login shows (#46).
 */
@Composable
private fun ShellContent(state: AppUiState, actions: AppActions) {
    val phase = shellPhase(state)
    var saved by rememberSaveable(stateSaver = NavSessionSaver) { mutableStateOf(NavSession("")) }
    val lists = rememberSaveableStateHolder()
    var listKeys by rememberSaveable { mutableStateOf("") }
    val kept = saved.keptIn(phase)
    if (kept != saved || (phase == ShellPhase.LOGIN && listKeys.isNotEmpty())) SideEffect {
        listKeys.split("\n").filter { it.isNotEmpty() }.forEach(lists::removeState)
        listKeys = ""
        saved = kept
    }
    when (phase) {
        ShellPhase.RESTORING -> RestoringView(state, actions)
        ShellPhase.LOGIN -> LoginScreen(state, actions)
        ShellPhase.SESSION -> AuthenticatedSession(state, actions, SavedNav(saved, { saved = it }, lists, { listKeys }) { listKeys = it })
    }
}

/** The restoring spinner; a restore that could not reach the backend offers Retry and the way to the login instead. */
@Composable
private fun RestoringView(state: AppUiState, actions: AppActions) {
    Column(Modifier.padding(32.dp).testTag("shell.restoring"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val error = state.error?.takeIf { state.restorePending && !state.isLoading }
        if (error == null) {
            CircularProgressIndicator()
            Text(stringResource(R.string.loading))
        } else {
            ErrorCard(error, actions.refresh)
            TextButton(onClick = actions.clearError, modifier = Modifier.testTag("shell.restoring.signIn")) {
                Text(stringResource(R.string.sign_in))
            }
        }
    }
}

/** The navigation state [ShellContent] keeps for [AuthenticatedSession]. */
private class SavedNav(
    val session: NavSession,
    val onSession: (NavSession) -> Unit,
    val lists: SaveableStateHolder,
    val listKeys: () -> String,
    val onListKeys: (String) -> Unit,
)

/**
 * Owns navigation for one signed-in session. The language gate swaps [AuthenticatedApp] out while a wallet switch
 * re-syncs the account language, so the per-tab stacks, the Positions segment and the per-entry scroll states are kept
 * above it, in [ShellContent]. The saved [NavSession] carries the identity it belongs to and is discarded under any
 * other identity, also after a restore. It is normalized against the current permissions and written back, so revoked
 * screens are pruned for good, and every scroll state whose entry left the stacks is removed after each change.
 */
@Composable
private fun AuthenticatedSession(state: AppUiState, actions: AppActions, nav: SavedNav) {
    val identity = navIdentity(state.user, state.backendUrl)
    val visible = Route.TABS.filter { it.isAllowed(state.user) }
    val session = nav.session.forIdentity(identity).normalized(visible, Route.allowed(state.user))
    if (session != nav.session) SideEffect { nav.onSession(session) }
    val lists = nav.lists
    LaunchedEffect(session) {
        val keys = nav.listKeys().split("\n").filter { it.isNotEmpty() }
        keys.filterNot(session::isLive).forEach(lists::removeState)
        nav.onListKeys((keys.filter(session::isLive) + session.listKey).distinct().joinToString("\n"))
    }
    if (state.accountLanguageReady) {
        AuthenticatedApp(state, actions, session, nav.onSession, lists)
    } else {
        Column(Modifier.padding(32.dp).testTag("accountLanguage.preparing")) {
            CircularProgressIndicator()
            Text(stringResource(R.string.account_language_syncing))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthenticatedApp(
    state: AppUiState,
    actions: AppActions,
    session: NavSession,
    onSession: (NavSession) -> Unit,
    lists: SaveableStateHolder,
) {
    val nav = session.nav
    val timeline = session.timeline
    val onNav: (NavStacks) -> Unit = { onSession(session.copy(nav = it)) }
    val onTimeline: (Boolean) -> Unit = { onSession(session.copy(timeline = it)) }
    val user = state.user
    val visible = Route.TABS.filter { it.isAllowed(user) }
    val bar = Route.bar(visible)
    val current = nav.current
    val showPnl = current == Route.POSITIONS && timeline
    val sessionScope = user?.let { Triple(OrderScope.from(it), it.primaryOperatorPublicId, it.delegatePublicId) }
    val focusedAlert = state.push.alert?.takeIf { Route.ALERTS in bar }
    val pop = { onNav(nav.pop()) }
    LaunchedEffect(focusedAlert?.publicId, sessionScope, state.backendUrl) {
        if (focusedAlert != null) onNav(nav.copy(selected = Route.ALERTS, stacks = nav.stacks - Route.ALERTS))
    }
    BackHandler(enabled = current == Route.ALERTS && focusedAlert != null, onBack = actions.push.dismissAlert)
    BackHandler(enabled = nav.canPop, onBack = pop)
    val pnlWallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user?.activeWalletPublicId }
    LaunchedEffect(current, showPnl, state.backendUrl, sessionScope, if (showPnl) pnlWallet else null) {
        when (current) {
            Route.HOME -> actions.loadHome()
            Route.POSITIONS -> if (showPnl) actions.pnl.refresh()
            Route.ORDERS -> if (state.records.segment == OrderSegment.FILLS) actions.records.refreshExecutions()
            Route.MARKET -> actions.loadCatalog()
            Route.DESKS -> actions.desks.reload()
            Route.NOTIFICATIONS -> actions.notificationDefaults.refresh()
            Route.SIGNALS -> actions.signals.refresh()
            Route.PROCESSES -> actions.loadProcesses()
            Route.AI_REVIEWS -> actions.loadAiReviews()
            else -> current.feed?.takeIf { it.isAllowed(Capabilities.of(user)) }?.let(actions.system::refresh)
        }
    }
    DisposableEffect(current, state.backendUrl, sessionScope) {
        actions.homeVisible(current == Route.HOME)
        actions.venueAccountsVisible(current == Route.ACCOUNTS)
        actions.marketVisible(current == Route.MARKET)
        onDispose { actions.homeVisible(false); actions.venueAccountsVisible(false); actions.marketVisible(false) }
    }
    LaunchedEffect(current, state.backendUrl, sessionScope, state.marketCatalog.exchange,
        state.marketCatalog.instrument, state.marketCatalog.timeframe, state.marketCatalog.canLoad) {
        val catalog = state.marketCatalog
        if (current == Route.MARKET && catalog.canLoad) actions.selectMarket(catalog.exchange, catalog.instrument, catalog.timeframe)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopAppBar(
            title = { Text(stringResource(current.title), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("nav.title")) },
            navigationIcon = {
                if (nav.canPop) IconButton(onClick = pop, modifier = Modifier.testTag("nav.back")) {
                    Icon(painterResource(R.drawable.ic_nav_back), stringResource(R.string.nav_back))
                }
            },
            actions = {
                if (current.walletScoped && current != Route.HOME) WalletSelector(state, actions)
                if (current == Route.ORDERS) NewOrderButton(state, actions.orders)
            },
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        if (current == Route.POSITIONS) PositionsSegments(timeline, onTimeline)
        if (current == Route.ORDERS) OrdersSegments(state.records.segment, actions.records.selectSegment)
        state.orders.unresolved?.takeIf { user != null }?.let {
            Surface(tonalElevation = 2.dp) { UnresolvedCreateNotice(it, state.orders, actions.orders, state.isLoading) }
        }
        Box(Modifier.weight(1f)) { lists.SaveableStateProvider(session.listKey) {
            val listState = rememberLazyListState()
            LaunchedEffect(focusedAlert?.publicId, sessionScope, state.backendUrl) { if (focusedAlert != null) listState.scrollToItem(0) }
            LazyColumn(Modifier.fillMaxSize().padding(16.dp).testTag("nav.list"), state = listState, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val ownStatus = (current == Route.POSITIONS && !timeline) || current == Route.ORDERS || current in Route.ALERT_SCREENS
                if ((state.isLoading || state.error != null) && !ownStatus) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            state.error?.let { ErrorCard(it, actions.refresh) }
                        }
                    }
                }
                routeContent(current, state, actions, RouteContext(Route.overflow(visible), timeline, focusedAlert, nav.currentEntry.key) { route, key ->
                    onNav(nav.push(route, key))
                })
                if (current == Route.HOME) {
                    item { OutlinedButton(onClick = actions.refresh, enabled = !state.isLoading, modifier = Modifier.testTag("dashboard.refresh")) {
                        Text(stringResource(R.string.refresh))
                    } }
                }
            }
        } }
        NavigationBar(windowInsets = WindowInsets(0)) {
            bar.forEach { tab ->
                NavigationBarItem(
                    selected = tab == nav.selected,
                    enabled = !state.orders.isSubmitting,
                    onClick = {
                        if (focusedAlert != null && tab != Route.ALERTS) actions.push.dismissAlert()
                        onNav(nav.select(tab))
                    },
                    icon = { tab.icon?.let { Icon(painterResource(it), contentDescription = null) } },
                    label = { Text(stringResource(tab.navLabel), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.testTag("nav.${tab.tag}"),
                )
            }
        }
    }
    OrderDialogs(state, actions.orders)
    PositionActionDialogs(state.positionActions, actions.positionActions, actions.refresh)
    AiReviewConfirmation(state.aiReviews, actions.aiReviews)
}

private class RouteContext(
    val overflow: List<Route>,
    val timeline: Boolean,
    val focusedAlert: AlertDto?,
    val key: String?,
    val push: (Route, String?) -> Unit,
) {
    val open: (Route) -> Unit = { push(it, null) }
}

private fun LazyListScope.routeContent(current: Route, state: AppUiState, actions: AppActions, context: RouteContext) {
    when (current) {
        Route.HOME -> item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { HomeScreen(state, actions, context.open) } }
        Route.POSITIONS -> if (context.timeline) item { PnlTimelineScreen(state.pnl, actions.pnl) } else positionsScreen(state, actions)
        Route.ORDERS -> ordersScreen(state, actions.orders, state.records, actions.records, actions.refresh)
        Route.ALERTS -> alertsScreen(state, { context.push(Route.ALERT_DETAIL, it.publicId) }, actions.refresh, context.focusedAlert, actions.push.dismissAlert)
        Route.ALERT_DETAIL -> alertDetailScreen(state, context.key, actions.refresh)
        Route.ACCOUNTS -> venueAccountsScreen(state.venueAccounts, actions.refreshVenueAccounts)
        Route.SIGNALS -> signalsScreen(state.signals, actions.signals)
        Route.SETTINGS -> item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { SettingsScreen(state, actions, context.open) } }
        Route.MORE -> item {
            Column { context.overflow.forEach { tab -> NavRow(tab.navLabel, "more.${tab.tag}", tab.icon) { context.open(tab) } } }
        }
        Route.MARKET -> marketScreen(state.market, actions.loadMarket, state.marketCatalog, actions.marketCatalog,
            state.marketContext, actions.marketContext, state.marketDiagnostics, actions.marketDiagnostics)
        Route.HEALTH -> healthScreen(state.system, actions.system)
        Route.BACKTESTS -> backtestsScreen(state.system, actions.system)
        Route.STRATEGIES -> strategiesScreen(state.system, actions.system)
        Route.USERS -> usersScreen(state.system, actions.system)
        Route.DELEGATES -> delegatesScreen(state.system, actions.system)
        Route.PROCESSES -> processesScreen(state.processes, actions.processes)
        Route.AI_REVIEWS -> aiReviewsScreen(state.aiReviews, actions.aiReviews)
        Route.DESKS -> item { DeskScreen(state.desks, actions.desks) }
        Route.NOTIFICATIONS -> notificationDefaultsScreen(state.notificationDefaults, actions.notificationDefaults)
    }
}

@Composable
private fun PositionsSegments(timeline: Boolean, onTimeline: (Boolean) -> Unit) {
    val segments = listOf(false to R.string.positions_view_current, true to R.string.positions_view_timeline)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("positions.segments")) {
        segments.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = timeline == value,
                onClick = { onTimeline(value) },
                shape = SegmentedButtonDefaults.itemShape(index, segments.size),
                icon = {},
                label = { Text(stringResource(label), maxLines = 1) },
                modifier = Modifier.testTag(if (value) "positions.segment.timeline" else "positions.segment.current"),
            )
        }
    }
}

/** A drill-down row: optional leading icon, label and a trailing chevron, as in iOS lists. */
@Composable
internal fun NavRow(label: Int, tag: String, icon: Int? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let { Icon(painterResource(it), contentDescription = null) }
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null)
    }
}
