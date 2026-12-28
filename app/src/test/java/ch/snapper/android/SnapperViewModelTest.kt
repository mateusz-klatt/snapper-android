package ch.snapper.android

import androidx.lifecycle.ViewModelStore
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.SavedSessionLockedException
import ch.snapper.android.data.SessionClient
import ch.snapper.android.data.SessionExpiredException
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.ExecutionPlanDto
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.OrderOutcomeUnknownException
import ch.snapper.android.data.OrderScopeChangedException
import ch.snapper.android.data.Envelope
import ch.snapper.android.data.MemoryPendingSlots
import ch.snapper.android.data.PendingLoad
import ch.snapper.android.data.PendingOrderRecord
import ch.snapper.android.data.PendingOrderStore
import ch.snapper.android.data.PendingRecovery
import ch.snapper.android.data.PendingSlots
import ch.snapper.android.data.encodeOrderWire
import ch.snapper.android.data.PendingPhase
import ch.snapper.android.data.PendingOutcome
import ch.snapper.android.ui.DetailPhase
import ch.snapper.android.ui.ShellPhase
import ch.snapper.android.ui.alertDetailPhase
import ch.snapper.android.ui.shellPhase
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class SnapperViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()
    private val settings = FakeSettingsStore()
    private val client = FakeSessionClient()
    private val origins = mutableListOf<String>()
    private val slots = TestSlots()
    private val store = PendingOrderStore(slots, dispatcher)
    private val namespace = PendingOrderRecord.namespace("https://snapper.example", "")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun model(defaultOrigin: String = "https://snapper.example"): SnapperViewModel =
        SnapperViewModel(settings, { origin -> origins.add(origin); client }, defaultOrigin, false, pendingOrders = store)
            .also { models.put("snapper", it) }

    @Test
    fun blankInitialOriginDoesNotCreateSession() = runTest(dispatcher) {
        val model = model("")
        advanceUntilIdle()
        assertTrue(origins.isEmpty())
        assertEquals("", model.state.value.backendUrl)
        assertFalse(model.state.value.isRestoring)
        assertFalse(model.state.value.isLoading)
    }

    @Test
    fun rejectedCredentialsDoNotExposeAuthenticatedData() = runTest(dispatcher) {
        client.loginAction = { throw HttpException(Response.error<Unit>(401, "unauthorized".toResponseBody())) }
        val model = model()
        advanceUntilIdle()
        model.login("alice", "wrong")
        advanceUntilIdle()
        assertEquals(UiError.INVALID_CREDENTIALS, model.state.value.error)
        assertNull(model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertEquals(0, client.snapshotCalls)
        assertFalse(model.state.value.isLoading)
    }

    @Test
    fun logoutImmediatelyClearsDashboardAndMarketBeforeServerResponds() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.logoutAction = { delay(1_000) }
        val model = model()
        advanceUntilIdle()
        model.loadMarket("kraken", "BTC-USD", "1h")
        advanceUntilIdle()
        assertTrue(model.state.value.market.candles.isNotEmpty())
        model.logout()
        assertNull(model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertTrue(model.state.value.market.candles.isEmpty())
        assertFalse(client.closed)
        advanceUntilIdle()
        assertTrue(client.closed)
        assertEquals(1, client.logoutCalls)
    }

    @Test
    fun loginCompletingAfterLogoutCannotRestoreTheSession() = runTest(dispatcher) {
        client.loginAction = { withContext(NonCancellable) { delay(1_000); profile() } }
        val model = model()
        advanceUntilIdle()
        model.login("alice", "password")
        runCurrent()
        model.logout()
        advanceUntilIdle()
        assertNull(model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertEquals(0, client.snapshotCalls)
        assertTrue(client.closed)
    }

    @Test
    fun walletChangeHidesOldRowsUntilServerConfirmsSelection() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.selectionAction = { wallet -> delay(1_000); profile().copy(activeWalletPublicId = wallet) }
        val model = model()
        advanceUntilIdle()
        assertEquals("wallet-a", model.state.value.snapshot?.wallets?.single()?.publicId)
        model.selectWallet("wallet-b")
        assertNull(model.state.value.snapshot)
        runCurrent()
        assertEquals(1, client.snapshotCalls)
        assertEquals("wallet-a", model.state.value.user?.activeWalletPublicId)
        advanceUntilIdle()
        assertEquals("wallet-b", model.state.value.user?.activeWalletPublicId)
        assertEquals("wallet-b", model.state.value.snapshot?.wallets?.single()?.publicId)
        assertEquals(2, client.snapshotCalls)
    }

    @Test
    fun invalidBackendPreservesSessionAndValidBackendRetiresItAndPersists() = runTest(dispatcher) {
        client.restoredUser = profile()
        val model = model()
        advanceUntilIdle()
        val snapshot = model.state.value.snapshot
        model.saveBackend("http://remote.example")
        assertEquals(UiError.INVALID_ORIGIN, model.state.value.error)
        assertEquals(snapshot, model.state.value.snapshot)
        assertEquals(profile(), model.state.value.user)
        assertEquals(0, client.logoutCalls)
        model.saveBackend("https://other.example/")
        assertNull(model.state.value.user)
        assertNull(model.state.value.snapshot)
        advanceUntilIdle()
        assertEquals("https://other.example", model.state.value.backendUrl)
        assertEquals("https://other.example", settings.preferences.value.backendUrl)
        assertEquals(1, client.logoutCalls)
        assertTrue(client.closed)
    }

    @Test
    fun lateCandlesCannotOverwriteTheCurrentQuery() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.candleAction = { instrument ->
            withContext(NonCancellable) {
                delay(if (instrument == "BTC-USD") 1_000 else 100)
                listOf(candle(instrument))
            }
        }
        val model = model()
        advanceUntilIdle()
        model.loadMarket("kraken", "BTC-USD", "1h")
        runCurrent()
        model.loadMarket("kraken", "ETH-USD", "1h")
        advanceUntilIdle()
        assertEquals(listOf("BTC-USD", "ETH-USD"), client.candleRequests)
        assertEquals("ETH-USD", model.state.value.market.instrument)
        assertEquals("ETH-USD", model.state.value.market.candles.single().instrument)
        assertFalse(model.state.value.market.isLoading)
    }

    @Test
    fun missingMarketPermissionPreventsFetchEvenForAdminRole() = runTest(dispatcher) {
        client.restoredUser = profile().copy(role = "admin", effectivePermissions = emptyList())
        val model = model()
        advanceUntilIdle()
        model.loadMarket("kraken", "BTC-USD", "1h")
        advanceUntilIdle()
        assertTrue(client.candleRequests.isEmpty())
        assertFalse(model.state.value.market.isLoading)
    }

    @Test
    fun revokedPermissionsClearOldRowsEvenWhenRemainingRefreshFails() = runTest(dispatcher) {
        client.restoredUser = profile()
        val model = model()
        advanceUntilIdle()
        model.loadMarket("kraken", "BTC-USD", "1h")
        advanceUntilIdle()
        assertTrue(requireNotNull(model.state.value.snapshot).orders.isNotEmpty())
        assertTrue(model.state.value.market.candles.isNotEmpty())
        val revoked = profile().copy(effectivePermissions = emptyList())
        client.beforeSnapshot = {
            client.user.value = revoked
            delay(100)
            throw IOException("Wallet fetch failed")
        }
        model.refresh()
        runCurrent()
        assertEquals(revoked, model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertTrue(model.state.value.market.candles.isEmpty())
        advanceUntilIdle()
        assertEquals(revoked, model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertEquals(UiError.NETWORK, model.state.value.error)
        assertFalse(model.state.value.isLoading)
    }

    @Test
    fun sessionExpiryClearsVisibleDataAndRejectsInFlightCandles() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.candleAction = { instrument ->
            withContext(NonCancellable) { delay(1_000); listOf(candle(instrument)) }
        }
        val model = model()
        advanceUntilIdle()
        model.loadMarket("kraken", "BTC-USD", "1h")
        runCurrent()
        client.user.value = null
        runCurrent()
        assertNull(model.state.value.user)
        assertNull(model.state.value.snapshot)
        advanceUntilIdle()
        assertTrue(model.state.value.market.candles.isEmpty())
    }

    @Test
    fun unreachableRestoreKeepsTheShellRestoringUntilRetryOrSignIn() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreFailure = IOException("offline")
        val model = model()
        advanceUntilIdle()
        assertTrue(model.state.value.restorePending)
        assertEquals(UiError.NETWORK, model.state.value.error)
        assertNull(model.state.value.user)
        assertEquals(ShellPhase.RESTORING, shellPhase(model.state.value))
        model.refresh()
        advanceUntilIdle()
        assertFalse(model.state.value.restorePending)
        assertEquals(profile(), model.state.value.user)
        assertEquals(ShellPhase.SESSION, shellPhase(model.state.value))

        client.restoreFailure = HttpException(Response.error<Unit>(503, "down".toResponseBody()))
        val second = SnapperViewModel(settings, { client }, "https://snapper.example", false, pendingOrders = store)
            .also { models.put("second", it) }
        advanceUntilIdle()
        assertTrue(second.state.value.restorePending)
        assertEquals(ShellPhase.RESTORING, shellPhase(second.state.value))
        second.actions.clearError()
        assertFalse(second.state.value.restorePending)
        assertEquals(ShellPhase.LOGIN, shellPhase(second.state.value))
    }

    @Test
    fun lockedSessionWaitsForDeviceAuthenticationBeforeRestoring() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreFailure = SavedSessionLockedException()
        val model = model()
        advanceUntilIdle()

        val request = checkNotNull(model.state.value.savedSessionUnlockRequest)
        assertNull(model.state.value.error)
        assertEquals(ShellPhase.RESTORING, shellPhase(model.state.value))
        model.onForeground()
        model.refresh()
        advanceUntilIdle()
        assertEquals(request, model.state.value.savedSessionUnlockRequest)
        assertNull(model.state.value.user)

        model.completeSavedSessionUnlock(request, authenticated = true)
        advanceUntilIdle()
        assertNull(model.state.value.savedSessionUnlockRequest)
        assertEquals(profile(), model.state.value.user)
        assertEquals(ShellPhase.SESSION, shellPhase(model.state.value))
    }

    @Test
    fun cancellingDeviceAuthenticationKeepsTheSessionAndIgnoresALateResult() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreFailure = SavedSessionLockedException()
        val model = model()
        advanceUntilIdle()

        val request = checkNotNull(model.state.value.savedSessionUnlockRequest)
        model.completeSavedSessionUnlock(request, authenticated = false)
        model.completeSavedSessionUnlock(request, authenticated = true)
        advanceUntilIdle()

        assertNull(model.state.value.savedSessionUnlockRequest)
        assertNull(model.state.value.user)
        assertFalse(client.closed)
        assertEquals(0, client.logoutCalls)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
    }

    @Test
    fun invalidDeviceAuthenticationDoesNotPromptAgainAutomatically() = runTest(dispatcher) {
        client.restoreFailure = SavedSessionLockedException()
        val model = model()
        advanceUntilIdle()

        val request = checkNotNull(model.state.value.savedSessionUnlockRequest)
        client.restoreFailure = SavedSessionLockedException()
        model.completeSavedSessionUnlock(request, authenticated = true)
        advanceUntilIdle()

        assertNull(model.state.value.savedSessionUnlockRequest)
        assertFalse(model.state.value.restorePending)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
    }

    @Test
    fun restoreThrowingSessionExpiredOr401GoesToLoginWithoutAPendingRetry() = runTest(dispatcher) {
        listOf(SessionExpiredException(), HttpException(Response.error<Unit>(401, "gone".toResponseBody()))).forEachIndexed { index, failure ->
            client.restoredUser = profile()
            client.restoreFailure = failure
            val model = SnapperViewModel(settings, { client }, "https://snapper.example", false, pendingOrders = store)
                .also { models.put("expired$index", it) }
            advanceUntilIdle()
            assertFalse(model.state.value.restorePending)
            assertNull(model.state.value.user)
            assertEquals(UiError.SESSION_EXPIRED, model.state.value.error)
            assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
        }
    }

    @Test
    fun signInDuringARetriedRestoreClosesItsGenerationSoALateRestoreCannotReturn() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreFailure = IOException("offline")
        val model = model()
        advanceUntilIdle()
        assertTrue(model.state.value.restorePending)
        client.restoreDelay = 1_000
        model.refresh()
        runCurrent()
        assertTrue(model.state.value.isLoading)
        model.actions.clearError()
        advanceUntilIdle()
        assertNull(model.state.value.user)
        assertFalse(model.state.value.restorePending)
        assertFalse(model.state.value.isLoading)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
        client.restoreDelay = 0
        model.login("bob", "secret")
        advanceUntilIdle()
        assertEquals(profile(), model.state.value.user)
    }

    @Test
    fun aRetriedRestoreThatFailsAgainAfterSignInCannotPullTheUserBack() = runTest(dispatcher) {
        client.restoreFailure = IOException("offline")
        val model = model()
        advanceUntilIdle()
        client.restoreDelay = 1_000
        client.restoreFailure = IOException("still offline")
        model.refresh()
        runCurrent()
        model.actions.clearError()
        advanceUntilIdle()
        assertFalse(model.state.value.restorePending)
        assertNull(model.state.value.error)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
    }

    @Test
    fun logoutDuringTheInitialRestoreKeepsTheUserSignedOut() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreDelay = 1_000
        val model = model()
        runCurrent()
        assertEquals(ShellPhase.RESTORING, shellPhase(model.state.value))
        model.logout()
        advanceUntilIdle()
        assertNull(model.state.value.user)
        assertFalse(model.state.value.restorePending)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
    }

    @Test
    fun aCancelledRestoreLeavesNoPendingRetry() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.restoreFailure = CancellationException("superseded")
        val model = model()
        advanceUntilIdle()
        assertFalse(model.state.value.restorePending)
        assertNull(model.state.value.user)
        client.restoreDelay = 1_000
        val cancelled = SnapperViewModel(settings, { client }, "https://snapper.example", false, pendingOrders = store)
            .also { models.put("cancelled", it) }
        runCurrent()
        models.clear()
        advanceUntilIdle()
        assertNull(cancelled.state.value.user)
        assertFalse(cancelled.state.value.restorePending)
    }

    @Test
    fun aSnapshotFailureOnARestoredAlertDetailFailsWithRetryInsteadOfNotFound() = runTest(dispatcher) {
        client.restoredUser = profile()
        client.beforeSnapshot = { throw IOException("snapshot down") }
        val model = model()
        advanceUntilIdle()
        assertEquals(profile(), model.state.value.user)
        assertNull(model.state.value.snapshot)
        assertEquals(UiError.NETWORK, model.state.value.error)
        assertEquals(DetailPhase.FAILED, alertDetailPhase(model.state.value, "alert-a"))
        client.beforeSnapshot = {}
        model.refresh()
        advanceUntilIdle()
        assertEquals(DetailPhase.EMPTY, alertDetailPhase(model.state.value, "alert-a"))
    }

    @Test
    fun expiredRestoreGoesToLoginWithoutAPendingRetry() = runTest(dispatcher) {
        client.restoredUser = null
        val model = model()
        advanceUntilIdle()
        assertFalse(model.state.value.restorePending)
        assertEquals(ShellPhase.LOGIN, shellPhase(model.state.value))
    }

    private fun cancelKey(model: SnapperViewModel, order: OrderDto): OrderCancelKey = requireNotNull(orderCancelKey(order, model.state.value))

    private fun tradingProfile(): UserDto = profile().copy(effectivePermissions = listOf("read:market_data", "create:orders", "cancel:orders"))

    private fun readyOrder(model: SnapperViewModel) {
        model.openOrder()
        dispatcher.scheduler.advanceUntilIdle()
        val draft = requireNotNull(model.state.value.orders.draft)
        model.updateOrderDraft(draft.copy(instrumentPublicId = "instrument-a", quantity = "0.1234567890123456789", price = "100"))
        model.reviewOrder()
    }

    @Test
    fun creationRequiresKnownSelectedWalletAndExplicitPermissionsWithoutFallback() = runTest(dispatcher) {
        client.restoredUser = tradingProfile().copy(role = "admin", effectivePermissions = listOf("read:market_data"))
        val model = model()
        advanceUntilIdle()
        model.openOrder()
        advanceUntilIdle()
        assertNull(model.state.value.orders.draft)
        assertEquals(0, client.exchangeCalls)
        client.user.value = tradingProfile().copy(activeWalletPublicId = null)
        runCurrent()
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        client.user.value = tradingProfile()
        runCurrent()
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        model.refresh()
        advanceUntilIdle()
        client.exchangeAction = { emptyList() }
        model.openOrder()
        advanceUntilIdle()
        assertTrue(model.state.value.orders.exchanges.isEmpty())
        assertEquals("", model.state.value.orders.draft?.exchange)
        assertFalse(model.state.value.orders.canReview)
        assertTrue(client.instrumentRequests.isEmpty())
    }

    @Test
    fun duplicateSubmitSendsOneImmutableIntentAndAcceptanceSurvivesRefreshFailure() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val review = requireNotNull(model.state.value.orders.review)
        client.createAction = { delay(100); plan() }
        client.beforeSnapshot = { throw IOException("Snapshot unavailable") }
        model.submitOrder()
        model.submitOrder()
        model.updateOrderDraft(OrderDraft(quantity = "99"))
        advanceUntilIdle()
        assertEquals(listOf(review.body), client.created)
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
        assertTrue(model.state.value.orders.snapshotRefreshFailed)
        assertNull(model.state.value.orders.review)
        assertNull(model.state.value.error)
    }

    private suspend fun unknownOrder(model: SnapperViewModel): CreateOrderPayload {
        readyOrder(model)
        val body = requireNotNull(model.state.value.orders.review).body
        client.createAction = { throw OrderOutcomeUnknownException(IOException("Lost response")) }
        model.submitOrder()
        dispatcher.scheduler.advanceUntilIdle()
        return body
    }

    @Test
    fun writeAheadPersistsSendingBeforeTheRequestAndAFailedSaveSendsNothing() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        slots.failSave = true
        model.submitOrder()
        advanceUntilIdle()
        assertTrue(client.created.isEmpty())
        assertEquals(OrderIssue.SAVE_FAILED, model.state.value.orders.issue)
        slots.failSave = false
        var phase: PendingPhase? = null
        client.createAction = { phase = slots.read(namespace).record?.phase; plan() }
        model.submitOrder()
        advanceUntilIdle()
        assertEquals(PendingPhase.SENDING, phase)
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
        assertNull(slots.read(namespace).record)
    }

    @Test
    fun unknownCreateBlocksNewKeysAndRetryReplaysTheExactPersistedPayload() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val body = unknownOrder(model)
        val unresolved = requireNotNull(model.state.value.orders.unresolved)
        assertEquals(body, unresolved.body)
        assertTrue(unresolved.canRetry)
        assertNull(model.state.value.orders.review)
        assertEquals(PendingPhase.UNKNOWN, slots.read(namespace).record?.phase)
        model.openOrder()
        model.reviewOrder()
        model.submitOrder()
        advanceUntilIdle()
        assertNull(model.state.value.orders.draft)
        assertEquals(1, client.created.size)
        client.createAction = { plan() }
        model.submitOrder(retry = true)
        advanceUntilIdle()
        assertEquals(listOf(body, body), client.created)
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
        assertNull(model.state.value.orders.unresolved)
        assertNull(slots.read(namespace).record)
    }

    @Test
    fun reviewKeepsTheKeyForTheSamePayloadAndADefiniteFirstRejectionReleasesIt() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val first = requireNotNull(model.state.value.orders.review).body
        model.editOrder()
        model.reviewOrder()
        assertEquals(first.idempotencyKey, model.state.value.orders.review?.body?.idempotencyKey)
        client.createAction = { throw OrderRejectedException(422, "caps_violation") }
        model.submitOrder()
        advanceUntilIdle()
        assertEquals(OrderIssue.CAPS_VIOLATION, model.state.value.orders.issue)
        assertNull(model.state.value.orders.unresolved)
        assertNull(slots.read(namespace).record)
        model.editOrder()
        model.updateOrderDraft(requireNotNull(model.state.value.orders.draft).copy(quantity = "2"))
        model.reviewOrder()
        assertTrue(first.idempotencyKey != model.state.value.orders.review?.body?.idempotencyKey)
    }

    @Test
    fun resultMatrixForFirstAttemptsAndRetries() = runTest(dispatcher) {
        val unknown = { cause: Exception -> OrderOutcomeUnknownException(cause) }
        val http = { code: Int -> HttpException(Response.error<Unit>(code, "x".toResponseBody())) }
        val cases = listOf(
            null to listOf(CreateResult.CREATED, CreateResult.CREATED),
            OrderRejectedException(409) to listOf(CreateResult.ALREADY_SUBMITTED, CreateResult.ALREADY_SUBMITTED),
            OrderRejectedException(409, "idempotency_key_reused") to listOf(CreateResult.ALREADY_SUBMITTED, CreateResult.ALREADY_SUBMITTED),
            OrderRejectedException(422, "caps_violation") to listOf(CreateResult.REJECTED, CreateResult.UNKNOWN),
            OrderRejectedException(403) to listOf(CreateResult.REJECTED, CreateResult.UNKNOWN),
            OrderRejectedException(401) to listOf(CreateResult.UNKNOWN, CreateResult.UNKNOWN),
            unknown(http(408)) to listOf(CreateResult.UNKNOWN, CreateResult.UNKNOWN),
            unknown(http(503)) to listOf(CreateResult.UNKNOWN, CreateResult.UNKNOWN),
            unknown(IOException("Reset")) to listOf(CreateResult.UNKNOWN, CreateResult.UNKNOWN),
            unknown(SerializationException("Bad body")) to listOf(CreateResult.UNKNOWN, CreateResult.UNKNOWN),
        )
        for ((error, expected) in cases) for (retry in listOf(false, true)) {
            slots.remove(namespace)
            client.restoredUser = tradingProfile()
            val model = model()
            advanceUntilIdle()
            if (retry) unknownOrder(model) else readyOrder(model)
            client.createAction = { error?.let { throw it }; plan() }
            model.submitOrder(retry)
            advanceUntilIdle()
            val result = expected[if (retry) 1 else 0]
            val record = slots.read(namespace).record
            val message = "$error retry=$retry"
            assertEquals(message, result in setOf(CreateResult.UNKNOWN, CreateResult.ALREADY_SUBMITTED), record != null)
            assertEquals(message, result == CreateResult.ALREADY_SUBMITTED, record?.alreadySubmitted == true)
            assertEquals(message, record != null, model.state.value.orders.unresolved != null)
            assertEquals(message, result == CreateResult.UNKNOWN, model.state.value.orders.unresolved?.canRetry == true)
            assertEquals(message, if (result == CreateResult.CREATED) OrderOutcome.CREATED else null, model.state.value.orders.outcome)
            assertEquals(message, result == CreateResult.REJECTED, model.state.value.orders.review != null)
            if (record != null) assertEquals(message, client.created.first().idempotencyKey, record.idempotencyKey)
            client.created.clear()
            models.clear()
        }
    }

    @Test
    fun retryCapsRejectionStaysUnknownWithTheSameKey() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val body = unknownOrder(model)
        client.createAction = { throw OrderRejectedException(422, "caps_violation") }
        model.submitOrder(retry = true)
        advanceUntilIdle()
        assertEquals(OrderIssue.CAPS_VIOLATION, model.state.value.orders.issue)
        assertTrue(requireNotNull(model.state.value.orders.unresolved).canRetry)
        assertEquals(1, slots.read(namespace).record?.attempts)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        assertEquals(listOf(body, body), client.created)
    }

    @Test
    fun retryIsBoundToTheExactScopeAndParkedIntentsCanStillBeAcknowledged() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        unknownOrder(model)
        for (changed in listOf(tradingProfile().copy(activeWalletPublicId = "wallet-b"), tradingProfile().copy(delegatePublicId = "delegate"),
            tradingProfile().copy(primaryOperatorPublicId = "desk"), tradingProfile().copy(effectivePermissions = listOf("create:orders")))) {
            client.user.value = changed
            runCurrent()
            assertFalse(requireNotNull(model.state.value.orders.unresolved).canRetry)
            model.submitOrder(retry = true)
            advanceUntilIdle()
            assertEquals(1, client.created.size)
        }
        client.user.value = tradingProfile()
        runCurrent()
        assertTrue(requireNotNull(model.state.value.orders.unresolved).canRetry)
        client.user.value = tradingProfile().copy(activeWalletPublicId = "gone")
        runCurrent()
        assertNull(model.state.value.snapshot)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(model.state.value.orders.unresolved)
        assertNull(slots.read(namespace).record)
    }

    @Test
    fun scopeChangeDuringSubmitParksTheIntentAndTheLateResultStillUpdatesTheStore() = runTest(dispatcher) {
        for (fail in listOf(false, true)) {
            slots.remove(namespace)
            client.restoredUser = tradingProfile()
            val model = model()
            advanceUntilIdle()
            readyOrder(model)
            client.createAction = { withContext(NonCancellable) { delay(100); if (fail) throw OrderOutcomeUnknownException(IOException("Late")); plan() } }
            model.submitOrder()
            runCurrent()
            client.user.value = tradingProfile().copy(effectivePermissions = emptyList())
            runCurrent()
            assertFalse(requireNotNull(model.state.value.orders.unresolved).canRetry)
            advanceUntilIdle()
            assertEquals(fail, slots.read(namespace).record != null)
            assertEquals(fail, model.state.value.orders.unresolved != null)
            assertNull(model.state.value.orders.outcome)
            models.clear()
        }
    }

    @Test
    fun restoreShowsSendingAsUnknownOnlyForTheSameIdentityAndBackend() = runTest(dispatcher) {
        val body = requireNotNull(OrderForm.build(OrderDraft("kraken", "instrument-a", quantity = "1", price = "2"), instrument(),
            WalletDto("wallet-a", "Selected wallet", isPaper = true), "persisted-key"))
        val record = PendingOrderRecord.create("https://snapper.example", OrderScope.from(tradingProfile()), "Selected wallet",
            body, encodeOrderWire(Envelope(body, type = "create_order_command")), 0L)
        slots.write(record)
        client.restoredUser = tradingProfile().copy(publicId = "someone-else")
        val stranger = model()
        advanceUntilIdle()
        assertNull(stranger.state.value.orders.unresolved)
        models.clear()
        client.restoredUser = tradingProfile()
        val other = model("https://other.example")
        advanceUntilIdle()
        assertNull(other.state.value.orders.unresolved)
        models.clear()
        val restored = model()
        advanceUntilIdle()
        val unresolved = requireNotNull(restored.state.value.orders.unresolved)
        assertTrue(unresolved.canRetry)
        assertEquals("persisted-key", unresolved.body?.idempotencyKey)
        restored.submitOrder(retry = true)
        advanceUntilIdle()
        assertEquals(listOf("persisted-key"), client.created.map { it.idempotencyKey })
    }

    @Test
    fun unreadableRecordIsAcknowledgeOnlyThenDeleted() = runTest(dispatcher) {
        slots.unreadable = true
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val unresolved = requireNotNull(model.state.value.orders.unresolved)
        assertFalse(unresolved.canRetry)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertTrue(slots.deleted.contains(namespace))
        assertNull(model.state.value.orders.unresolved)
    }

    @Test
    fun logoutWarnsButKeepsTheRecordAndTheSameIdentityGetsItBack() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        unknownOrder(model)
        assertTrue(model.state.value.orders.unresolved != null)
        model.logout()
        advanceUntilIdle()
        assertNull(model.state.value.user)
        assertNull(model.state.value.orders.unresolved)
        assertTrue(slots.read(namespace).record != null)
        client.loginAction = { tradingProfile() }
        model.login("alice", "secret")
        advanceUntilIdle()
        assertTrue(requireNotNull(model.state.value.orders.unresolved).canRetry)
    }

    @Test
    fun twoViewModelsShareTheStoreAndOnlyTheFirstReservesTheSlot() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val first = model()
        val second = SnapperViewModel(settings, { client }, "https://snapper.example", false, pendingOrders = store)
            .also { models.put("second", it) }
        advanceUntilIdle()
        readyOrder(first)
        readyOrder(second)
        val sent = requireNotNull(first.state.value.orders.review).body
        client.createAction = { delay(100); throw OrderOutcomeUnknownException(IOException("Lost")) }
        first.submitOrder()
        second.submitOrder()
        advanceUntilIdle()
        assertEquals(listOf(sent), client.created)
        assertEquals(sent.idempotencyKey, slots.read(namespace).record?.idempotencyKey)
        assertFalse(second.state.value.orders.isSubmitting)
        assertEquals(sent, second.state.value.orders.unresolved?.body)
    }

    private fun secondModel(): SnapperViewModel = SnapperViewModel(settings, { client }, "https://snapper.example", false, pendingOrders = store)
        .also { models.put("second-${models.keys().size}", it) }

    @Test
    fun anotherInstanceCannotRetryOrAcknowledgeALiveSend() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val first = model()
        val second = secondModel()
        advanceUntilIdle()
        val body = unknownOrder(first)
        assertTrue(requireNotNull(second.state.value.orders.unresolved).canRetry)
        client.createAction = { delay(100); plan() }
        first.submitOrder(retry = true)
        runCurrent()
        val seen = requireNotNull(second.state.value.orders.unresolved)
        assertTrue(seen.busy)
        assertFalse(seen.canRetry)
        second.submitOrder(retry = true)
        second.actions.orders.acknowledgeUnknown()
        runCurrent()
        assertEquals(body.idempotencyKey, slots.read(namespace).record?.idempotencyKey)
        advanceUntilIdle()
        assertEquals(listOf(body, body), client.created)
        assertNull(slots.read(namespace).record)
        assertNull(second.state.value.orders.unresolved)
    }

    @Test
    fun unreadableAcknowledgeIsRefusedWhileASendIsLiveInTheSameNamespace() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val first = model()
        val second = secondModel()
        advanceUntilIdle()
        readyOrder(first)
        client.createAction = { delay(100); throw OrderOutcomeUnknownException(IOException("Lost")) }
        first.submitOrder()
        runCurrent()
        assertEquals(setOf(namespace), store.state.value.inFlight)
        slots.unreadable = true
        second.actions.orders.checkStatus()
        runCurrent()
        val seen = requireNotNull(second.state.value.orders.unresolved)
        assertNull(seen.body)
        assertTrue(seen.busy)
        second.actions.orders.acknowledgeUnknown()
        first.actions.orders.acknowledgeUnknown()
        runCurrent()
        assertTrue(slots.deleted.isEmpty())
        slots.unreadable = false
        advanceUntilIdle()
        assertTrue(slots.read(namespace).record != null)
        assertTrue(slots.deleted.isEmpty())
        assertTrue(store.state.value.inFlight.isEmpty())
    }

    @Test
    fun acknowledgeOrRetryCancelledBeforeItStartsLeavesNoClaim() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val first = model()
        advanceUntilIdle()
        unknownOrder(first)
        first.actions.orders.acknowledgeUnknown()
        first.submitOrder(retry = true)
        models.clear()
        advanceUntilIdle()
        assertTrue(store.state.value.inFlight.isEmpty())
        assertEquals(1, client.created.size)
        val second = secondModel()
        advanceUntilIdle()
        second.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(slots.read(namespace).record)
    }

    @Test
    fun sharedSlotFlowUpdatesTheOtherInstanceLive() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val first = model()
        val second = secondModel()
        advanceUntilIdle()
        assertNull(second.state.value.orders.unresolved)
        readyOrder(first)
        client.createAction = { delay(100); throw OrderOutcomeUnknownException(IOException("Lost")) }
        first.submitOrder()
        runCurrent()
        assertTrue(requireNotNull(second.state.value.orders.unresolved).busy)
        second.openOrder()
        assertNull(second.state.value.orders.draft)
        advanceUntilIdle()
        assertTrue(requireNotNull(second.state.value.orders.unresolved).canRetry)
        first.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(second.state.value.orders.unresolved)
    }

    @Test
    fun settleStorageFailureKeepsTheSlotGatedAndClearLocalRecordRetries() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        slots.failRemove = true
        model.submitOrder()
        advanceUntilIdle()
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
        val stuck = requireNotNull(model.state.value.orders.unresolved)
        assertEquals(PendingOutcome.CREATED, stuck.knownOutcome)
        assertFalse(stuck.canRetry)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertEquals(OrderIssue.SAVE_FAILED, model.state.value.orders.issue)
        assertTrue(slots.read(namespace).record != null)
        slots.failRemove = false
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(slots.read(namespace).record)
        assertNull(model.state.value.orders.unresolved)
        assertEquals(1, client.created.size)
    }

    @Test
    fun aRefusedAcknowledgeKeepsTheSlotGatedAndReportsTheFailure() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        unknownOrder(model)
        assertTrue(requireNotNull(model.state.value.orders.unresolved).body != null)
        slots.unreadable = true
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertTrue(slots.deleted.isEmpty())
        assertEquals(OrderIssue.SAVE_FAILED, model.state.value.orders.issue)
        val stuck = requireNotNull(model.state.value.orders.unresolved)
        assertNull(stuck.body)
        assertFalse(stuck.canRetry)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertEquals(listOf(namespace), slots.deleted)
        assertNull(model.state.value.orders.unresolved)
        assertNull(model.state.value.orders.issue)
    }

    @Test
    fun aRefusedRollbackOfAnUnsentReservationKeepsTheSlotGated() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        slots.afterWrite = {
            slots.afterWrite = {}
            client.user.value = tradingProfile().copy(effectivePermissions = listOf("create:orders"))
            slots.unreadableAfterReads = 1
        }
        model.submitOrder()
        advanceUntilIdle()
        assertTrue(client.created.isEmpty())
        assertTrue(slots.deleted.isEmpty())
        assertFalse(model.state.value.orders.isSubmitting)
        assertEquals(OrderIssue.SAVE_FAILED, model.state.value.orders.issue)
        val stuck = requireNotNull(model.state.value.orders.unresolved)
        assertNull(stuck.body)
        assertFalse(stuck.canRetry)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertEquals(listOf(namespace), slots.deleted)
        assertNull(model.state.value.orders.unresolved)
    }

    @Test
    fun aRefusedSettleRemembersTheOutcomeAndARestoredSlotStillRefusesRetry() = runTest(dispatcher) {
        for (error in listOf(null, OrderRejectedException(409))) {
            slots.remove(namespace)
            slots.deleted.clear()
            client.created.clear()
            client.restoredUser = tradingProfile()
            val model = model()
            advanceUntilIdle()
            readyOrder(model)
            val key = requireNotNull(model.state.value.orders.review).body.idempotencyKey
            client.createAction = { slots.unreadable = true; error?.let { throw it }; plan() }
            model.submitOrder()
            advanceUntilIdle()
            val expected = if (error == null) PendingOutcome.CREATED else PendingOutcome.ALREADY_SUBMITTED
            assertEquals("$error", PendingRecovery(key, expected), store.state.value.recoveries[namespace])
            assertTrue("$error", slots.deleted.isEmpty())
            slots.unreadable = false
            model.actions.orders.checkStatus()
            advanceUntilIdle()
            val restored = requireNotNull(model.state.value.orders.unresolved)
            assertEquals("$error", key, restored.body?.idempotencyKey)
            assertEquals("$error", expected, restored.knownOutcome)
            assertEquals("$error", error != null, restored.alreadySubmitted)
            assertFalse("$error", restored.canRetry)
            model.submitOrder(retry = true)
            advanceUntilIdle()
            assertEquals("$error", 1, client.created.size)
            model.openOrder()
            assertNull("$error", model.state.value.orders.draft)
            model.actions.orders.acknowledgeUnknown()
            advanceUntilIdle()
            assertEquals("$error", listOf(namespace), slots.deleted)
            assertNull("$error", model.state.value.orders.unresolved)
            assertTrue("$error", store.state.value.recoveries.isEmpty())
            models.clear()
        }
    }

    @Test
    fun aRefusedSettleOnAnEmptySlotGatesNewCreatesUntilAcknowledged() = runTest(dispatcher) {
        val cases = listOf(null to PendingOutcome.CREATED, OrderRejectedException(409) to PendingOutcome.ALREADY_SUBMITTED,
            OrderOutcomeUnknownException(IOException("Lost")) to PendingOutcome.UNKNOWN)
        for ((error, expected) in cases) {
            client.restoredUser = tradingProfile()
            val model = model()
            advanceUntilIdle()
            readyOrder(model)
            val key = requireNotNull(model.state.value.orders.review).body.idempotencyKey
            client.createAction = { slots.remove(namespace); error?.let { throw it }; plan() }
            model.submitOrder()
            advanceUntilIdle()
            assertNull("$error", slots.read(namespace).record)
            assertEquals("$error", PendingRecovery(key, expected), store.state.value.recoveries[namespace])
            val stuck = requireNotNull(model.state.value.orders.unresolved)
            assertEquals("$error", expected, stuck.knownOutcome)
            assertEquals("$error", expected == PendingOutcome.ALREADY_SUBMITTED, stuck.alreadySubmitted)
            assertFalse("$error", stuck.canRetry)
            model.actions.orders.checkStatus()
            advanceUntilIdle()
            assertTrue("$error", model.state.value.orders.unresolved != null)
            model.openOrder()
            assertNull("$error", model.state.value.orders.draft)
            model.actions.orders.acknowledgeUnknown()
            advanceUntilIdle()
            assertNull("$error", model.state.value.orders.unresolved)
            assertTrue("$error", store.state.value.recoveries.isEmpty())
            model.openOrder()
            advanceUntilIdle()
            assertTrue("$error", model.state.value.orders.draft != null)
            models.clear()
        }
    }

    @Test
    fun aRecoveryEntrySurvivesARestartAndGatesCreatesUntilAcknowledged() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val key = requireNotNull(model.state.value.orders.review).body.idempotencyKey
        client.createAction = { slots.remove(namespace); plan() }
        model.submitOrder()
        advanceUntilIdle()
        assertEquals(PendingRecovery(key, PendingOutcome.CREATED), slots.readRecovery(namespace))
        models.clear()
        val restarted = SnapperViewModel(settings, { client }, "https://snapper.example", false,
            pendingOrders = PendingOrderStore(slots, dispatcher)).also { models.put("restarted", it) }
        advanceUntilIdle()
        val restored = requireNotNull(restarted.state.value.orders.unresolved)
        assertEquals(PendingOutcome.CREATED, restored.knownOutcome)
        assertFalse(restored.canRetry)
        restarted.openOrder()
        assertNull(restarted.state.value.orders.draft)
        restarted.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(slots.readRecovery(namespace))
        assertNull(restarted.state.value.orders.unresolved)
        restarted.openOrder()
        advanceUntilIdle()
        assertTrue(restarted.state.value.orders.draft != null)
    }

    /**
     * The view model is torn down while the send is in flight; the settle then finds the slot emptied. The refused
     * settle, the recovery entry and its tombstone still land before the claim is released.
     */
    @Test
    fun aViewModelTornDownDuringTheSendStillPersistsTheRecoveryTombstone() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val key = requireNotNull(model.state.value.orders.review).body.idempotencyKey
        client.createAction = { withContext(NonCancellable) { delay(100); slots.remove(namespace); plan() } }
        model.submitOrder()
        runCurrent()
        assertEquals(setOf(namespace), store.state.value.inFlight)
        models.clear()
        advanceUntilIdle()
        assertEquals(PendingRecovery(key, PendingOutcome.CREATED), slots.readRecovery(namespace))
        assertEquals(PendingRecovery(key, PendingOutcome.CREATED), store.state.value.recoveries[namespace])
        assertTrue(store.state.value.inFlight.isEmpty())
    }

    @Test
    fun anUnreadableTombstoneAfterARestartGatesCreatesUntilCleared() = runTest(dispatcher) {
        slots.writeRecovery(namespace, PendingRecovery.UNREADABLE)
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val stuck = requireNotNull(model.state.value.orders.unresolved)
        assertEquals(PendingOutcome.UNKNOWN, stuck.knownOutcome)
        assertFalse(stuck.canRetry)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        model.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(slots.readRecovery(namespace))
        assertNull(model.state.value.orders.unresolved)
        model.openOrder()
        advanceUntilIdle()
        assertTrue(model.state.value.orders.draft != null)
    }

    @Test
    fun anUnreadableSlotAfterARefused409ShowsAlreadySubmittedWithoutRetry() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        val second = secondModel()
        advanceUntilIdle()
        readyOrder(model)
        val key = requireNotNull(model.state.value.orders.review).body.idempotencyKey
        client.createAction = { slots.unreadable = true; throw OrderRejectedException(409, "idempotency_key_reused") }
        model.submitOrder()
        advanceUntilIdle()
        for (seen in listOf(model, second)) {
            val unresolved = requireNotNull(seen.state.value.orders.unresolved)
            assertNull(unresolved.body)
            assertTrue(unresolved.alreadySubmitted)
            assertEquals(PendingOutcome.ALREADY_SUBMITTED, unresolved.knownOutcome)
            assertFalse(unresolved.canRetry)
        }
        assertEquals(PendingRecovery(key, PendingOutcome.ALREADY_SUBMITTED), store.state.value.recoveries[namespace])
        second.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertEquals(listOf(namespace), slots.deleted)
        assertNull(model.state.value.orders.unresolved)
        assertTrue(store.state.value.recoveries.isEmpty())
    }

    @Test
    fun alreadySubmittedSurvivesARestartAndOffersOnlyAcknowledge() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        client.createAction = { throw OrderRejectedException(409, "idempotency_key_reused") }
        model.submitOrder()
        advanceUntilIdle()
        assertTrue(requireNotNull(model.state.value.orders.unresolved).alreadySubmitted)
        models.clear()
        val restarted = SnapperViewModel(settings, { client }, "https://snapper.example", false,
            pendingOrders = PendingOrderStore(slots, dispatcher)).also { models.put("restarted", it) }
        advanceUntilIdle()
        val restored = requireNotNull(restarted.state.value.orders.unresolved)
        assertTrue(restored.alreadySubmitted)
        assertFalse(restored.canRetry)
        assertNull(restored.knownOutcome)
        restarted.submitOrder(retry = true)
        advanceUntilIdle()
        assertEquals(1, client.created.size)
        restarted.actions.orders.acknowledgeUnknown()
        advanceUntilIdle()
        assertNull(slots.read(namespace).record)
        assertNull(restarted.state.value.orders.unresolved)
    }

    @Test
    fun retryCannotDoubleFireAndTheGateCoversCancelWalletAndLogout() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val body = unknownOrder(model)
        client.createAction = { delay(100); plan() }
        model.submitOrder(retry = true)
        model.submitOrder(retry = true)
        assertTrue(model.state.value.orders.isSubmitting)
        model.requestOrderCancel(requireNotNull(orderCancelKey(OrderDto("order-a", "client-order-a", "BTC-USD", "kraken", "buy", "open", "limit",
            BigDecimal.ONE, BigDecimal.ZERO, "2026-10-15T00:00:00Z", walletPublicId = "wallet-a", planPublicId = "plan-a"), model.state.value)))
        model.selectWallet("wallet-b")
        model.logout()
        runCurrent()
        assertNull(model.state.value.orders.cancel)
        assertEquals("wallet-a", model.state.value.user?.activeWalletPublicId)
        advanceUntilIdle()
        assertEquals(listOf(body, body), client.created)
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
    }

    @Test
    fun confirmDispatchesOnlyWithTheTokenOfTheCurrentReview() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val stale = requireNotNull(model.state.value.orders.review).token
        model.editOrder()
        model.submitOrder(token = stale)
        model.reviewOrder()
        val current = requireNotNull(model.state.value.orders.review)
        model.submitOrder(token = stale)
        advanceUntilIdle()
        assertTrue(client.created.isEmpty())
        model.actions.orders.confirm(current.token)
        advanceUntilIdle()
        assertEquals(listOf(current.body), client.created)
    }

    @Test
    fun firstPostReturning401StaysUnknownAndTheSameIdentityGetsItBack() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        client.createAction = { client.user.value = null; throw OrderRejectedException(401) }
        model.submitOrder()
        advanceUntilIdle()
        assertNull(model.state.value.user)
        assertEquals(PendingPhase.UNKNOWN, slots.read(namespace).record?.phase)
        client.loginAction = { tradingProfile() }
        model.login("alice", "secret")
        advanceUntilIdle()
        assertTrue(requireNotNull(model.state.value.orders.unresolved).canRetry)
    }

    @Test
    fun walletChangeClearsReviewedIntentBeforeSelectionFinishes() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        client.selectionAction = { delay(100); tradingProfile().copy(activeWalletPublicId = it) }
        model.selectWallet("wallet-b")
        assertEquals(OrderFlowState(), model.state.value.orders)
        model.submitOrder()
        advanceUntilIdle()
        assertTrue(client.created.isEmpty())
    }

    @Test
    fun exchangeRoundTripRejectsLateSuccessAndLateFailure() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        client.exchangeAction = { listOf("kraken", "other") }
        val model = model()
        advanceUntilIdle()
        model.openOrder()
        advanceUntilIdle()
        var count = 0
        client.instrumentAction = { exchange ->
            val call = ++count
            withContext(NonCancellable) {
                delay(if (call == 3) 10 else 100)
                if (call == 2) throw IOException("Old exchange failed")
                listOf(instrument(exchange).copy(symbol = "version-$call"))
            }
        }
        model.selectOrderExchange("kraken")
        runCurrent()
        model.selectOrderExchange("other")
        runCurrent()
        model.selectOrderExchange("kraken")
        advanceUntilIdle()
        assertEquals("version-3", model.state.value.orders.instruments.single().symbol)
        assertNull(model.state.value.orders.issue)
        assertFalse(model.state.value.orders.loadingCatalog)
    }

    @Test
    fun catalogueFailureRecoversAndLogoutDropsUncooperativeLookup() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        client.exchangeAction = { throw IOException("No catalogue") }
        val model = model()
        advanceUntilIdle()
        model.openOrder()
        advanceUntilIdle()
        assertEquals(OrderIssue.CATALOG, model.state.value.orders.issue)
        client.exchangeAction = { listOf("kraken") }
        model.retryOrderCatalog()
        advanceUntilIdle()
        assertNull(model.state.value.orders.issue)
        assertEquals("BTC-USD", model.state.value.orders.instruments.single().symbol)
        client.instrumentAction = { withContext(NonCancellable) { delay(100); listOf(instrument(it)) } }
        model.selectOrderExchange("kraken")
        runCurrent()
        model.logout()
        advanceUntilIdle()
        assertEquals(OrderFlowState(), model.state.value.orders)
    }

    @Test
    fun cancelRequiresCurrentOpenRowAndConfirmationAndRejectsDoubleTap() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val order = requireNotNull(model.state.value.snapshot).orders.single()
        model.requestOrderCancel(cancelKey(model, order.copy(planPublicId = null)))
        assertNull(model.state.value.orders.cancel)
        model.requestOrderCancel(cancelKey(model, order))
        val pending = requireNotNull(model.state.value.orders.cancel)
        assertEquals(order, pending.order)
        assertTrue(client.cancelled.isEmpty())
        client.cancelAction = { delay(100); plan() }
        model.confirmOrderCancel(pending.token)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf(order), client.cancelled)
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
    }

    @Test
    fun cancelConfirmationRechecksRowAndScopeAndAmbiguousCancelDoesNotRetry() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        val order = requireNotNull(model.state.value.snapshot).orders.single()
        model.requestOrderCancel(cancelKey(model, order))
        val stale = requireNotNull(model.state.value.orders.cancel)
        client.orderStatus = "filled"
        model.refresh()
        advanceUntilIdle()
        model.confirmOrderCancel(stale.token)
        assertTrue(client.cancelled.isEmpty())
        assertEquals(OrderIssue.STALE_CANCEL, model.state.value.orders.issue)
        model.dismissOrderCancel()
        client.orderStatus = "open"
        model.refresh()
        advanceUntilIdle()
        model.requestOrderCancel(cancelKey(model, order))
        val pending = requireNotNull(model.state.value.orders.cancel)
        client.cancelAction = { throw OrderOutcomeUnknownException(IOException("No reply")) }
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf(order), model.state.value.orders.unknownCancels.map { it.order })
        model.confirmOrderCancel(pending.token)
        model.requestOrderCancel(cancelKey(model, order))
        assertNull(model.state.value.orders.cancel)
        model.submitOrder(retry = true)
        advanceUntilIdle()
        assertEquals(1, client.cancelled.size)
    }

    @Test
    fun knownRejectionCodesRemainVisibleWithoutAutomaticRetries() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        val failures = listOf(
            OrderRejectedException(403) to OrderIssue.FORBIDDEN,
            OrderRejectedException(422, "unknown_instrument") to OrderIssue.UNKNOWN_INSTRUMENT,
            OrderRejectedException(422, "instrument_market_data_only") to OrderIssue.OBSERVATION_ONLY,
            OrderRejectedException(400) to OrderIssue.REJECTED,
            IllegalArgumentException("Invalid payload") to OrderIssue.INVALID_FORM,
        )
        for ((failure, issue) in failures) {
            client.createAction = { throw failure }
            model.submitOrder()
            advanceUntilIdle()
            assertEquals(issue, model.state.value.orders.issue)
            assertNull(model.state.value.orders.outcome)
        }
        assertEquals(failures.size, client.created.size)
        client.createAction = { throw OrderScopeChangedException() }
        model.submitOrder()
        advanceUntilIdle()
        assertNull(model.state.value.orders.review)
        assertEquals(OrderIssue.SESSION_CHANGED, model.state.value.orders.issue)
        model.actions.orders.clearResult()
        assertEquals(OrderFlowState(), model.state.value.orders)
    }

    @Test
    fun revokedScopeBeforeObserverRunsCannotSubmitCreateOrCancel() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        client.user.value = tradingProfile().copy(activeWalletPublicId = "wallet-b")
        model.submitOrder()
        assertEquals(OrderFlowState(), model.state.value.orders)
        advanceUntilIdle()
        assertTrue(client.created.isEmpty())
        client.user.value = tradingProfile()
        advanceUntilIdle()
        model.refresh()
        advanceUntilIdle()
        val order = requireNotNull(model.state.value.snapshot).orders.single()
        model.requestOrderCancel(cancelKey(model, order))
        val token = requireNotNull(model.state.value.orders.cancel).token
        client.user.value = tradingProfile().copy(effectivePermissions = emptyList())
        model.confirmOrderCancel(token)
        assertEquals(OrderFlowState(), model.state.value.orders)
        advanceUntilIdle()
        assertTrue(client.cancelled.isEmpty())
    }

    @Test
    fun reviewedDraftIsDismissibleButBusySubmissionAndLateLogoutResultCannotRestoreIt() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        model.actions.orders.dismiss()
        assertEquals(OrderFlowState(), model.state.value.orders)
        readyOrder(model)
        client.createAction = { withContext(NonCancellable) { delay(100); plan() } }
        model.submitOrder()
        runCurrent()
        model.actions.orders.dismiss()
        assertTrue(model.state.value.orders.isSubmitting)
        model.logout()
        assertTrue(model.state.value.orders.isSubmitting)
        advanceUntilIdle()
        assertEquals(OrderOutcome.CREATED, model.state.value.orders.outcome)
        assertNull(slots.read(namespace).record)
        model.logout()
        advanceUntilIdle()
        assertNull(model.state.value.user)
    }

    @Test
    fun instrumentsFailureCanRetryWithoutKeepingOldSelection() = runTest(dispatcher) {
        client.restoredUser = tradingProfile()
        val model = model()
        advanceUntilIdle()
        readyOrder(model)
        model.editOrder()
        client.instrumentAction = { throw IOException("Unavailable") }
        model.selectOrderExchange("kraken")
        assertEquals("", model.state.value.orders.draft?.instrumentPublicId)
        assertTrue(model.state.value.orders.instruments.isEmpty())
        advanceUntilIdle()
        assertEquals(OrderIssue.CATALOG, model.state.value.orders.issue)
        client.instrumentAction = { listOf(instrument(it)) }
        model.retryOrderCatalog()
        advanceUntilIdle()
        assertNull(model.state.value.orders.issue)
        assertEquals(1, model.state.value.orders.instruments.size)
    }
}

