package ch.snapper.android

import androidx.lifecycle.ViewModelStore
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.ExecutionPlanDto
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.MemoryPendingSlots
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderOutcomeUnknownException
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.OrderScopeChangedException
import ch.snapper.android.data.PendingOrderStore
import ch.snapper.android.data.SessionClient
import ch.snapper.android.data.SessionExpiredException
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.serialization.SerializationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The cancel state machine (design note section 2.2): invariants I8 to I12, I14 and I16 on the cancel path. */
@OptIn(ExperimentalCoroutinesApi::class)
class SnapperViewModelCancelTest {
    private val dispatcher = StandardTestDispatcher()
    private val models = ViewModelStore()
    private val client = CancelSessionClient()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        models.clear()
        Dispatchers.resetMain()
    }

    private fun ready(): SnapperViewModel {
        client.restoredUser = trader()
        val model = SnapperViewModel(CancelSettings(), { client }, "https://snapper.example", false,
            pendingOrders = PendingOrderStore(MemoryPendingSlots(), dispatcher)).also { models.put("cancel", it) }
        dispatcher.scheduler.advanceUntilIdle()
        return model
    }

    private fun SnapperViewModel.key(order: OrderDto = row("order-a", "plan-a")): OrderCancelKey =
        requireNotNull(orderCancelKey(order, state.value))

    private fun SnapperViewModel.open(order: OrderDto = row("order-a", "plan-a")): PendingCancel {
        requestOrderCancel(key(order))
        return requireNotNull(state.value.orders.cancel)
    }

    private fun SnapperViewModel.reload() {
        refresh()
        dispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun i8KeyCarriesBindingBackendScopeAndGenerationAndOnlyTheCurrentOneOpensTheDialog() = runTest(dispatcher) {
        val model = ready()
        val key = model.key()
        assertEquals(OrderCancelBinding.of(row("order-a", "plan-a")), key.order)
        assertEquals("plan-a", key.order.planPublicId)
        assertEquals("https://snapper.example", key.backendUrl)
        assertEquals(OrderScope.from(trader()), key.scope)
        assertEquals(model.state.value.sessionGeneration, key.generation)
        for (stale in listOf(key.copy(backendUrl = "https://other.example"), key.copy(scope = key.scope.copy(activeWalletPublicId = "wallet-b")),
            key.copy(generation = key.generation + 1), key.copy(scope = key.scope.copy(effectivePermissions = setOf("cancel:orders"))))) {
            model.requestOrderCancel(stale)
            assertNull(model.state.value.orders.cancel)
            assertEquals(OrderIssue.STALE_CANCEL, model.state.value.orders.issue)
        }
        model.requestOrderCancel(key)
        assertEquals(row("order-a", "plan-a"), model.state.value.orders.cancel?.order)
        assertTrue(client.cancelled.isEmpty())
    }

    @Test
    fun i8StaleRowCallbackAfterReloginToTheSameAccountCannotBindToTheNewSession() = runTest(dispatcher) {
        val model = ready()
        val old = model.key()
        model.logout()
        advanceUntilIdle()
        model.login("trader", "secret")
        advanceUntilIdle()
        assertEquals(old.scope, OrderScope.from(requireNotNull(model.state.value.user)))
        assertTrue(model.state.value.sessionGeneration > old.generation)
        model.requestOrderCancel(old)
        assertNull(model.state.value.orders.cancel)
        model.requestOrderCancel(model.key())
        val pending = requireNotNull(model.state.value.orders.cancel)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf("plan-a"), client.cancelled.map { it.planPublicId })
    }

    @Test
    fun i8AndI9ASwappedPlanIsNeverCancelled() = runTest(dispatcher) {
        val model = ready()
        val offered = model.key()
        client.orders = listOf(row("order-a", "plan-b"))
        model.reload()
        model.requestOrderCancel(offered)
        assertNull(model.state.value.orders.cancel)
        assertEquals(OrderIssue.STALE_CANCEL, model.state.value.orders.issue)
        client.orders = listOf(row("order-a", "plan-a"))
        model.reload()
        val pending = model.open()
        client.orders = listOf(row("order-a", "plan-b"))
        model.reload()
        assertEquals(CancelPhase.FAILED, model.state.value.orders.cancel?.phase)
        assertEquals(OrderIssue.STALE_CANCEL, model.state.value.orders.issue)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertTrue(client.cancelled.isEmpty())
        model.dismissOrderCancel()
        assertNull(model.state.value.orders.cancel)
    }

    @Test
    fun i9ConfirmSendsThePlanOfTheRowReResolvedAtTapTimeAndFollowsFillProgress() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        val filling = row("order-a", "plan-a").copy(status = "partially_filled", filledSize = BigDecimal("0.4"))
        client.orders = listOf(filling)
        model.reload()
        assertEquals(CancelPhase.CONFIRMING, model.state.value.orders.cancel?.phase)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf(filling), client.cancelled)
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
    }

    @Test
    fun i9AmendedSizeOrPriceIsADifferentOrder() = runTest(dispatcher) {
        val model = ready()
        for (amended in listOf(row("order-a", "plan-a").copy(size = BigDecimal("2")), row("order-a", "plan-a").copy(price = BigDecimal("99")))) {
            client.orders = listOf(row("order-a", "plan-a"))
            model.reload()
            val pending = model.open()
            client.orders = listOf(amended)
            model.reload()
            model.confirmOrderCancel(pending.token)
            assertEquals(OrderIssue.STALE_CANCEL, model.state.value.orders.issue)
            model.dismissOrderCancel()
        }
        advanceUntilIdle()
        assertTrue(client.cancelled.isEmpty())
    }

    @Test
    fun i9UnknownCancelResolvesOnlyOnTheSameTargetTerminalOrAbsent() = runTest(dispatcher) {
        val model = ready()
        unknownCancel(model)
        val cases = listOf(
            listOf(row("order-a", "plan-a")) to false,
            listOf(row("order-a", "plan-b").copy(status = "cancelled")) to false,
            listOf(row("order-a", "plan-b")) to false,
            listOf(row("order-a", "plan-a").copy(status = "pending_cancel")) to false,
            listOf(row("order-a", "plan-a").copy(status = "cancelled")) to true,
        )
        for ((orders, resolved) in cases) {
            client.orders = orders
            model.reload()
            assertEquals("$orders", resolved, model.state.value.orders.unknownCancels.isEmpty())
        }
        client.orders = listOf(row("order-a", "plan-a"))
        model.reload()
        unknownCancel(model)
        client.orders = listOf(row("order-b", "plan-b"))
        model.reload()
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        assertEquals(2, client.cancelled.size)
    }

    @Test
    fun i9UnknownCancelIsResolvedOnlyInItsOwnScopeAndGeneration() {
        val key = OrderCancelKey(OrderCancelBinding.of(row("order-a", "plan-a")), "https://snapper.example", OrderScope.from(trader()), 3)
        val flow = OrderFlowState(unknownCancels = listOf(UnknownCancel(row("order-a", "plan-a"), key)))
        val gone = DashboardSnapshot(trader(), listOf(wallet()), emptyList(), emptyList(), emptyList())
        assertTrue(reconcileCancels(flow, gone, "https://snapper.example", 3).unknownCancels.isEmpty())
        assertEquals(flow, reconcileCancels(flow, gone, "https://snapper.example", 4))
        assertEquals(flow, reconcileCancels(flow, gone, "https://other.example", 3))
        val otherWallet = gone.copy(user = trader().copy(activeWalletPublicId = "wallet-b"))
        assertEquals(flow, reconcileCancels(flow, otherWallet, "https://snapper.example", 3))
    }

    @Test
    fun i9UnknownCancelBlocksOnlyTheSameTargetAndNeverLaterCancelsOfOtherOrders() = runTest(dispatcher) {
        val model = ready()
        client.orders = listOf(row("order-a", "plan-a"), row("order-b", "plan-b"))
        model.reload()
        unknownCancel(model)
        model.requestOrderCancel(model.key())
        assertNull(model.state.value.orders.cancel)
        val other = model.open(row("order-b", "plan-b"))
        model.confirmOrderCancel(other.token)
        advanceUntilIdle()
        assertEquals(listOf("plan-a", "plan-b"), client.cancelled.map { it.planPublicId })
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
        assertEquals(1, model.state.value.orders.unknownCancels.size)
        model.acknowledgeOrderCancel(model.state.value.orders.unknownCancels.single().key)
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        model.requestOrderCancel(model.key())
        assertEquals("plan-a", model.state.value.orders.cancel?.order?.planPublicId)
    }

    @Test
    fun i10ConfirmIsRefusedWhileARefreshIsInFlightAndASwapDuringItSendsNothing() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        val gate = CompletableDeferred<Unit>()
        client.snapshotGate = gate
        client.orders = listOf(row("order-a", "plan-b"))
        model.refresh()
        runCurrent()
        assertTrue(model.state.value.isLoading)
        model.confirmOrderCancel(pending.token)
        runCurrent()
        assertTrue(client.cancelled.isEmpty())
        assertEquals(CancelPhase.CONFIRMING, model.state.value.orders.cancel?.phase)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(CancelPhase.FAILED, model.state.value.orders.cancel?.phase)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertTrue(client.cancelled.isEmpty())
    }

    @Test
    fun i10ConfirmAfterAnUnchangedRefreshStillSendsOnce() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        val gate = CompletableDeferred<Unit>()
        client.snapshotGate = gate
        model.refresh()
        runCurrent()
        model.confirmOrderCancel(pending.token)
        gate.complete(Unit)
        advanceUntilIdle()
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf("plan-a"), client.cancelled.map { it.planPublicId })
    }

    @Test
    fun i11ASecondSwipeNeverReplacesThePendingDialog() = runTest(dispatcher) {
        val model = ready()
        client.orders = listOf(row("order-a", "plan-a"), row("order-b", "plan-b"))
        model.reload()
        val first = model.open()
        model.requestOrderCancel(model.key(row("order-b", "plan-b")))
        model.requestOrderCancel(model.key())
        assertEquals(first, model.state.value.orders.cancel)
        model.openOrder()
        assertNull(model.state.value.orders.draft)
        assertEquals(first, model.state.value.orders.cancel)
    }

    @Test
    fun i11DialogAsTokenCanNeverCancelB() = runTest(dispatcher) {
        val model = ready()
        client.orders = listOf(row("order-a", "plan-a"), row("order-b", "plan-b"))
        model.reload()
        val first = model.open()
        model.dismissOrderCancel()
        val second = model.open(row("order-b", "plan-b"))
        assertFalse(first.token == second.token)
        model.confirmOrderCancel(first.token)
        model.confirmOrderCancel(second.token + 1)
        advanceUntilIdle()
        assertTrue(client.cancelled.isEmpty())
        assertEquals(CancelPhase.CONFIRMING, model.state.value.orders.cancel?.phase)
    }

    @Test
    fun i11TheFirstConfirmSpendsTheTokenAndMutationsAreSingleFlight() = runTest(dispatcher) {
        val model = ready()
        client.orders = listOf(row("order-a", "plan-a"), row("order-b", "plan-b"))
        model.reload()
        val pending = model.open()
        client.cancelAction = { withContext(NonCancellable) { delay(100); plan() } }
        model.confirmOrderCancel(pending.token)
        model.confirmOrderCancel(pending.token)
        assertTrue(model.state.value.orders.isSubmitting)
        model.dismissOrderCancel()
        model.requestOrderCancel(model.key(row("order-b", "plan-b")))
        model.openOrder()
        model.selectWallet("wallet-b")
        model.logout()
        assertEquals(CancelPhase.SUBMITTING, model.state.value.orders.cancel?.phase)
        assertNull(model.state.value.orders.draft)
        assertEquals("wallet-a", model.state.value.user?.activeWalletPublicId)
        advanceUntilIdle()
        assertEquals(listOf("plan-a"), client.cancelled.map { it.planPublicId })
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
        model.openOrder()
        advanceUntilIdle()
        assertTrue(model.state.value.orders.draft != null)
        model.requestOrderCancel(model.key())
        assertNull(model.state.value.orders.cancel)
    }

    @Test
    fun cancelResultMatrixInTheViewModel() = runTest(dispatcher) {
        val model = ready()
        val cases = listOf<Pair<Exception?, Pair<CancelPhase?, OrderIssue?>>>(
            null to (null to null),
            OrderRejectedException(404) to (CancelPhase.FAILED to OrderIssue.CANCEL_FAILED),
            OrderRejectedException(409) to (CancelPhase.FAILED to OrderIssue.CANCEL_FAILED),
            OrderRejectedException(400) to (CancelPhase.FAILED to OrderIssue.CANCEL_FAILED),
            OrderRejectedException(403) to (CancelPhase.FAILED to OrderIssue.FORBIDDEN),
            OrderRejectedException(422, "caps_violation") to (CancelPhase.FAILED to OrderIssue.CAPS_VIOLATION),
            OrderScopeChangedException() to (null to OrderIssue.SESSION_CHANGED),
            IllegalArgumentException("Select a wallet first") to (null to OrderIssue.SESSION_CHANGED),
        )
        for ((failure, expected) in cases) {
            val pending = model.open()
            client.cancelAction = { failure?.let { throw it } ?: plan() }
            model.confirmOrderCancel(pending.token)
            advanceUntilIdle()
            val flow = model.state.value.orders
            assertEquals("$failure", expected, flow.cancel?.phase to flow.issue)
            assertFalse(flow.isSubmitting)
            assertTrue(flow.unknownCancels.isEmpty())
            if (failure == null) assertEquals(OrderOutcome.CANCEL_REQUESTED, flow.outcome)
            model.dismissOrderCancel()
            model.actions.orders.clearResult()
        }
        val unknown = listOf(OrderRejectedException(401), OrderOutcomeUnknownException(IOException("408")),
            OrderOutcomeUnknownException(SerializationException("Malformed")), IOException("Reset"), SessionExpiredException())
        for (failure in unknown) {
            val pending = model.open()
            client.cancelAction = { throw failure }
            model.confirmOrderCancel(pending.token)
            advanceUntilIdle()
            val flow = model.state.value.orders
            assertNull("$failure", flow.cancel)
            assertEquals("$failure", listOf("plan-a"), flow.unknownCancels.map { it.key.order.planPublicId })
            model.acknowledgeOrderCancel(flow.unknownCancels.single().key)
        }
        assertEquals(cases.size + unknown.size, client.cancelled.size)
    }

    @Test
    fun i12AndI14ACancelInFlightDuringAServerScopeChangeLeavesTheClearedNoticeAndItsLateResultIsDropped() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        client.cancelAction = { withContext(NonCancellable) { delay(100); plan() } }
        model.confirmOrderCancel(pending.token)
        runCurrent()
        client.user.value = trader().copy(activeWalletPublicId = "wallet-b")
        runCurrent()
        assertTrue(model.state.value.cancelCleared)
        assertNull(model.state.value.orders.cancel)
        assertFalse(model.state.value.orders.isSubmitting)
        advanceUntilIdle()
        assertNull(model.state.value.orders.outcome)
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        model.actions.orders.dismissCancelCleared()
        assertFalse(model.state.value.cancelCleared)
    }

    @Test
    fun i14UnknownCancelIsNeverSilentlyDroppedByAConfirmedScopeChangeLogoutOrExpiry() = runTest(dispatcher) {
        val model = ready()
        unknownCancel(model)
        model.selectWallet("wallet-b")
        assertFalse(model.state.value.cancelCleared)
        assertEquals(1, model.state.value.orders.unknownCancels.size)
        advanceUntilIdle()
        assertTrue(model.state.value.cancelCleared)
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        model.actions.orders.dismissCancelCleared()
        model.selectWallet("wallet-a")
        advanceUntilIdle()
        assertFalse(model.state.value.cancelCleared)
        unknownCancel(model)
        model.logout()
        assertTrue(model.state.value.cancelCleared)
        advanceUntilIdle()
        model.login("trader", "secret")
        advanceUntilIdle()
        assertTrue(model.state.value.cancelCleared)
        model.actions.orders.dismissCancelCleared()
        unknownCancel(model)
        client.user.value = null
        runCurrent()
        assertTrue(model.state.value.cancelCleared)
    }

    @Test
    fun i14ClearedNoticeSurvivesLogoutExpiryPermissionLossAndLaterOrderActionsUntilDismissed() = runTest(dispatcher) {
        val model = ready()
        unknownCancel(model)
        client.user.value = trader().copy(effectivePermissions = listOf("read:orders"))
        runCurrent()
        assertTrue(model.state.value.cancelCleared)
        client.user.value = trader()
        model.refresh()
        advanceUntilIdle()
        val pending = model.open()
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
        model.actions.orders.clearResult()
        model.openOrder()
        advanceUntilIdle()
        model.actions.orders.dismiss()
        assertTrue(model.state.value.cancelCleared)
        model.logout()
        advanceUntilIdle()
        assertTrue(model.state.value.cancelCleared)
        model.login("trader", "secret")
        advanceUntilIdle()
        client.user.value = null
        runCurrent()
        assertTrue(model.state.value.cancelCleared)
        model.actions.orders.dismissCancelCleared()
        assertFalse(model.state.value.cancelCleared)
    }

    @Test
    fun i14ARejectedWalletSwitchKeepsTheUnknownCancelAndItsBlock() = runTest(dispatcher) {
        val model = ready()
        unknownCancel(model)
        client.selectAction = { throw IOException("Switch refused") }
        model.selectWallet("wallet-b")
        advanceUntilIdle()
        assertEquals("wallet-a", model.state.value.user?.activeWalletPublicId)
        assertFalse(model.state.value.cancelCleared)
        assertEquals(1, model.state.value.orders.unknownCancels.size)
        model.reload()
        model.requestOrderCancel(model.key())
        assertNull(model.state.value.orders.cancel)
        client.orders = listOf(row("order-a", "plan-a").copy(status = "cancelled"))
        model.reload()
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        assertEquals(1, client.cancelled.size)
    }

    @Test
    fun i9AFullPageMissingTheOrderStaysUnknownAndOnlyAProvablyCompletePageResolvesByAbsence() {
        val key = OrderCancelKey(OrderCancelBinding.of(row("order-a", "plan-a")), "https://snapper.example", OrderScope.from(trader()), 0)
        val flow = OrderFlowState(unknownCancels = listOf(UnknownCancel(row("order-a", "plan-a"), key)))
        fun page(size: Int, user: UserDto = trader()) = DashboardSnapshot(user, listOf(wallet()), emptyList(),
            List(size) { row("other-$it", "plan-other-$it") }, emptyList())
        assertEquals(flow, reconcileCancels(flow, page(ch.snapper.android.data.ORDERS_PAGE_LIMIT), "https://snapper.example", 0))
        assertTrue(reconcileCancels(flow, page(ch.snapper.android.data.ORDERS_PAGE_LIMIT - 1), "https://snapper.example", 0).unknownCancels.isEmpty())
        val blind = trader().copy(effectivePermissions = listOf("read:market_data", "create:orders", "cancel:orders"))
        val blindFlow = flow.copy(unknownCancels = flow.unknownCancels.map { it.copy(key = it.key.copy(scope = OrderScope.from(blind))) })
        assertEquals(blindFlow, reconcileCancels(blindFlow, page(0, blind), "https://snapper.example", 0))
        val terminal = page(ch.snapper.android.data.ORDERS_PAGE_LIMIT - 1).let { it.copy(orders = it.orders + row("order-a", "plan-a").copy(status = "filled")) }
        assertTrue(reconcileCancels(flow, terminal, "https://snapper.example", 0).unknownCancels.isEmpty())
    }

    @Test
    fun i9AFullPageInTheViewModelKeepsTheUnknownCancel() = runTest(dispatcher) {
        val model = ready()
        unknownCancel(model)
        client.orders = List(ch.snapper.android.data.ORDERS_PAGE_LIMIT) { row("newer-$it", "plan-newer-$it") }
        model.reload()
        assertEquals(1, model.state.value.orders.unknownCancels.size)
    }

    @Test
    fun i10PostSuccessReloadGatesCancelUntilItSettlesAndASwappedPlanIsNeverPostedAgain() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        val gate = CompletableDeferred<Unit>()
        client.cancelAction = { client.snapshotGate = gate; plan() }
        model.confirmOrderCancel(pending.token)
        runCurrent()
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
        assertTrue(model.state.value.isLoading)
        client.orders = listOf(row("order-a", "plan-b"))
        val stale = model.key()
        model.requestOrderCancel(stale)
        assertNull(model.state.value.orders.cancel)
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(model.state.value.isLoading)
        assertEquals("plan-b", model.state.value.snapshot?.orders?.single()?.planPublicId)
        model.requestOrderCancel(stale)
        assertNull(model.state.value.orders.cancel)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf("plan-a"), client.cancelled.map { it.planPublicId })
    }

    @Test
    fun i10AcceptedTargetStaysBlockedWhenThePostSuccessReloadFailsUntilAFreshSnapshotIsPublished() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        client.cancelAction = { client.snapshotError = IOException("Reload failed"); plan() }
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(OrderOutcome.CANCEL_REQUESTED, model.state.value.orders.outcome)
        assertTrue(model.state.value.orders.snapshotRefreshFailed)
        assertFalse(model.state.value.isLoading)
        assertEquals("plan-a", model.state.value.snapshot?.orders?.single()?.planPublicId)
        model.requestOrderCancel(model.key())
        assertNull(model.state.value.orders.cancel)
        model.actions.orders.clearResult()
        model.actions.orders.dismiss()
        model.requestOrderCancel(model.key())
        assertNull(model.state.value.orders.cancel)
        advanceUntilIdle()
        assertEquals(1, client.cancelled.size)
        assertEquals(1, model.state.value.orders.requestedCancels.size)
        model.reload()
        assertTrue(model.state.value.orders.requestedCancels.isEmpty())
        model.requestOrderCancel(model.key())
        assertEquals("plan-a", model.state.value.orders.cancel?.order?.planPublicId)
    }

    @Test
    fun i10DismissingTheSuccessNoticeMidReloadStillPublishesTheFreshSnapshotAndNeverRepostsTheOldPlan() = runTest(dispatcher) {
        val model = ready()
        val pending = model.open()
        val gate = CompletableDeferred<Unit>()
        client.cancelAction = { client.snapshotGate = gate; plan() }
        model.confirmOrderCancel(pending.token)
        runCurrent()
        val stale = model.key()
        model.actions.orders.clearResult()
        assertNull(model.state.value.orders.outcome)
        model.actions.orders.dismiss()
        assertTrue(model.state.value.isLoading)
        client.orders = listOf(row("order-a", "plan-b"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(model.state.value.isLoading)
        assertEquals("plan-b", model.state.value.snapshot?.orders?.single()?.planPublicId)
        assertTrue(model.state.value.orders.requestedCancels.isEmpty())
        model.requestOrderCancel(stale)
        assertNull(model.state.value.orders.cancel)
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf("plan-a"), client.cancelled.map { it.planPublicId })
    }

    @Test
    fun preflightThatPublishesAScopeChangeAndThrowsIsNotSentAndRaisesNoClearedNotice() = runTest(dispatcher) {
        val model = ready()
        for (failure in listOf<Exception>(OrderScopeChangedException(), SessionExpiredException(), IOException("me failed"))) {
            client.user.value = trader()
            model.refresh()
            advanceUntilIdle()
            val pending = model.open()
            client.preflight = {
                client.user.value = trader().copy(activeWalletPublicId = "wallet-b")
                delay(1)
                throw failure
            }
            model.confirmOrderCancel(pending.token)
            advanceUntilIdle()
            assertFalse("$failure", model.state.value.cancelCleared)
            assertTrue("$failure", model.state.value.orders.unknownCancels.isEmpty())
            assertNull("$failure", model.state.value.orders.outcome)
            assertEquals("wallet-b", model.state.value.user?.activeWalletPublicId)
        }
        client.preflight = { throw IOException("me failed") }
        client.user.value = trader()
        model.refresh()
        advanceUntilIdle()
        val pending = model.open()
        model.confirmOrderCancel(pending.token)
        advanceUntilIdle()
        assertEquals(CancelPhase.FAILED, model.state.value.orders.cancel?.phase)
        assertEquals(OrderIssue.CANCEL_FAILED, model.state.value.orders.issue)
        assertTrue(model.state.value.orders.unknownCancels.isEmpty())
        assertTrue(client.cancelled.isEmpty())
    }

    @Test
    fun i16EveryEntryUsesTheSameRequestCancelKey() = runTest(dispatcher) {
        val model = ready()
        val order = requireNotNull(model.state.value.snapshot).orders.single()
        val key = requireNotNull(orderCancelKey(order, model.state.value))
        assertEquals(key, orderCancelKey(order.copy(status = "partially_filled", filledSize = BigDecimal("0.5")), model.state.value))
        assertNull(orderCancelKey(order, model.state.value.copy(user = null)))
        model.actions.orders.requestCancel(key)
        val pending = requireNotNull(model.state.value.orders.cancel)
        assertEquals(key, pending.key)
        model.actions.orders.confirmCancel(pending.token)
        advanceUntilIdle()
        assertEquals(listOf(order), client.cancelled)
    }

    private fun unknownCancel(model: SnapperViewModel) {
        val pending = model.open()
        client.cancelAction = { throw OrderOutcomeUnknownException(IOException("No reply")) }
        model.confirmOrderCancel(pending.token)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, model.state.value.orders.unknownCancels.size)
        client.cancelAction = { plan() }
    }
}

