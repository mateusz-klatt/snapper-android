package ch.snapper.android

import androidx.lifecycle.ViewModelStore
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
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
import ch.snapper.android.data.WalletDto
import ch.snapper.android.data.canAutoSelectWallet
import ch.snapper.android.features.wallet.WalletSelectorState
import ch.snapper.android.features.positionactions.PositionActionKind
import ch.snapper.android.features.records.OrderSegment
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SnapperViewModelWalletTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()
    private val settings = WalletFakeSettingsStore()
    private val client = WalletFakeSessionClient()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun model(): SnapperViewModel =
        SnapperViewModel(settings, { client }, "https://snapper.example", false)
            .also { models.put("wallet-test", it) }

    @Test
    fun autoSelectsFirstWalletOnLoginWhenServerReturnsUnscopedUser() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
        assertEquals(listOf("wallet-one", "wallet-two"), model.state.value.snapshot?.wallets?.map { it.publicId })

        model.actions.orders.open()
        advanceUntilIdle()
        val draft = model.state.value.orders.draft
        assertNotNull(draft)
        model.actions.orders.updateDraft(draft!!.copy(instrumentPublicId = "inst-btc", quantity = "1", price = "100"))
        model.actions.orders.review()
        assertEquals("wallet-one", model.state.value.orders.review?.body?.walletPublicId)
    }

    @Test
    fun autoSelectsFirstWalletOnRestoreWhenRestoredUserHasNoActiveWallet() = runTest(dispatcher) {
        client.restoredUser = baseUser(activeWalletPublicId = null)
        val model = model()
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
        assertNull(model.state.value.error)
    }

    @Test
    fun preservesExplicitOrRestoredSelectionAcrossRefreshes() = runTest(dispatcher) {
        client.restoredUser = baseUser(activeWalletPublicId = "wallet-two")
        val model = model()
        advanceUntilIdle()

        assertTrue(client.selectWalletCalls.isEmpty())
        assertEquals("wallet-two", model.state.value.user?.activeWalletPublicId)

        model.refresh()
        advanceUntilIdle()

        assertTrue(client.selectWalletCalls.isEmpty())
        assertEquals("wallet-two", model.state.value.user?.activeWalletPublicId)
    }

    @Test
    fun selectWalletSkipsRedundantSelectionWhenAlreadyActiveAndHealthy() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        model.login("alice", "pw")
        advanceUntilIdle()
        val snapshotsAfterLogin = client.snapshotCalls

        model.selectWallet("wallet-one")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals(snapshotsAfterLogin, client.snapshotCalls)
    }

    @Test
    fun switchingWalletsPreservesFillsSegmentAndScopesPnlAndPositionActionsWithoutHome() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        model.login("alice", "pw")
        advanceUntilIdle()

        model.actions.records.selectSegment(OrderSegment.FILLS)
        advanceUntilIdle()
        assertEquals(listOf("wallet-one"), client.executionWalletRequests)
        assertEquals(1, model.state.value.records.executions.size)

        model.selectWallet("wallet-two")
        runCurrent()
        assertEquals(OrderSegment.FILLS, model.state.value.records.segment)
        assertTrue(model.state.value.records.executions.isEmpty())

        advanceUntilIdle()
        assertEquals("wallet-two", model.state.value.user?.activeWalletPublicId)
        assertEquals(OrderSegment.FILLS, model.state.value.records.segment)

        model.actions.records.refreshExecutions()
        model.actions.pnl.refresh()
        advanceUntilIdle()
        assertEquals(listOf("wallet-one", "wallet-two"), client.executionWalletRequests)
        assertEquals(listOf("wallet-two"), client.pnlWalletRequests)

        val walletTwoPosition = PositionDto(
            publicId = "pos-two",
            instrument = "ETH-USD",
            exchange = "kraken",
            quantity = BigDecimal("2"),
            realizedPnl = BigDecimal.ZERO,
            walletPublicId = "wallet-two",
            instrumentPublicId = "inst-eth",
            mode = "live",
            positionCyclePublicId = "cycle-two",
        )
        client.positions = listOf(walletTwoPosition)
        model.refresh()
        advanceUntilIdle()
        model.actions.openPositionAction(walletTwoPosition, PositionActionKind.CLOSE)
        model.actions.positionActions.review()
        model.actions.positionActions.confirm()
        advanceUntilIdle()

        assertEquals(listOf("wallet-two"), client.submittedPositionActionWallets)
    }

    @Test
    fun autoSelectFailureFallsBackGracefullyWithoutRetryLoop() = runTest(dispatcher) {
        // A definite server rejection proves the wallet did not change, so the unscoped snapshot stays current.
        client.selectWalletAction = { throw httpFailure(409) }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals(1, client.snapshotCalls)
        assertNull(model.state.value.user?.activeWalletPublicId)
        assertEquals(listOf("wallet-one", "wallet-two"), model.state.value.snapshot?.wallets?.map { it.publicId })
        assertNull(model.state.value.error)

        model.refresh()
        advanceUntilIdle()
        assertEquals(listOf("wallet-one"), client.selectWalletCalls)

        client.selectWalletAction = { requested -> baseUser(activeWalletPublicId = requested) }
        model.selectWallet("wallet-two")
        advanceUntilIdle()
        assertEquals("wallet-two", model.state.value.user?.activeWalletPublicId)
    }

    @Test
    fun postSelectionSnapshotFailureSurfacesRetryableErrorInsteadOfStaleFallback() = runTest(dispatcher) {
        client.snapshotAction = { call -> if (call == 2) throw IOException("scoped snapshot unavailable") }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        // The wallet change itself succeeded, so the pre-selection snapshot must not be kept.
        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
        assertNull(model.state.value.snapshot)
        assertEquals(UiError.NETWORK, model.state.value.error)
        val picker = WalletSelectorState.derive(model.state.value)
        assertTrue(picker.shouldShowLoadError)

        client.snapshotAction = {}
        model.refresh()
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertNull(model.state.value.error)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
        assertEquals(listOf("wallet-one", "wallet-two"), model.state.value.snapshot?.wallets?.map { it.publicId })
        assertEquals("Practice", WalletSelectorState.derive(model.state.value).selectedWallet?.label)
    }

    @Test
    fun autoSelectIsDroppedWhenQueuedReadActivatedAWalletBeforeTheLockWasTaken() = runTest(dispatcher) {
        client.beforeConditionalSelect = {
            // A queued feature read publishes /me with a wallet activated elsewhere while the selection waits.
            client.beforeConditionalSelect = {}
            client.user.value = baseUser(activeWalletPublicId = "wallet-two")
        }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertTrue(client.selectWalletCalls.isEmpty())
        assertEquals("wallet-two", model.state.value.user?.activeWalletPublicId)
        assertEquals("wallet-two", model.state.value.snapshot?.user?.activeWalletPublicId)
        assertNull(model.state.value.error)
    }

    @Test
    fun autoSelectIsDroppedWhenQueuedReadSwitchedAccountBeforeTheLockWasTaken() = runTest(dispatcher) {
        client.beforeConditionalSelect = {
            client.beforeConditionalSelect = {}
            client.user.value = baseUser(activeWalletPublicId = null).copy(username = "bob", publicId = "user-bob")
        }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertTrue(client.selectWalletCalls.isEmpty())
        assertEquals("bob", model.state.value.user?.username)
        assertEquals("bob", model.state.value.snapshot?.user?.username)
    }

    @Test
    fun ambiguousAutoSelectFailureReloadsCanonicalScopeInsteadOfPublishingStaleSnapshot() = runTest(dispatcher) {
        // The server applied the rotation but the response body could not be read.
        client.selectWalletAction = { requested ->
            client.user.value = baseUser(activeWalletPublicId = requested)
            throw IOException("connection reset while reading the response")
        }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals(2, client.snapshotCalls)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
        assertEquals("wallet-one", model.state.value.snapshot?.user?.activeWalletPublicId)
        assertNull(model.state.value.error)
    }

    @Test
    fun gatewayHttpFailureOnAutoSelectReloadsCanonicalScopeInsteadOfFallingBack() = runTest(dispatcher) {
        // A 5xx from a gateway may follow a rotation the backend already applied: never trust the old scope.
        client.selectWalletAction = { throw httpFailure(502) }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertEquals(2, client.snapshotCalls)
    }

    @Test
    fun ambiguousAutoSelectFailureSurfacesRetryableErrorWhenReloadFails() = runTest(dispatcher) {
        client.selectWalletAction = { requested ->
            client.user.value = baseUser(activeWalletPublicId = requested)
            throw IOException("cookie persistence failed")
        }
        client.snapshotAction = { call -> if (call == 2) throw IOException("canonical reload unavailable") }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        // The old unscoped snapshot is never published as current.
        assertNull(model.state.value.snapshot)
        assertEquals(UiError.NETWORK, model.state.value.error)
        assertTrue(WalletSelectorState.derive(model.state.value).shouldShowLoadError)

        client.snapshotAction = {}
        model.refresh()
        advanceUntilIdle()

        assertEquals(listOf("wallet-one"), client.selectWalletCalls)
        assertNull(model.state.value.error)
        assertEquals("wallet-one", model.state.value.snapshot?.user?.activeWalletPublicId)
    }

    @Test
    fun conditionalMissReloadIsBoundedEvenWhenAuthorityChangeRearmsAutoSelect() = runTest(dispatcher) {
        var switches = 0
        client.beforeConditionalSelect = {
            // Every attempt loses the race to a different account, which re-arms auto-select in the observer.
            switches++
            client.user.value = baseUser(activeWalletPublicId = null).copy(username = "user-$switches", publicId = "id-$switches")
        }
        val model = model()
        advanceUntilIdle()

        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(1, client.conditionalSelectCalls)
        assertEquals(2, client.snapshotCalls)
        assertTrue(client.selectWalletCalls.isEmpty())
        assertEquals("user-1", model.state.value.snapshot?.user?.username)
    }

    @Test
    fun logoutResetsAutoSelectEligibilityForNextLogin() = runTest(dispatcher) {
        val model = model()
        advanceUntilIdle()
        model.login("alice", "pw")
        advanceUntilIdle()
        model.selectWallet("wallet-two")
        advanceUntilIdle()

        model.logout()
        advanceUntilIdle()
        client.loginAction = { baseUser(activeWalletPublicId = null) }
        model.login("alice", "pw")
        advanceUntilIdle()

        assertEquals(listOf("wallet-one", "wallet-two", "wallet-one"), client.selectWalletCalls)
        assertEquals("wallet-one", model.state.value.user?.activeWalletPublicId)
    }
}

