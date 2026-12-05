package ch.snapper.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.BuildConfig
import ch.snapper.android.data.OrderScope
import ch.snapper.android.features.records.OrderSegment
import ch.snapper.android.features.system.SystemFeed

private const val POSITIONS_READ_PERMISSION = "read:positions"

private enum class Destination(val label: Int, val permission: String? = null, val walletScoped: Boolean = false) {
    HOME(R.string.home, walletScoped = true),
    POSITIONS(R.string.positions, POSITIONS_READ_PERMISSION, walletScoped = true),
    ORDERS(R.string.orders, "read:orders", walletScoped = true),
    ALERTS(R.string.alerts, "read:notifications"),
    MARKET(R.string.market, "read:market_data"),
    SYSTEM(R.string.system_tools),
    ACCOUNTS(R.string.venue_accounts_title, "read:account_state", walletScoped = true),
    SIGNALS(R.string.signals_title, "read:signals", walletScoped = true),
    PNL(R.string.positions_timeline_chart_title, POSITIONS_READ_PERMISSION, walletScoped = true),
    DESKS(R.string.desk_nav_title),
    PROCESSES(R.string.process_title), AI_REVIEWS(R.string.ai_reviews_decisions_title),
    NOTIFICATIONS(R.string.notification_defaults_title), SETTINGS(R.string.settings)
}

@Composable
fun SnapperApp(state: AppUiState, actions: AppActions) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            state.isRestoring -> Column(Modifier.padding(32.dp)) { CircularProgressIndicator(); Text(stringResource(R.string.loading)) }
            state.user == null -> LoginScreen(state, actions)
            else -> AuthenticatedSession(state, actions)
        }
    }
}

/**
 * Owns navigation for one signed-in session. The language gate swaps [AuthenticatedApp] out while a wallet switch
 * re-syncs the account language, so the selected tab lives here to survive that. It is dropped on logout.
 */