private fun trader() = UserDto("trader", "operator", publicId = "person-one", activeWalletPublicId = "wallet-a",
    effectivePermissions = listOf("read:orders", "read:market_data", "create:orders", "cancel:orders"))

private fun wallet(id: String = "wallet-a") = WalletDto(id, "Practice", isPaper = true)

private fun row(id: String, plan: String, wallet: String = "wallet-a") = OrderDto(id, "client-$id", "BTC-USD", "kraken", "buy", "open", "limit",
    BigDecimal("0.25"), BigDecimal.ZERO, "2026-10-15T12:00:00Z", price = BigDecimal("50000"), planPublicId = plan, walletPublicId = wallet)

private fun plan() = ExecutionPlanDto("plan-a", "cancel_requested", "wallet-a")

private class CancelSettings : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(null))
    override suspend fun updateDisplayPreferences(transform: (ch.snapper.android.data.DisplayPreferences) -> ch.snapper.android.data.DisplayPreferences) =
        transform(preferences.value.displayPreferences).also { preferences.value = preferences.value.copy(displayPreferences = it) }
    override suspend fun setBackendUrl(origin: String) {
        preferences.value = preferences.value.copy(backendUrl = origin)
    }
    override suspend fun setLanguage(language: String) {
        preferences.value = preferences.value.copy(language = language)
    }
}

