package ch.snapper.android.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelStore
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.ClientPreferences
import ch.snapper.android.R
import ch.snapper.android.SettingsStore
import ch.snapper.android.SnapperViewModel
import ch.snapper.android.UiError
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.DisplayPreferences
import ch.snapper.android.data.ExecutionDto
import ch.snapper.android.data.ExecutionPlanDto
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.PnlClient
import ch.snapper.android.data.PnlEquityCoverageDto
import ch.snapper.android.data.PnlExecutionHistoryDto
import ch.snapper.android.data.PnlSeriesDto
import ch.snapper.android.data.PnlSeriesQuery
import ch.snapper.android.data.PositionActionClient
import ch.snapper.android.data.PositionActionIntent
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.RecordsClient
import ch.snapper.android.data.SessionClient
import ch.snapper.android.data.SignalDto
import ch.snapper.android.data.SignalsClient
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.VenueAccountDto
import ch.snapper.android.data.VenueAccountsClient
import ch.snapper.android.data.VenueReconciliationDto
import ch.snapper.android.data.WalletDto
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class WalletSelectorNavigationTest {
    @get:Rule(order = 0)
    val compose = createComposeRule()

    @get:Rule(order = 1)
    val timeout: Timeout = Timeout.seconds(60)

    private val models = ViewModelStore()

    @After
    fun tearDown() {
        models.clear()
    }

    @Test
    fun walletSelectorVisibleOnEachScopedTabAndHiddenOnUnscopedTabs() {
        val paperWallet = WalletDto("wallet-one", "Practice", isPaper = true)
        val liveWallet = WalletDto("wallet-two", "Live", isPaper = false)
        val user = fullPermissionUser(activeWalletPublicId = "wallet-one")
        val snapshot = DashboardSnapshot(user, listOf(paperWallet, liveWallet), emptyList(), emptyList(), emptyList())

        compose.setContent {
            SnapperTheme {
                SnapperApp(
                    state = AppUiState(user = user, snapshot = snapshot, isRestoring = false),
                    actions = noopActions(),
                )
            }
        }

        val scopedTabs = listOf(
            "nav.home",
            "nav.positions",
            "nav.orders",
            "nav.accounts",
            "nav.signals",
            "nav.pnl",
        )
        scopedTabs.forEach { tag ->
            selectTab(tag)
            compose.onNodeWithTag(tag).assertIsSelected()
            compose.onNodeWithTag("wallet.picker")
                .assertIsDisplayed()
                .assert(hasText("Practice (paper)"))
        }

        val unscopedTabs = listOf(
            "nav.alerts",
            "nav.market",
            "nav.system",
            "nav.desks",
            "nav.processes",
            "nav.ai_reviews",
            "nav.notifications",
            "nav.settings",
        )
        unscopedTabs.forEach { tag ->
            selectTab(tag)
            compose.onNodeWithTag(tag).assertIsSelected()
            compose.onNodeWithTag("wallet.picker").assertDoesNotExist()
        }
    }

    @Test
    fun autoSelectsFirstWalletOnLoadAndEnablesPnlOrdersAndPositionActionsWithoutVisitingHome() {
        val client = UiFakeSessionClient().apply {
            restoredUser = fullPermissionUser(activeWalletPublicId = null)
        }
        val model = createViewModel(client)

        compose.setContent {
            val state by model.state.collectAsState()
            SnapperTheme {
                SnapperApp(state, model.actions)
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            model.state.value.user?.activeWalletPublicId == "wallet-one" &&
                model.state.value.snapshot != null &&
                !model.state.value.isLoading
        }

        // Open P&L directly without touching the Home wallet selector
        compose.onNodeWithTag("nav.pnl").performScrollTo().performClick()
        compose.onNodeWithTag("wallet.picker").assert(hasText("Practice (paper)"))
        compose.onNodeWithTag("pnl.noWallet").assertDoesNotExist()
        compose.waitUntil(timeoutMillis = 5_000) {
            client.pnlWalletRequests.contains("wallet-one")
        }
        compose.onNodeWithText("Practice · Paper").assertExists()

        // Open Orders directly and start an order for the auto-selected wallet
        compose.onNodeWithTag("nav.orders").performScrollTo().performClick()
        compose.onNodeWithTag("order.selectWallet").assertDoesNotExist()
        compose.onNodeWithTag("order.new").assertIsEnabled().performClick()
        compose.onNodeWithText("Practice").assertExists()
        compose.onNodeWithTag("order.dismiss").performClick()

        // Open Positions directly and submit a Close position action
        compose.onNodeWithTag("nav.positions").performScrollTo().performClick()
        compose.onNodeWithTag("position.pos-w1.close").performScrollTo().performClick()
        compose.onNodeWithTag("position.confirm").performClick()
        compose.onNodeWithTag("position.confirm").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            client.submittedPositionActionWallets == listOf("wallet-one")
        }
    }

    @Test
    fun switchingWalletsOnNonHomeTabsUpdatesEachScreen() {
        val client = UiFakeSessionClient().apply {
            restoredUser = fullPermissionUser(activeWalletPublicId = null)
        }
        val model = createViewModel(client)
        compose.runOnIdle { model.onForeground() }

        compose.setContent {
            val state by model.state.collectAsState()
            SnapperTheme {
                SnapperApp(state, model.actions)
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            model.state.value.user?.activeWalletPublicId == "wallet-one" &&
                model.state.value.snapshot != null &&
                !model.state.value.isLoading
        }

        // Positions tab: auto-selected wallet-one shows BTC-USD; switch to wallet-two shows ETH-USD
        compose.onNodeWithTag("nav.positions").performScrollTo().performClick()
        compose.onNodeWithText("BTC-USD").assertExists()
        compose.onNodeWithText("ETH-USD").assertDoesNotExist()
        selectWalletFromBar("wallet-two", "Live")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("ETH-USD").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("BTC-USD").assertDoesNotExist()

        // Orders tab: Open shows wallet-two order, switching to wallet-one shows wallet-one order,
        // and Fills keeps its segment and reloads executions on wallet switch
        compose.onNodeWithTag("nav.orders").performScrollTo().performClick()
        compose.onNodeWithText("SOL-USD").assertExists()
        selectWalletFromBar("wallet-one", "Practice (paper)")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("ADA-USD").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("orders.segment.FILLS").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("FILL-W1").fetchSemanticsNodes().isNotEmpty()
        }
        selectWalletFromBar("wallet-two", "Live")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("FILL-W2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("FILL-W1").assertDoesNotExist()

        // P&L tab: currently wallet-two ("Live · Live"); switching back to wallet-one updates to "Practice · Paper"
        compose.onNodeWithTag("nav.pnl").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Live · Live").fetchSemanticsNodes().isNotEmpty()
        }
        selectWalletFromBar("wallet-one", "Practice (paper)")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Practice · Paper").fetchSemanticsNodes().isNotEmpty()
        }

        // Signals tab: wallet-one shows SIG-W1; switching to wallet-two shows SIG-W2
        compose.onNodeWithTag("nav.signals").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("SIG-W1").fetchSemanticsNodes().isNotEmpty()
        }
        selectWalletFromBar("wallet-two", "Live")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("SIG-W2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("SIG-W1").assertDoesNotExist()

        // Accounts tab: wallet-two shows bybit; switching to wallet-one shows kraken
        compose.onNodeWithTag("nav.accounts").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("bybit · Live").fetchSemanticsNodes().isNotEmpty()
        }
        selectWalletFromBar("wallet-one", "Practice (paper)")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("kraken · Paper").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("bybit · Live").assertDoesNotExist()
    }

    @Test
    fun selectedTabSurvivesLanguageGateTearDown() {
        val user = fullPermissionUser(activeWalletPublicId = "wallet-one")
        val snapshot = DashboardSnapshot(
            user,
            listOf(WalletDto("wallet-one", "Practice", isPaper = true)),
            emptyList(),
            emptyList(),
            emptyList(),
        )
        var languageReady by mutableStateOf(true)
        compose.setContent {
            SnapperTheme {
                SnapperApp(
                    state = AppUiState(user = user, snapshot = snapshot, isRestoring = false, accountLanguageReady = languageReady),
                    actions = noopActions(),
                )
            }
        }

        compose.onNodeWithTag("nav.signals").performScrollTo().performClick()
        compose.onNodeWithTag("nav.signals").assertIsSelected()

        compose.runOnIdle { languageReady = false }
        compose.onNodeWithTag("accountLanguage.preparing").assertExists()
        compose.onNodeWithTag("nav.signals").assertDoesNotExist()

        compose.runOnIdle { languageReady = true }
        compose.onNodeWithTag("nav.signals").assertIsSelected()
        compose.onNodeWithTag("nav.home").assertIsNotSelected()
    }

    @Test
    fun suspendedWalletSwitchKeepsSelectedTabAndRefreshesItsDataAfterRelease() {
        val client = UiFakeSessionClient().apply {
            restoredUser = fullPermissionUser(activeWalletPublicId = null)
        }
        val model = createViewModel(client)
        compose.runOnIdle { model.onForeground() }

        compose.setContent {
            val state by model.state.collectAsState()
            SnapperTheme {
                SnapperApp(state, model.actions)
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            model.state.value.user?.activeWalletPublicId == "wallet-one" &&
                model.state.value.snapshot != null &&
                !model.state.value.isLoading
        }
        compose.onNodeWithTag("nav.signals").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("SIG-W1").fetchSemanticsNodes().isNotEmpty()
        }

        // Hold the wallet-change request: the app drops to the language-sync screen while it is pending.
        val release = CompletableDeferred<Unit>()
        client.walletSwitchGate = release
        compose.onNodeWithTag("wallet.picker").performClick()
        compose.onNodeWithTag("wallet.wallet-two").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { client.selectWalletRequests.toList() == listOf("wallet-one", "wallet-two") }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("accountLanguage.preparing").fetchSemanticsNodes().isNotEmpty()
        }

        release.complete(Unit)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("SIG-W2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("nav.signals").assertIsSelected()
        compose.onNodeWithTag("nav.home").assertIsNotSelected()
        compose.onNodeWithText("SIG-W1").assertDoesNotExist()
        compose.onNodeWithTag("wallet.picker").assert(hasText("Live"))

        // Order entry after the switch must target the newly selected wallet.
        compose.onNodeWithTag("nav.orders").performScrollTo().performClick()
        compose.onNodeWithTag("order.new").assertIsEnabled().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { model.state.value.orders.instruments.isNotEmpty() }
        compose.runOnIdle {
            val draft = checkNotNull(model.state.value.orders.draft)
            model.actions.orders.updateDraft(draft.copy(instrumentPublicId = "inst-btc", quantity = "1", price = "100"))
            model.actions.orders.review()
        }
        compose.onNodeWithTag("order.confirm").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { client.createdOrderWallets.toList() == listOf("wallet-two") }
    }

    @Test
    fun loadErrorDisplaysRetryActionInWalletPickerMenu() {
        val user = fullPermissionUser(activeWalletPublicId = null)
        var refreshes = 0
        compose.setContent {
            SnapperTheme {
                SnapperApp(
                    state = AppUiState(user = user, snapshot = null, isLoading = false, isRestoring = false, error = UiError.NETWORK),
                    actions = noopActions(refresh = { refreshes++ }),
                )
            }
        }

        compose.onNodeWithTag("wallet.picker").performClick()
        compose.onNodeWithTag("wallet.retry").assertExists().performClick()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    private fun selectTab(tag: String) {
        val tabMatcher = hasTestTag(tag)
        // Material 3 ScrollableTabRowImpl accumulates dp-to-px rounding across many tabs when edgePadding is 0,
        // placing the rightmost tab a few pixels past maxValue; performScrollTo() spins forever once clamped.
        for (attempt in 0 until 8) {
            val tabBounds = compose.onNode(tabMatcher).fetchSemanticsNode("Tab $tag not found").boundsInRoot
            val scroller = compose.onNode(hasScrollAction() and hasAnyDescendant(tabMatcher))
                .fetchSemanticsNode("Scrollable tab bar for $tag not found")
            val viewport = scroller.boundsInRoot
            val rawDx = when {
                tabBounds.left < viewport.left -> tabBounds.left - viewport.left
                tabBounds.right > viewport.right -> tabBounds.right - viewport.right
                else -> 0f
            }
            if (rawDx == 0f) break
            val scrollBy = scroller.config[SemanticsActions.ScrollBy].action
                ?: error("Scrollable tab bar does not expose ScrollBy")
            val dx = if (scroller.layoutInfo.layoutDirection == LayoutDirection.Rtl) -rawDx else rawDx
            compose.runOnUiThread { scrollBy(dx, 0f) }
            compose.waitForIdle()
            val updatedBounds = compose.onNode(tabMatcher).fetchSemanticsNode("Tab $tag not found").boundsInRoot
            if (updatedBounds.left == tabBounds.left) break
        }
        compose.onNode(tabMatcher).performClick()
    }

    private fun selectWalletFromBar(publicId: String, expectedLabel: String) {
        compose.onNodeWithTag("wallet.picker").performClick()
        compose.onNodeWithTag("wallet.$publicId").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            // Scoped to the picker so a dropdown item still animating out cannot satisfy the wait.
            compose.onAllNodes(hasTestTag("wallet.picker") and hasText(expectedLabel)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun createViewModel(client: SessionClient): SnapperViewModel {
        val settings = UiFakeSettingsStore()
        return SnapperViewModel(settings, { client }, "https://snapper.example", false).also {
            models.put("ui-wallet-${models.keys().size}", it)
        }
    }

    private fun noopActions(refresh: () -> Unit = {}): AppActions = AppActions(
        login = { _, _ -> },
        refresh = refresh,
        selectWallet = {},
        logout = {},
        saveBackend = {},
        selectLanguage = {},
        clearError = {},
        loadMarket = { _, _, _ -> },
    )
}

private class UiFakeSettingsStore : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(backendUrl = null, language = "en"))

    override suspend fun updateDisplayPreferences(
        transform: (DisplayPreferences) -> DisplayPreferences,
    ): DisplayPreferences {
        val updated = transform(preferences.value.displayPreferences)
        preferences.value = preferences.value.copy(displayPreferences = updated)
        return updated
    }

    override suspend fun setBackendUrl(origin: String) {
        preferences.value = preferences.value.copy(backendUrl = origin)
    }

    override suspend fun setLanguage(language: String) {
        preferences.value = preferences.value.copy(language = language)
    }
}