private class FakeSettingsStore : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(null))
    override suspend fun updateDisplayPreferences(transform: (ch.snapper.android.data.DisplayPreferences) -> ch.snapper.android.data.DisplayPreferences): ch.snapper.android.data.DisplayPreferences {
        val updated = transform(preferences.value.displayPreferences)
        preferences.value = preferences.value.copy(displayPreferences = updated)
        return updated
    }

    override suspend fun setBackendUrl(origin: String) {
        preferences.value = preferences.value.copy(backendUrl = origin)
    }
    override suspend fun setLocale(code: String) {
        preferences.value = preferences.value.withLocale(code)
    }
}

private class FakeSessionClient : SessionClient {
    override val user = MutableStateFlow<UserDto?>(null)
    var restoredUser: UserDto? = null
    var loginAction: suspend () -> UserDto = { profile() }
    var selectionAction: suspend (String?) -> UserDto = { profile().copy(activeWalletPublicId = it) }
    var logoutAction: suspend () -> Unit = {}
    var candleAction: suspend (String) -> List<CandleDto> = { listOf(candle(it)) }
    var beforeSnapshot: suspend () -> Unit = {}
    var exchangeAction: suspend () -> List<String> = { listOf("kraken") }
    var instrumentAction: suspend (String) -> List<InstrumentDto> = { listOf(instrument(it)) }
    var createAction: suspend () -> ExecutionPlanDto = { plan() }
    var cancelAction: suspend () -> ExecutionPlanDto = { plan() }
    var orderStatus = "open"
    var exchangeCalls = 0
    val instrumentRequests = mutableListOf<String>()
    val created = mutableListOf<CreateOrderPayload>()
    val cancelled = mutableListOf<OrderDto>()
    var snapshotCalls = 0
    var logoutCalls = 0
    var closed = false
    val candleRequests = mutableListOf<String>()