private class CancelSessionClient : SessionClient {
    override val user = MutableStateFlow<UserDto?>(null)
    var restoredUser: UserDto? = null
    var orders = listOf(row("order-a", "plan-a"))
    var snapshotGate: CompletableDeferred<Unit>? = null
    var snapshotError: Exception? = null
    var cancelAction: suspend () -> ExecutionPlanDto = { plan() }
    val cancelled = mutableListOf<OrderDto>()

    override suspend fun restore(): UserDto? = restoredUser.also { user.value = it }
    override suspend fun login(username: String, password: String, rememberMe: Boolean): UserDto = trader().also { user.value = it }
    var selectAction: suspend (String?) -> UserDto = { trader().copy(activeWalletPublicId = it) }
    override suspend fun selectWallet(publicId: String?): UserDto = selectAction(publicId).also { user.value = it }
    override suspend fun logout() {
        user.value = null
    }
    override suspend fun snapshot(): DashboardSnapshot {
        snapshotGate?.let { snapshotGate = null; it.await() }
        snapshotError?.let { snapshotError = null; throw it }
        val current = requireNotNull(user.value)
        val selected = requireNotNull(current.activeWalletPublicId)
        return DashboardSnapshot(current, listOf(wallet(), wallet("wallet-b")), emptyList(),
            orders.filter { it.walletPublicId == selected }, emptyList())
    }
    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int): List<CandleDto> = emptyList()
    override fun close() = Unit
    override suspend fun orderExchanges(scope: OrderScope): List<String> = listOf("kraken")
    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> =
        listOf(InstrumentDto("instrument-a", "symbol-a", "BTC-USD", exchange, true, true))
    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto = plan()
    var preflight: suspend () -> Unit = {}
    override suspend fun cancelOrderTracked(scope: OrderScope, order: OrderDto, dispatched: () -> Unit): ExecutionPlanDto {
        preflight()
        dispatched()
        return cancelOrder(scope, order)
    }
    override suspend fun cancelOrder(scope: OrderScope, order: OrderDto): ExecutionPlanDto {
        cancelled.add(order)
        return cancelAction()
    }
}