private class UiFakeSessionClient :
    SessionClient,
    PnlClient,
    PositionActionClient,
    RecordsClient,
    SignalsClient,
    VenueAccountsClient {
    override val user = MutableStateFlow<UserDto?>(null)
    @Volatile var restoredUser: UserDto? = null
    // Logs are appended from ViewModel coroutines and read from the test thread, so they must be thread-safe.
    val pnlWalletRequests: MutableList<String> = CopyOnWriteArrayList()
    val submittedPositionActionWallets: MutableList<String> = CopyOnWriteArrayList()
    val selectWalletRequests: MutableList<String?> = CopyOnWriteArrayList()
    val createdOrderWallets: MutableList<String> = CopyOnWriteArrayList()

    /** When set, wallet-change requests suspend until it completes. */
    @Volatile var walletSwitchGate: CompletableDeferred<Unit>? = null

    private val wallets = listOf(
        WalletDto("wallet-one", "Practice", isPaper = true),
        WalletDto("wallet-two", "Live", isPaper = false),
    )

    override suspend fun restore(): UserDto? = restoredUser.also { user.value = it }

    override suspend fun login(username: String, password: String, rememberMe: Boolean): UserDto =
        fullPermissionUser(activeWalletPublicId = null).also { user.value = it }

    override suspend fun selectWallet(publicId: String?): UserDto {
        selectWalletRequests.add(publicId)
        walletSwitchGate?.await()
        return fullPermissionUser(activeWalletPublicId = publicId).also { user.value = it }
    }

    override suspend fun logout() {
        user.value = null
    }

    override suspend fun snapshot(): DashboardSnapshot {
        val current = requireNotNull(user.value)
        val positions = listOf(
            PositionDto(
                publicId = "pos-w1",
                instrument = "BTC-USD",
                exchange = "kraken",
                quantity = BigDecimal("1"),
                realizedPnl = BigDecimal.ZERO,
                walletPublicId = "wallet-one",
                instrumentPublicId = "inst-btc",
                mode = "paper",
                positionCyclePublicId = "cycle-w1",
            ),
            PositionDto(
                publicId = "pos-w2",
                instrument = "ETH-USD",
                exchange = "bybit",
                quantity = BigDecimal("2"),
                realizedPnl = BigDecimal.ZERO,
                walletPublicId = "wallet-two",
                instrumentPublicId = "inst-eth",
                mode = "live",
                positionCyclePublicId = "cycle-w2",
            ),
        )
        val orders = listOf(
            OrderDto(
                publicId = "ord-w1",
                clientOrderId = "c-w1",
                instrument = "ADA-USD",
                exchange = "kraken",
                side = "buy",
                status = "open",
                orderType = "limit",
                size = BigDecimal.ONE,
                filledSize = BigDecimal.ZERO,
                createdAt = "2026-10-15T00:00:00Z",
                walletPublicId = "wallet-one",
                planPublicId = "plan-w1",
            ),
            OrderDto(
                publicId = "ord-w2",
                clientOrderId = "c-w2",
                instrument = "SOL-USD",
                exchange = "bybit",
                side = "buy",
                status = "open",
                orderType = "limit",
                size = BigDecimal.ONE,
                filledSize = BigDecimal.ZERO,
                createdAt = "2026-10-15T00:00:00Z",
                walletPublicId = "wallet-two",
                planPublicId = "plan-w2",
            ),
        )
        return DashboardSnapshot(current, wallets, positions, orders, emptyList())
    }

    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int): List<CandleDto> =
        emptyList()

    override suspend fun orderExchanges(scope: OrderScope): List<String> = listOf("kraken")

    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> = listOf(
        InstrumentDto("inst-btc", "sym-btc", "BTC-USD", exchange, canTrade = true, instrumentResolved = true),
    )

    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto {
        createdOrderWallets.add(payload.walletPublicId)
        return ExecutionPlanDto("plan-order", "pending", payload.walletPublicId)
    }

    override suspend fun cancelOrder(scope: OrderScope, order: OrderDto): ExecutionPlanDto =
        ExecutionPlanDto("plan-cancel", "pending", order.walletPublicId ?: "")

    override suspend fun pnlSeries(query: PnlSeriesQuery): PnlSeriesDto {
        pnlWalletRequests.add(query.walletPublicId)
        return PnlSeriesDto(
            walletPublicId = query.walletPublicId,
            mode = query.mode,
            granularity = query.granularity,
            valuationCcy = query.valuationCcy,
            fromTime = query.from.toString(),
            toTime = query.to.toString(),
            asOf = query.to.toString(),
            markSource = "cache",
            rateSources = emptyList(),
            calcVersion = "1",
            equityCoverage = PnlEquityCoverageDto(true, null, null, 1, null, null, null, null, null, null, 0, null),
            executionHistory = PnlExecutionHistoryDto("complete", emptyList()),
            points = emptyList(),
        )
    }

    override suspend fun submit(scope: OrderScope, intent: PositionActionIntent): ExecutionPlanDto {
        submittedPositionActionWallets.add(intent.target.walletPublicId)
        return ExecutionPlanDto("plan-pos", "pending", intent.target.walletPublicId)
    }

    override suspend fun executions(walletPublicId: String?): List<ExecutionDto> {
        val instrument = if (walletPublicId == "wallet-two") "FILL-W2" else "FILL-W1"
        return listOf(
            ExecutionDto(
                publicId = "exec-${walletPublicId ?: "none"}",
                instrument = instrument,
                exchange = "kraken",
                side = "buy",
                size = BigDecimal.ONE,
                price = BigDecimal("100"),
                fee = BigDecimal("0.1"),
                feeAsset = "USD",
                status = "filled",
                executedAt = "2026-10-15T00:00:00Z",
                walletPublicId = walletPublicId,
            ),
        )
    }

    override suspend fun signals(walletPublicId: String?): List<SignalDto> {
        val instrument = if (walletPublicId == "wallet-two") "SIG-W2" else "SIG-W1"
        return listOf(
            SignalDto(
                publicId = "sig-${walletPublicId ?: "none"}",
                instrument = instrument,
                exchange = "kraken",
                side = "buy",
                strength = BigDecimal("0.8"),
                reason = "momentum",
                firedAt = "2026-10-15T00:00:00Z",
                walletPublicId = walletPublicId,
            ),
        )
    }

    override suspend fun venueAccounts(walletPublicId: String?): List<VenueAccountDto> {
        val isTwo = walletPublicId == "wallet-two"
        return listOf(
            VenueAccountDto(
                publicId = "acc-${walletPublicId ?: "none"}",
                walletPublicId = walletPublicId ?: "",
                exchange = if (isTwo) "bybit" else "kraken",
                mode = if (isTwo) "live" else "paper",
                syncStatus = "observed",
                effectiveStatus = "observed",
                isAuthoritative = true,
                balanceStatus = "observed",
                positionStatus = "observed",
                valuationStatus = "complete",
                reconciliation = VenueReconciliationDto(effectiveStatus = "reconciled", isAuthoritative = true),
            ),
        )
    }

    override fun close() = Unit
}

private fun fullPermissionUser(activeWalletPublicId: String?): UserDto = UserDto(
    username = "alice",
    role = "trader",
    activeWalletPublicId = activeWalletPublicId,
    effectivePermissions = listOf(
        "read:positions",
        "read:orders",
        "create:orders",
        "cancel:orders",
        "read:notifications",
        "read:market_data",
        "read:system_status",
        "read:account_state",
        "read:signals",
        "read:processes",
        "read:ai_reviews",
        "trade:paper",
        "trade:live",
    ),
)