    /** Thrown once by the next [restore], as a backend that cannot be reached would. */
    var restoreFailure: Exception? = null

    /** Holds the next [restore] in flight this long, so a test can act while it runs. */
    var restoreDelay = 0L

    override suspend fun restore(): UserDto? {
        if (restoreDelay > 0) delay(restoreDelay)
        restoreFailure?.let { restoreFailure = null; throw it }
        return restoredUser.also { user.value = it }
    }
    override suspend fun login(username: String, password: String, rememberMe: Boolean): UserDto =
        loginAction().also { user.value = it }
    override suspend fun selectWallet(publicId: String?): UserDto = selectionAction(publicId).also { user.value = it }
    override suspend fun logout() {
        logoutCalls++
        logoutAction()
        user.value = null
    }
    override suspend fun snapshot(): DashboardSnapshot {
        snapshotCalls++
        beforeSnapshot()
        val current = requireNotNull(user.value)
        val wallet = WalletDto(requireNotNull(current.activeWalletPublicId), "Selected wallet", isPaper = true)
        val order = OrderDto(
            "order-a", "client-order-a", "BTC-USD", "kraken", "buy", orderStatus, "limit",
            BigDecimal.ONE, BigDecimal.ZERO, "2026-10-15T00:00:00Z", walletPublicId = wallet.publicId, planPublicId = "plan-a",
        )
        return DashboardSnapshot(current, listOf(wallet), emptyList(), listOf(order), emptyList())
    }
    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int): List<CandleDto> {
        candleRequests.add(instrument)
        return candleAction(instrument)
    }
    override fun close() {
        closed = true
    }
    override suspend fun orderExchanges(scope: OrderScope): List<String> {
        exchangeCalls++
        return exchangeAction()
    }
    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> {
        instrumentRequests.add(exchange)
        return instrumentAction(exchange)
    }
    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto {
        created.add(payload)
        return createAction()
    }
    override suspend fun cancelOrder(scope: OrderScope, order: OrderDto): ExecutionPlanDto {
        cancelled.add(order)
        return cancelAction()
    }
}

