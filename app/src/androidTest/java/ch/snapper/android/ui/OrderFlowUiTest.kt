package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.CancelPhase
import ch.snapper.android.OrderActions
import ch.snapper.android.OrderCancelKey
import ch.snapper.android.OrderIssue
import ch.snapper.android.PendingCancel
import ch.snapper.android.UnknownCancel
import ch.snapper.android.orderCancelKey
import ch.snapper.android.OrderDraft
import ch.snapper.android.OrderFlowState
import ch.snapper.android.OrderForm
import ch.snapper.android.OrderOutcome
import ch.snapper.android.OrderReview
import ch.snapper.android.R
import ch.snapper.android.UnresolvedCreate
import ch.snapper.android.data.PendingOutcome
import java.time.Instant
import org.junit.Assert.assertTrue
import ch.snapper.android.UiError
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.ExecutionDto
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.records.OrderSegment
import ch.snapper.android.features.records.RecordsActions
import ch.snapper.android.features.records.RecordsState
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class OrderFlowUiTest : ComposeUiTest() {
    @get:Rule
    val compose = createComposeRule()

    private val wallet = WalletDto("wallet-paper", "Practice", isPaper = true)
    private val user = UserDto("trader", "operator", publicId = "person-one", activeWalletPublicId = wallet.publicId,
        effectivePermissions = listOf("read:orders", "read:market_data", "create:orders", "cancel:orders"))
    private val instrument = InstrumentDto("instrument-one", "symbol-one", "BTC-USD", "kraken", true, true)
    private val order = OrderDto("order-one", "client-one", "BTC-USD", "kraken", "buy", "open", "limit",
        BigDecimal("0.25"), BigDecimal.ZERO, "2026-10-15T12:00:00Z", price = BigDecimal("50000"),
        walletPublicId = wallet.publicId, planPublicId = "plan-one")

    private val fill = ExecutionDto("fill-one", "ETH-USD", "kraken", "sell", BigDecimal("0.5"), BigDecimal("123.45"),
        BigDecimal("0.01"), "USD", "filled", "2026-10-16T01:00:00Z", walletPublicId = wallet.publicId)

    private fun state(flow: OrderFlowState = OrderFlowState(), currentUser: UserDto = user,
        records: List<OrderDto> = listOf(order), segment: OrderSegment = OrderSegment.OPEN): AppUiState = AppUiState(user = currentUser,
        isRestoring = false, snapshot = DashboardSnapshot(currentUser, listOf(wallet), emptyList(), records, emptyList()), orders = flow,
        records = RecordsState(segment = segment))

    private fun actions(orders: OrderActions = OrderActions(), records: RecordsActions = RecordsActions()): AppActions =
        AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> }, orders, records = records)

    private fun text(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

    private fun swipe(id: String) = compose.onNodeWithTag("orders.row.$id").performTouchInput { swipeLeft() }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let {
        Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)
    }

    private fun key(order: OrderDto = this.order, current: AppUiState = state()): OrderCancelKey = requireNotNull(orderCancelKey(order, current))

    private fun pending(token: Long = 7, phase: CancelPhase = CancelPhase.CONFIRMING) = PendingCancel(order, key(), token, phase)

    private fun draftFlow(): OrderFlowState = OrderFlowState(draft = OrderDraft(exchange = "kraken"),
        exchanges = listOf("kraken"), instruments = listOf(instrument))

    private fun review(): OrderReview {
        val draft = OrderDraft("kraken", instrument.instrumentPublicId, quantity = "0.25", price = "50000")
        return OrderReview(requireNotNull(OrderForm.build(draft, instrument, wallet, "intent-one")), wallet.label, OrderScope.from(user))
    }

    @Test
    fun enterReviewAndConfirmPreservesPayloadAndDisablesDuplicateConfirmation() {
        val current = mutableStateOf(state())
        val submissions = mutableListOf<CreateOrderPayload>()
        val callbacks = OrderActions(
            open = { current.value = current.value.copy(orders = draftFlow()) },
            updateDraft = { draft -> current.value = current.value.copy(orders = current.value.orders.copy(draft = draft)) },
            review = {
                val flow = current.value.orders
                val body = requireNotNull(OrderForm.build(requireNotNull(flow.draft), instrument, wallet, "intent-one"))
                current.value = current.value.copy(orders = flow.copy(review = OrderReview(body, wallet.label, OrderScope.from(user))))
            },
            confirm = {
                submissions.add(requireNotNull(current.value.orders.review).body)
                current.value = current.value.copy(orders = current.value.orders.copy(isSubmitting = true))
            },
        )
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(callbacks)) } }
        tap("nav.orders")
        val plus = bounds("order.new")
        assertTrue(plus.left >= bounds("wallet.picker").right)
        assertTrue(plus.bottom <= bounds("nav.list").top)
        tap("order.new")
        compose.onNodeWithText(text(R.string.order_entry)).assertExists()
        compose.onNodeWithTag("order.review").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.instrument.instrument-one").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.quantity").performScrollTo().performTextInput("0.25")
        compose.onNodeWithTag("order.price").performScrollTo().performTextInput("50000")
        compose.onNodeWithTag("order.review").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Practice").assertExists()
        compose.onNodeWithText("Paper").assertExists()
        compose.onNodeWithTag("order.back").assertExists()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("order.confirm").fetchSemanticsNodes().any { SemanticsProperties.Disabled !in it.config } }
        compose.onNodeWithTag("order.confirm").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.confirm").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, submissions.size)
            assertEquals(review().body, submissions.single())
        }
    }

    @Test
    fun swipeHandsTheRowKeyAndConfirmCarriesTheDialogToken() {
        val current = mutableStateOf(state())
        val tokens = mutableListOf<Long>()
        val requested = mutableListOf<OrderCancelKey>()
        val callbacks = OrderActions(requestCancel = { selected ->
            requested.add(selected)
            current.value = current.value.copy(orders = OrderFlowState(cancel = PendingCancel(order, selected, 7)))
        }, confirmCancel = { token ->
            tokens.add(token)
            current.value = current.value.copy(orders = current.value.orders.copy(isSubmitting = true,
                cancel = current.value.orders.cancel?.copy(phase = CancelPhase.SUBMITTING)))
        })
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(callbacks)) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.cancel.order-one").assertDoesNotExist()
        swipe("order-one")
        compose.runOnIdle { assertEquals(listOf(key()), requested); assertTrue(tokens.isEmpty()) }
        compose.onNodeWithText(text(R.string.order_cancel_title)).assertExists()
        compose.onNodeWithText("Practice").assertExists()
        compose.onNodeWithTag("order.cancel.confirm").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.onNodeWithTag("order.cancel.dismiss").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf(7L), tokens) }
    }

    @Test
    fun deleteKeyAndTheAccessibilityActionHandTheSameKeyAsTheSwipe() {
        val requested = mutableListOf<OrderCancelKey>()
        compose.setContent { SnapperTheme { SnapperApp(state(), actions(OrderActions(requestCancel = { requested.add(it) }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("orders.row.order-one").requestFocus().assertIsFocused().performKeyInput { pressKey(Key.Delete) }
        val custom = compose.onNodeWithTag("orders.row.order-one").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle { custom.single { it.label == text(R.string.order_cancel_confirm) }.action() }
        compose.runOnIdle { assertEquals(listOf(key(), key()), requested) }
    }

    @Test
    fun deleteIsIgnoredWhileTheFormerCancelButtonWouldBeDisabled() {
        var requests = 0
        compose.setContent { SnapperTheme { SnapperApp(state(OrderFlowState(isSubmitting = true)), actions(OrderActions(requestCancel = { requests++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("orders.row.order-one").requestFocus().performKeyInput { pressKey(Key.Delete) }
        compose.runOnIdle { assertEquals(0, requests) }
    }

    @Test
    fun fillsRefreshReloadsTheSnapshotAndTheFills() {
        var snapshots = 0
        var fills = 0
        compose.setContent {
            SnapperTheme {
                LazyColumn {
                    ordersScreen(state(segment = OrderSegment.FILLS), OrderActions(), RecordsState(OrderSegment.FILLS, executions = listOf(fill)),
                        RecordsActions(refreshExecutions = { fills++ }), { snapshots++ })
                }
            }
        }
        tap("dashboard.refresh")
        compose.runOnIdle { assertEquals(1, snapshots); assertEquals(1, fills) }
    }

    @Test
    fun deniedPermissionsMissingWalletAndTerminalOrdersCannotMutate() {
        val current = mutableStateOf(state(currentUser = user.copy(effectivePermissions = listOf("read:orders"))))
        var requests = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(requestCancel = { requests++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.new").assertDoesNotExist()
        swipe("order-one")
        compose.runOnIdle { current.value = state(currentUser = user.copy(effectivePermissions = listOf("read:orders", "create:orders"))) }
        compose.onNodeWithTag("order.new").assertIsNotEnabled()
        compose.runOnIdle { current.value = state(currentUser = user.copy(activeWalletPublicId = null), records = listOf(order.copy(status = "filled")),
            segment = OrderSegment.RECENT) }
        compose.onNodeWithTag("order.new").assertIsNotEnabled()
        compose.onNodeWithTag("order.selectWallet").assertExists()
        swipe("order-one")
        compose.runOnIdle { current.value = state(records = listOf(order.copy(planPublicId = " "))) }
        swipe("order-one")
        compose.runOnIdle { current.value = state(segment = OrderSegment.RECENT) }
        swipe("order-one")
        compose.runOnIdle { assertEquals(0, requests) }
    }

    @Test
    fun scopeRerenderHidesOldConfirmationEvenBeforeStateReset() {
        val current = mutableStateOf(state(draftFlow().copy(review = review())))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions()) } }
        compose.onNodeWithTag("order.confirm").assertExists()
        compose.runOnIdle { current.value = current.value.copy(user = user.copy(publicId = "person-two")) }
        compose.onNodeWithTag("order.confirm").assertDoesNotExist()
        compose.runOnIdle { current.value = state(OrderFlowState(cancel = pending())) }
        compose.onNodeWithTag("order.cancel.confirm").assertExists()
        compose.runOnIdle { current.value = current.value.copy(user = user.copy(activeWalletPublicId = "another-wallet")) }
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
        compose.runOnIdle { current.value = state(OrderFlowState(cancel = pending())).copy(sessionGeneration = 1) }
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
    }

    @Test
    fun observationOnlyAndMismatchedInstrumentsAreDisabled() {
        val flow = draftFlow().copy(instruments = listOf(instrument.copy(canTrade = false),
            instrument.copy(instrumentPublicId = "wrong-exchange", exchange = "other"),
            instrument.copy(instrumentPublicId = "unresolved", instrumentResolved = false)))
        compose.setContent { SnapperTheme { SnapperApp(state(flow), actions()) } }
        compose.onNodeWithTag("order.instrument").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.instrument.instrument-one").assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument.wrong-exchange").assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument.unresolved").assertIsNotEnabled()
    }

    @Test
    fun confirmIsInADifferentRegionAndArmsOnlyAfterTheReviewSettles() {
        compose.mainClock.autoAdvance = false
        compose.setContent { SnapperTheme { SnapperApp(state(draftFlow().copy(review = review())), actions()) } }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("order.review").assertDoesNotExist()
        compose.onNodeWithTag("order.confirm").assertIsNotEnabled()
        val confirm = compose.onNodeWithTag("order.confirm").fetchSemanticsNode().boundsInRoot
        val back = compose.onNodeWithTag("order.back").fetchSemanticsNode().boundsInRoot
        assertTrue(confirm.bottom <= back.top)
        compose.mainClock.advanceTimeBy(CONFIRM_ARM_MILLIS - 100)
        compose.onNodeWithTag("order.confirm").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithTag("order.confirm").assertIsEnabled()
    }

    @Test
    fun unknownCreateOffersStatusRetryAndAcknowledgeButNoNewOrder() {
        var checks = 0
        var retries = 0
        var acknowledged = 0
        val unknown = UnresolvedCreate(review().body, wallet.label, Instant.now().minusSeconds(3 * 3600), canRetry = true)
        val current = mutableStateOf(state(OrderFlowState(unresolved = unknown)))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(checkStatus = { checks++ }, retry = { retries++ },
            acknowledgeUnknown = { acknowledged++ }))) } }
        compose.onNodeWithText("Submitted 3 hours ago").performScrollTo().assertExists()
        compose.onNodeWithTag("nav.orders").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.new").assertIsNotEnabled()
        compose.onNodeWithTag("nav.home").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.checkStatus").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.retry").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.unknown.warning").performScrollTo().assertExists()
        compose.onNodeWithTag("order.unknown.acknowledge").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(1, 1, 1), listOf(checks, retries, acknowledged)) }
        compose.runOnIdle { current.value = state(OrderFlowState(unresolved = unknown.copy(canRetry = false))) }
        compose.onNodeWithTag("order.retry").assertDoesNotExist()
        compose.onNodeWithTag("order.unresolved.parked").performScrollTo().assertExists()
        compose.onNodeWithTag("order.unknown.acknowledge").performScrollTo().assertIsEnabled()
        compose.runOnIdle { current.value = state(OrderFlowState(unresolved = unknown.copy(canRetry = false, busy = true))) }
        compose.onNodeWithTag("order.unresolved.busy").performScrollTo().assertExists()
        compose.onNodeWithTag("order.unknown.acknowledge").assertDoesNotExist()
        compose.runOnIdle { current.value = state(OrderFlowState(unresolved = unknown.copy(canRetry = false, knownOutcome = PendingOutcome.CREATED))) }
        compose.onNodeWithTag("order.unresolved.created").performScrollTo().assertExists()
        compose.onNodeWithTag("order.unknown.acknowledge").assertDoesNotExist()
        compose.onNodeWithTag("order.clearLocalRecord").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(2, acknowledged) }
        compose.runOnIdle { current.value = state(OrderFlowState(unresolved = unknown, isSubmitting = true)) }
        compose.onNodeWithTag("nav.orders").assertIsNotEnabled()
        compose.onNodeWithTag("order.retry").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun acceptedCancellationRemainsSuccessfulWhenSnapshotRefreshFailed() {
        compose.setContent { SnapperTheme { SnapperApp(state(OrderFlowState(outcome = OrderOutcome.CANCEL_REQUESTED,
            snapshotRefreshFailed = true)), actions()) } }
        compose.onNodeWithTag("nav.orders").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.outcome").assertExists()
        compose.onNodeWithText("Cancellation requested. Refresh to check the order status.").assertExists()
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
    }

    @Test
    fun swipeIsOffWhenevertheFormerCancelButtonWasDisabled() {
        val current = mutableStateOf(state().copy(isLoading = true))
        var requests = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(requestCancel = { requests++ }))) } }
        tap("nav.orders")
        swipe("order-one")
        compose.runOnIdle { current.value = state(OrderFlowState(unknownCancels = listOf(UnknownCancel(order, key())))) }
        swipe("order-one")
        compose.onNodeWithTag("order.cancelUnknown.check").performScrollTo().assertIsEnabled()
        compose.runOnIdle { current.value = state(draftFlow().copy(isDismissed = true)) }
        swipe("order-one")
        compose.runOnIdle { current.value = state(OrderFlowState(isSubmitting = true)) }
        swipe("order-one")
        compose.runOnIdle { assertEquals(0, requests); current.value = state() }
        swipe("order-one")
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun cancelConfirmIsDisabledDuringARefreshAndAStaleDialogOffersOnlyDismiss() {
        val current = mutableStateOf(state(OrderFlowState(cancel = pending())).copy(isLoading = true))
        val tokens = mutableListOf<Long>()
        var dismissed = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(confirmCancel = { tokens.add(it) },
            dismissCancel = { dismissed++ }))) } }
        compose.onNodeWithTag("order.cancel.refreshing").assertExists()
        compose.onNodeWithTag("order.cancel.confirm").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { current.value = current.value.copy(isLoading = false) }
        compose.onNodeWithTag("order.cancel.refreshing").assertDoesNotExist()
        compose.onNodeWithTag("order.cancel.confirm").performScrollTo().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals(listOf(7L), tokens)
            current.value = state(OrderFlowState(cancel = pending(phase = CancelPhase.FAILED), issue = OrderIssue.STALE_CANCEL))
        }
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.order_cancel_stale)).assertExists()
        compose.onNodeWithTag("order.cancel.dismiss").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun unknownCancelBlocksOnlyItsRowAndAClearedOneShowsAtShellLevelEvenSignedOutUntilDismissed() {
        val other = order.copy(publicId = "order-two", planPublicId = "plan-two")
        val unknown = UnknownCancel(order, key())
        val current = mutableStateOf(state(OrderFlowState(unknownCancels = listOf(unknown)), records = listOf(order, other)))
        val requested = mutableListOf<OrderCancelKey>()
        val acknowledged = mutableListOf<OrderCancelKey>()
        var cleared = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(requestCancel = { requested.add(it) },
            acknowledgeCancel = { acknowledged.add(it) }, dismissCancelCleared = { cleared++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.cancelUnknown.warning").performScrollTo().assertExists()
        compose.onNodeWithTag("orders.row.order-one").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CustomActions))
        swipe("order-one")
        swipe("order-two")
        compose.onNodeWithTag("order.cancelUnknown.acknowledge").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals(listOf(key(other, current.value)), requested)
            assertEquals(listOf(unknown.key), acknowledged)
            current.value = state().copy(cancelCleared = true)
        }
        compose.onNodeWithText(text(R.string.order_cancel_unknown_cleared)).assertExists()
        tap("nav.home")
        compose.onNodeWithTag("order.cleared").assertExists()
        compose.runOnIdle { current.value = AppUiState(isRestoring = false, cancelCleared = true) }
        compose.onNodeWithTag("order.cleared").assertExists()
        tap("order.cleared.dismiss")
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test
    fun rowShowsTheIosThreeLinesInOrder() {
        var size = ""
        var price = ""
        compose.setContent {
            size = stringResource(R.string.orders_row_size, BigDecimal("0.25").display())
            price = stringResource(R.string.orders_row_price, BigDecimal("50000").display())
            SnapperTheme { SnapperApp(state(), actions()) }
        }
        tap("nav.orders")
        val row = "orders.row.order-one"
        compose.onNodeWithTag("$row.instrument", useUnmergedTree = true).assertTextEquals("BTC-USD")
        compose.onNodeWithTag("$row.status", useUnmergedTree = true).assertTextEquals(text(R.string.records_status_open))
        compose.onNodeWithTag("$row.type", useUnmergedTree = true).assertTextEquals("${text(R.string.order_buy)} ${text(R.string.order_limit)}")
        compose.onNodeWithTag("$row.size", useUnmergedTree = true).assertTextEquals(size)
        compose.onNodeWithTag("$row.price", useUnmergedTree = true).assertTextEquals(price)
        val instrument = bounds("$row.instrument")
        val status = bounds("$row.status")
        val type = bounds("$row.type")
        val sizeBox = bounds("$row.size")
        assertTrue(status.left > instrument.left && status.top < type.top)
        assertTrue(instrument.bottom <= type.top + 1 && sizeBox.left > type.left)
        assertTrue(type.bottom <= bounds("$row.price").top + 1)
        compose.onNodeWithTag("order.cancel.order-one").assertDoesNotExist()
    }

    @Test
    fun marketOrderHasNoPriceLineAndFillRowsFollowIos() {
        var filled = ""
        var fee = ""
        val current = mutableStateOf(state(records = listOf(order.copy(price = null, orderType = "market"))))
        compose.setContent {
            filled = stringResource(R.string.orders_execution_filledatprice, BigDecimal("0.5").display(), BigDecimal("123.45").display())
            fee = stringResource(R.string.orders_execution_feewithasset, BigDecimal("0.01").display(), "USD")
            SnapperTheme { LazyColumn { ordersScreen(current.value, OrderActions(), current.value.records.copy(executions = listOf(fill))) } }
        }
        compose.onNodeWithTag("orders.row.order-one.price", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("orders.row.order-one.type", useUnmergedTree = true)
            .assertTextEquals("${text(R.string.order_buy)} ${text(R.string.order_market)}")
        compose.runOnIdle { current.value = current.value.copy(records = RecordsState(OrderSegment.FILLS)) }
        val tag = "orders.fill.fill-one"
        compose.onNodeWithTag("$tag.instrument", useUnmergedTree = true).assertTextEquals("ETH-USD")
        compose.onNodeWithTag("$tag.side", useUnmergedTree = true).assertTextEquals(text(R.string.order_sell))
        compose.onNodeWithTag("$tag.filled", useUnmergedTree = true).assertTextEquals(filled)
        compose.onNodeWithTag("$tag.fee", useUnmergedTree = true).assertTextEquals(fee)
        assertTrue(bounds("$tag.side").left > bounds("$tag.instrument").left)
        assertTrue(bounds("$tag.fee").left > bounds("$tag.filled").left)
        assertTrue(bounds("$tag.instrument").bottom <= bounds("$tag.filled").top + 1)
    }

    @Test
    fun segmentsFollowIosOrderAndSwitchTheList() {
        val current = mutableStateOf(state(records = listOf(order, order.copy(publicId = "order-two", instrument = "ETH-USD", status = "filled"))))
        val callbacks = RecordsActions(selectSegment = { current.value = current.value.copy(records = current.value.records.copy(segment = it)) })
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(records = callbacks)) } }
        tap("nav.orders")
        compose.onNodeWithTag("orders.segment.OPEN").assertIsSelected()
        assertTrue(bounds("orders.segment.OPEN").center.x < bounds("orders.segment.RECENT").left)
        assertTrue(bounds("orders.segment.RECENT").center.x < bounds("orders.segment.FILLS").left)
        assertTrue(bounds("orders.segment.FILLS").bottom <= bounds("nav.list").top)
        compose.onNodeWithTag("orders.row.order-two").assertDoesNotExist()
        tap("orders.segment.RECENT")
        compose.onNodeWithTag("orders.segment.RECENT").assertIsSelected()
        compose.onNodeWithTag("orders.row.order-two").assertExists()
        compose.onNodeWithTag("orders.row.order-one").assertExists()
        tap("orders.segment.FILLS")
        compose.onNodeWithTag("orders.row.order-one").assertDoesNotExist()
        compose.onNodeWithTag("orders.fills.empty").assertExists()
        compose.onNodeWithText(text(R.string.snapshot_limit)).assertDoesNotExist()
    }

    @Test
    fun eachSegmentHasLoadingErrorAndEmptyStates() {
        val current = mutableStateOf(state(records = emptyList()))
        var retries = 0
        compose.setContent { SnapperTheme { LazyColumn { ordersScreen(current.value, OrderActions(), current.value.records, RecordsActions(refreshExecutions = { retries++ }), { retries++ }) } } }
        compose.onNodeWithTag("orders.open.empty").assertExists()
        compose.onNodeWithText(text(R.string.empty)).assertExists()
        compose.runOnIdle { current.value = current.value.copy(isLoading = true) }
        compose.onNodeWithTag("orders.open.loading").assertExists()
        compose.onNodeWithTag("orders.open.empty").assertDoesNotExist()
        compose.runOnIdle { current.value = current.value.copy(isLoading = false, error = UiError.NETWORK) }
        compose.onNodeWithTag("orders.open.error").assertExists()
        tap("error.action")
        compose.runOnIdle { current.value = state(records = emptyList(), segment = OrderSegment.RECENT) }
        compose.onNodeWithTag("orders.recent.empty").assertExists()
        compose.runOnIdle { current.value = current.value.copy(records = RecordsState(OrderSegment.FILLS, isLoading = true)) }
        compose.onNodeWithTag("orders.fills.loading").assertExists()
        compose.runOnIdle { current.value = current.value.copy(records = RecordsState(OrderSegment.FILLS, error = UiError.SERVICE)) }
        compose.onNodeWithTag("orders.fills.error").assertExists()
        tap("error.action")
        compose.runOnIdle { current.value = current.value.copy(records = RecordsState(OrderSegment.FILLS)) }
        compose.onNodeWithTag("orders.fills.empty").assertExists()
        compose.runOnIdle { current.value = state().copy(error = UiError.NETWORK) }
        compose.onNodeWithTag("orders.open.error").assertDoesNotExist()
        compose.onNodeWithTag("orders.row.order-one").assertExists()
        compose.runOnIdle { assertEquals(2, retries) }
    }

    @Test
    fun recentOrdersKeepExchangeStatesDistinctAndRecognizeBothCancellationSpellings() {
        val current = mutableStateOf(state(records = listOf(order.copy(status = "pending_new"))))
        var pendingSubmission = ""
        var pending = ""
        var closed = ""
        var cancelled = ""
        var expired = ""
        compose.setContent {
            pendingSubmission = stringResource(R.string.records_status_pending_new)
            pending = stringResource(R.string.records_status_pending)
            closed = stringResource(R.string.records_status_closed)
            cancelled = stringResource(R.string.records_status_cancelled)
            expired = stringResource(R.string.records_status_expired)
            SnapperTheme { LazyColumn { ordersScreen(current.value, OrderActions(), RecordsState(segment = OrderSegment.RECENT)) } }
        }
        compose.onNodeWithText(pendingSubmission).performScrollTo().assertExists()
        compose.onNodeWithText(pending).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "pending"))) }
        compose.onNodeWithText(pending).performScrollTo().assertExists()
        compose.onNodeWithText(pendingSubmission).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "closed"))) }
        compose.onNodeWithText(closed).performScrollTo().assertExists()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "canceled"))) }
        compose.onNodeWithText(cancelled).performScrollTo().assertExists()
        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "cancelled"))) }
        compose.onNodeWithText(cancelled).performScrollTo().assertExists()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "expired"))) }
        compose.onNodeWithText(expired).performScrollTo().assertExists()
        compose.onNodeWithText(cancelled).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "future_order_state"))) }
        compose.onNodeWithText("future_order_state").performScrollTo().assertExists()
    }
}