@Composable
private fun AuthenticatedSession(state: AppUiState, actions: AppActions) {
    var selected by rememberSaveable { mutableStateOf(Destination.HOME.name) }
    if (state.accountLanguageReady) {
        AuthenticatedApp(state, actions, selected) { selected = it }
    } else {
        Column(Modifier.padding(32.dp).testTag("accountLanguage.preparing")) {
            CircularProgressIndicator()
            Text(stringResource(R.string.account_language_syncing))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AuthenticatedApp(state: AppUiState, actions: AppActions, selected: String, onSelect: (String) -> Unit) {
    val permissions = state.user?.effectivePermissions.orEmpty().toSet()
    val destinations = Destination.entries.filter {
        when (it) {
            Destination.SYSTEM -> SystemFeed.entries.any { feed -> feed.isAllowed(permissions) }
            Destination.PROCESSES -> "read:system_status" in permissions || "read:processes" in permissions
            Destination.AI_REVIEWS -> "read:ai_reviews" in permissions ||
                (!state.user?.delegatePublicId.isNullOrBlank() && "read:signals" in permissions)
            else -> it.permission == null || it.permission in permissions
        }
    }
    val current = destinations.firstOrNull { it.name == selected } ?: Destination.HOME
    val sessionScope = state.user?.let { Triple(OrderScope.from(it), it.primaryOperatorPublicId, it.delegatePublicId) }
    val focusedAlert = state.push.alert?.takeIf { Destination.ALERTS in destinations }
    val listState = rememberLazyListState()
    LaunchedEffect(focusedAlert?.publicId, sessionScope, state.backendUrl) {
        if (focusedAlert != null) {
            onSelect(Destination.ALERTS.name)
            listState.scrollToItem(0)
        }
    }
    BackHandler(enabled = current == Destination.ALERTS && focusedAlert != null, onBack = actions.push.dismissAlert)
    val pnlWallet = state.snapshot?.wallets?.firstOrNull { it.publicId == state.user?.activeWalletPublicId }
    LaunchedEffect(current, state.backendUrl, sessionScope, if (current == Destination.PNL) pnlWallet else null) {
        when (current) {
            Destination.HOME -> actions.loadHome()
            Destination.ORDERS -> if (state.records.segment == OrderSegment.FILLS) actions.records.refreshExecutions()
            Destination.MARKET -> actions.loadCatalog()
            Destination.DESKS -> actions.desks.reload()
            Destination.NOTIFICATIONS -> actions.notificationDefaults.refresh()
            Destination.SYSTEM -> SystemFeed.entries.filter { it.isAllowed(permissions) }.forEach(actions.system::refresh)
            Destination.SIGNALS -> actions.signals.refresh()
            Destination.PNL -> actions.pnl.refresh()
            Destination.PROCESSES -> actions.loadProcesses()
            Destination.AI_REVIEWS -> actions.loadAiReviews()
            else -> Unit
        }
    }
    DisposableEffect(current, state.backendUrl, sessionScope) {
        actions.homeVisible(current == Destination.HOME)
        actions.venueAccountsVisible(current == Destination.ACCOUNTS)
        actions.marketVisible(current == Destination.MARKET)
        onDispose { actions.homeVisible(false); actions.venueAccountsVisible(false); actions.marketVisible(false) }
    }
    LaunchedEffect(current, state.backendUrl, sessionScope, state.marketCatalog.exchange,
        state.marketCatalog.instrument, state.marketCatalog.timeframe, state.marketCatalog.canLoad) {
        val catalog = state.marketCatalog
        if (current == Destination.MARKET && catalog.canLoad) actions.selectMarket(catalog.exchange, catalog.instrument, catalog.timeframe)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopAppBar(
            title = { Text(stringResource(current.label), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            actions = { if (current.walletScoped) WalletSelector(state, actions) },
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        )
        PrimaryScrollableTabRow(selectedTabIndex = destinations.indexOf(current), edgePadding = 0.dp) {
            destinations.forEach { destination ->
                Tab(selected = destination == current, onClick = {
                    if (focusedAlert != null && destination != Destination.ALERTS) actions.push.dismissAlert()
                    onSelect(destination.name)
                },
                    modifier = Modifier.testTag("nav.${destination.name.lowercase()}"),
                    text = { Text(stringResource(destination.label)) })
            }
        }
        LazyColumn(Modifier.weight(1f).padding(16.dp), state = listState, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (state.isLoading || state.error != null) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        state.error?.let { ErrorCard(it, actions.refresh) }
                    }
                }
            }
            when (current) {
                Destination.HOME -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        HomeScreen(state, actions) { onSelect(Destination.AI_REVIEWS.name) }
                    }
                }
                Destination.POSITIONS -> positionsScreen(state, actions)
                Destination.ORDERS -> ordersScreen(state, actions.orders, state.records, actions.records)
                Destination.ALERTS -> alertsScreen(state, focusedAlert, actions.push.dismissAlert)
                Destination.MARKET -> {
                    marketScreen(state.market, actions.loadMarket, state.marketCatalog, actions.marketCatalog)
                    item { MarketContextContent(state.marketContext, actions.marketContext) }
                    item { MarketDiagnosticsContent(state.marketDiagnostics, actions.marketDiagnostics) }
                }
                Destination.SYSTEM -> systemScreen(state.system, actions.system)
                Destination.SIGNALS -> signalsScreen(state.signals, actions.signals)
                Destination.ACCOUNTS -> venueAccountsScreen(state.venueAccounts, actions.refreshVenueAccounts)
                Destination.PNL -> item { PnlTimelineScreen(state.pnl, actions.pnl) }
                Destination.PROCESSES -> processesScreen(state.processes, actions.processes)
                Destination.AI_REVIEWS -> aiReviewsScreen(state.aiReviews, actions.aiReviews)
                Destination.DESKS -> item { DeskScreen(state.desks, actions.desks) }
                Destination.NOTIFICATIONS -> notificationDefaultsScreen(state.notificationDefaults, actions.notificationDefaults)
                Destination.SETTINGS -> item { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { SettingsScreen(state, actions) } }
            }
            if (current in setOf(Destination.HOME, Destination.POSITIONS, Destination.ORDERS) ||
                (current == Destination.ALERTS && focusedAlert == null)
            ) {
                item { OutlinedButton(onClick = actions.refresh, enabled = !state.isLoading, modifier = Modifier.testTag("dashboard.refresh")) {
                    Text(stringResource(R.string.refresh))
                } }
            }
        }
    }
    OrderDialogs(state, actions.orders)
    PositionActionDialogs(state.positionActions, actions.positionActions, actions.refresh)
    AiReviewConfirmation(state.aiReviews, actions.aiReviews)
}

@Composable
private fun SettingsScreen(state: AppUiState, actions: AppActions) {
    val sessionScope = state.user?.let { Triple(OrderScope.from(it), it.primaryOperatorPublicId, it.delegatePublicId) }
    var confirmation by remember(state.backendUrl, sessionScope) { mutableStateOf<AccountConfirmation?>(null) }
    var pendingBackend by remember(state.backendUrl, state.user?.publicId) { mutableStateOf("") }
    state.user?.let { AccountSettingsContent(it, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toString()) }
    Text(state.backendUrl)
    LanguagePicker(state.language, actions.selectLanguage)
    AccountLanguageStatusContent(state.accountLanguage, actions.retryAccountLanguage)
    PushSettingsContent(
        state.push, actions.push,
        DeviceRuleCatalog(state.desks, state.snapshot?.wallets, state.isLoading, actions.desks.reload, actions.refresh),
    )
    DisplayPreferencesContent(state.displayPreferences, actions.selectCountry, actions.selectFinancialColor)
    Text(stringResource(R.string.backend_warning), style = MaterialTheme.typography.bodySmall)
    BackendEditor(state.backendUrl) { value -> pendingBackend = value; confirmation = AccountConfirmation.CHANGE_BACKEND }
    PrivacyPolicyLink()
    Button(onClick = { confirmation = AccountConfirmation.LOGOUT }, modifier = Modifier.testTag("settings.logout")) { Text(stringResource(R.string.logout)) }
    confirmation?.let { kind ->
        AccountSettingsConfirmation(kind, state.isLoading, { confirmation = null }) {
            confirmation = null
            if (kind == AccountConfirmation.LOGOUT) actions.logout() else actions.saveBackend(pendingBackend)
        }
    }
}