private fun instrument(exchange: String = "kraken") = InstrumentDto("instrument-a", "symbol-a", "BTC-USD", exchange, true, true)
private fun plan() = ExecutionPlanDto("plan-a", "pending", "wallet-a")

private fun profile() = UserDto(
    "alice", "viewer", activeWalletPublicId = "wallet-a", effectivePermissions = listOf("read:market_data"),
)

private fun candle(instrument: String) = CandleDto(
    instrument, "kraken", "1h", "2026-10-15T00:00:00Z",
    BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN,
)

private class TestSlots : PendingSlots {
    private val inner = MemoryPendingSlots()
    var failSave = false
    var failRemove = false
    var unreadable = false
    val deleted = mutableListOf<String>()
    var afterWrite: () -> Unit = {}
    var unreadableAfterReads = -1
    override fun read(namespace: String): PendingLoad {
        if (unreadableAfterReads >= 0 && unreadableAfterReads-- == 0) unreadable = true
        return if (unreadable) PendingLoad(null, true) else inner.read(namespace)
    }
    override fun write(record: PendingOrderRecord) {
        if (failSave) throw IOException("Disk full")
        inner.write(record)
        afterWrite()
    }
    override fun remove(namespace: String) {
        if (failRemove) throw IOException("Disk full")
        deleted.add(namespace)
        unreadable = false
        inner.remove(namespace)
    }
    override fun readRecovery(namespace: String): PendingRecovery? = inner.readRecovery(namespace)
    override fun writeRecovery(namespace: String, recovery: PendingRecovery) = inner.writeRecovery(namespace, recovery)
    override fun removeRecovery(namespace: String) = inner.removeRecovery(namespace)
}