private class WalletFakeSettingsStore : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(null))
    override suspend fun updateDisplayPreferences(
        transform: (ch.snapper.android.data.DisplayPreferences) -> ch.snapper.android.data.DisplayPreferences,
    ): ch.snapper.android.data.DisplayPreferences {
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

private class WalletFakeSessionClient :
    SessionClient,
    PnlClient,
    PositionActionClient,
    RecordsClient,
    SignalsClient,
    VenueAccountsClient {
    override val user = MutableStateFlow<UserDto?>(null)
    var restoredUser: UserDto? = null
    var loginAction: suspend () -> UserDto = { baseUser(activeWalletPublicId = null) }
    var selectWalletAction: suspend (String?) -> UserDto = { requested -> baseUser(activeWalletPublicId = requested) }
    val selectWalletCalls = mutableListOf<String?>()
    val pnlWalletRequests = mutableListOf<String>()
    val executionWalletRequests = mutableListOf<String?>()
    val submittedPositionActionWallets = mutableListOf<String>()
    var positions: List<PositionDto> = emptyList()
    var snapshotCalls = 0
    var conditionalSelectCalls = 0
    var snapshotAction: suspend (Int) -> Unit = {}
    var beforeConditionalSelect: suspend () -> Unit = {}

    private val wallets = listOf(
        WalletDto("wallet-one", "Practice", isPaper = true),
        WalletDto("wallet-two", "Live", isPaper = false),
    )

    override suspend fun restore(): UserDto? = restoredUser.also { user.value = it }

    override suspend fun login(username: String, password: String, rememberMe: Boolean): UserDto =
        loginAction().also { user.value = it }

    override suspend fun selectWallet(publicId: String?): UserDto {
        selectWalletCalls.add(publicId)
        return selectWalletAction(publicId).also { user.value = it }
    }

    override suspend fun selectWalletIfUnselected(expected: UserDto, publicId: String): UserDto? {
        conditionalSelectCalls++
        // Stands in for waiting on the repository lock; the check runs after the wait, like the real client.
        beforeConditionalSelect()
        return if (canAutoSelectWallet(expected, user.value)) selectWallet(publicId) else null
    }

    override suspend fun logout() {
        user.value = null
    }

    override suspend fun snapshot(): DashboardSnapshot {
        snapshotCalls++
        snapshotAction(snapshotCalls)
        val current = requireNotNull(user.value)
        return DashboardSnapshot(current, wallets, positions, emptyList(), emptyList())
    }

    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int): List<CandleDto> =
        emptyList()

    override suspend fun orderExchanges(scope: OrderScope): List<String> = listOf("kraken")

    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> = listOf(
        InstrumentDto("inst-btc", "sym-btc", "BTC-USD", exchange, canTrade = true, instrumentResolved = true),
    )

    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto =
        ExecutionPlanDto("plan-order", "pending", payload.walletPublicId)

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
        executionWalletRequests.add(walletPublicId)
        return listOf(
            ExecutionDto(
                publicId = "exec-${walletPublicId ?: "none"}",
                instrument = "BTC-USD",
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

    override suspend fun signals(walletPublicId: String?): List<SignalDto> = emptyList()

    override suspend fun venueAccounts(walletPublicId: String?): List<VenueAccountDto> = emptyList()

    override fun close() = Unit
}

private fun httpFailure(code: Int): HttpException =
    HttpException(Response.error<Any>(code, "".toResponseBody("application/json".toMediaType())))

private fun baseUser(activeWalletPublicId: String?): UserDto = UserDto(
    username = "alice",
    role = "trader",
    activeWalletPublicId = activeWalletPublicId,
    effectivePermissions = listOf(
        "read:positions",
        "read:orders",
        "create:orders",
        "cancel:orders",
        "read:market_data",
        "trade:paper",
        "trade:live",
        "read:account_state",
        "read:signals",
    ),
)
