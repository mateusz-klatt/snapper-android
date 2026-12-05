package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.OrderActions
import ch.snapper.android.OrderCancelKey
import ch.snapper.android.orderCancelKey
import ch.snapper.android.OrderDraft
import ch.snapper.android.OrderFlowState
import ch.snapper.android.OrderForm
import ch.snapper.android.OrderIssue
import ch.snapper.android.OrderOutcome
import ch.snapper.android.OrderReview
import ch.snapper.android.R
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OrderFlowUiTest {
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
        records: List<OrderDto> = listOf(order), segment: OrderSegment = OrderSegment.OPEN): AppUiState = AppUiState(user = currentUser, isRestoring = false,
        snapshot = DashboardSnapshot(currentUser, listOf(wallet), emptyList(), records, emptyList()), orders = flow,
        records = RecordsState(segment = segment))

    private fun actions(orders: OrderActions = OrderActions(), records: RecordsActions = RecordsActions()): AppActions =
        AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> }, orders, records = records)

    private fun draftFlow(): OrderFlowState = OrderFlowState(draft = OrderDraft(exchange = "kraken"),
        exchanges = listOf("kraken"), instruments = listOf(instrument))

    private fun review(): OrderReview {
        val draft = OrderDraft("kraken", instrument.instrumentPublicId, quantity = "0.25", price = "50000")
        return OrderReview(requireNotNull(OrderForm.build(draft, instrument, wallet, "intent-one")), wallet.label, OrderScope.from(user))
    }

    private fun text(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

    private fun hasCustomAction() = SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)

    private fun armedConfirm() {
        compose.onNodeWithTag("nav.list").performScrollToKey("order.form.feedback")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("order.confirm").fetchSemanticsNodes().singleOrNull()?.config?.contains(SemanticsProperties.Disabled) == false
        }
    }

    private fun swipe(id: String) = compose.onNodeWithTag("orders.row.$id").performTouchInput { swipeLeft() }

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let {
        Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)
    }

    private fun cancelState(flow: OrderFlowState = OrderFlowState(), records: List<OrderDto> = listOf(order)) = state(flow, records = records)

    @Test
    fun plusInTheTopBarOpensTheSectionedFormBesideTheWalletPicker() {
        val current = mutableStateOf(state())
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(open = { current.value = current.value.copy(orders = draftFlow()) }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("nav.title").assertTextEquals(text(R.string.orders_nav_title))
        val plus = bounds("order.new")
        val picker = bounds("wallet.picker")
        assertTrue(plus.left >= picker.right)
        assertTrue(plus.bottom <= bounds("nav.list").top)
        tap("order.new")
        compose.onNodeWithTag("nav.title").assertTextEquals(text(R.string.trading_order_title))
        compose.onNodeWithTag("order.new").assertDoesNotExist()
        compose.onNodeWithTag("wallet.picker").assertDoesNotExist()
        compose.onNodeWithTag("order.dismiss").assertTextEquals(text(R.string.trading_order_cancel))
        compose.onNodeWithTag("order.review").assertIsNotEnabled()
        assertTrue(bounds("order.section.venue").top < bounds("order.section.order").top)
        compose.onNodeWithTag("nav.list").performScrollToKey("order.form.order")
        assertTrue(bounds("order.section.order").top < bounds("order.section.risk").top)
        assertTrue(bounds("order.side.buy").right <= bounds("order.side.sell").left)
        compose.onNodeWithTag("order.side.buy").assertIsSelected()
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
        tap("order.new")
        compose.onNodeWithTag("order.review").assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        tap("order.instrument.instrument-one")
        compose.onNodeWithTag("nav.list").performScrollToKey("order.form.order")
        compose.onNodeWithTag("order.quantity").performScrollTo().performTextInput("0.25")
        compose.onNodeWithTag("order.price").performScrollTo().performTextInput("50000")
        compose.onNodeWithTag("order.review").assertIsEnabled()
        tap("order.review")
        compose.onNodeWithText("Practice").assertExists()
        compose.onNodeWithText("Paper").assertExists()
        armedConfirm()
        compose.onNodeWithTag("order.back").assertExists()
        tap("order.confirm")
        compose.onNodeWithTag("order.confirm").assertIsNotEnabled()
        compose.onNodeWithTag("nav.orders").assertIsNotEnabled()
        compose.onNodeWithTag("order.dismiss").assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(1, submissions.size)
            assertEquals(review().body, submissions.single())
        }
    }

    @Test
    fun acceptedOrderLeavesTheFormAndShowsTheOutcomeOnOrders() {
        val current = mutableStateOf(state(draftFlow().copy(review = review())))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions()) } }
        tap("nav.orders")
        armedConfirm()
        compose.runOnIdle { current.value = state(OrderFlowState(outcome = OrderOutcome.CREATED)) }
        compose.onNodeWithTag("nav.title").assertTextEquals(text(R.string.orders_nav_title))
        compose.onNodeWithTag("order.outcome").assertTextEquals(text(R.string.order_created))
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
        assertTrue(bounds("orders.segment.OPEN").right <= bounds("orders.segment.RECENT").left)
        assertTrue(bounds("orders.segment.RECENT").right <= bounds("orders.segment.FILLS").left)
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
    fun swipeOpensTheConfirmationWithoutCancelling() {
        val current = mutableStateOf(cancelState())
        val offered = mutableListOf<OrderCancelKey>()
        var calls = 0
        val callbacks = OrderActions(requestCancel = { selected ->
            offered.add(selected)
            current.value = current.value.copy(orders = OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user), cancelToken = 7))
        }, confirmCancel = { token ->
            assertEquals(7L, token)
            calls++
            current.value = current.value.copy(orders = current.value.orders.copy(isSubmitting = true))
        })
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(callbacks)) } }
        tap("nav.orders")
        swipe("order-one")
        compose.runOnIdle { assertEquals(listOf(orderCancelKey(order, cancelState())), offered); assertEquals(0, calls) }
        compose.onNodeWithText(text(R.string.order_cancel_title)).assertExists()
        compose.onNodeWithText("Practice").assertExists()
        compose.onNodeWithTag("order.cancel.stale").assertDoesNotExist()
        tap("order.cancel.confirm")
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    @Test
    fun staleOrderIsRefusedAtConfirm() {
        val pending = OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user), cancelToken = 1)
        val current = mutableStateOf(cancelState(pending))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions()) } }
        compose.onNodeWithTag("order.cancel.confirm").assertIsEnabled()
        compose.runOnIdle { current.value = cancelState(pending, listOf(order.copy(status = "partially_filled", filledSize = BigDecimal("0.1")))) }
        compose.onNodeWithTag("order.cancel.stale").assertDoesNotExist()
        compose.onNodeWithTag("order.cancel.confirm").assertIsEnabled()
        compose.runOnIdle { current.value = cancelState(pending, listOf(order.copy(price = BigDecimal("49000")))) }
        compose.onNodeWithTag("order.cancel.stale").assertTextEquals(text(R.string.orders_error_cancelfailed))
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.runOnIdle { current.value = cancelState(pending, listOf(order.copy(status = "filled", filledSize = order.size))) }
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.runOnIdle { current.value = cancelState(pending, emptyList()) }
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.runOnIdle { current.value = cancelState(pending) }
        compose.onNodeWithTag("order.cancel.confirm").assertIsEnabled()
        compose.runOnIdle { current.value = cancelState(OrderFlowState(issue = OrderIssue.STALE_CANCEL)) }
        tap("nav.orders")
        compose.onNodeWithTag("order.issue").assertTextEquals(text(R.string.orders_error_cancelfailed))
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
        compose.onNodeWithText(text(R.string.order_forbidden)).assertExists()
        compose.runOnIdle { current.value = state(currentUser = user.copy(activeWalletPublicId = null)) }
        compose.onNodeWithTag("order.new").assertIsNotEnabled()
        compose.onNodeWithTag("order.selectWallet").assertExists()
        swipe("order-one")
        compose.runOnIdle { current.value = state(records = listOf(order.copy(planPublicId = " "))) }
        swipe("order-one")
        compose.runOnIdle { current.value = state(records = listOf(order), segment = OrderSegment.RECENT) }
        swipe("order-one")
        compose.runOnIdle { assertEquals(0, requests) }
    }

    @Test
    fun swipeIsOffWhileLoadingOrAnotherIntentIsRetained() {
        val current = mutableStateOf(state().copy(isLoading = true))
        var requests = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(requestCancel = { requests++ }))) } }
        tap("nav.orders")
        swipe("order-one")
        compose.runOnIdle { current.value = state(OrderFlowState(outcome = OrderOutcome.UNKNOWN, isDismissed = true)) }
        swipe("order-one")
        compose.onNodeWithTag("order.checkStatus").performScrollTo().assertIsEnabled()
        compose.runOnIdle { current.value = state(OrderFlowState(isSubmitting = true)) }
        swipe("order-one")
        compose.runOnIdle { assertEquals(0, requests); current.value = state() }
        swipe("order-one")
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun swipeAndItsAccessibilityActionAreOffWhileACancelIsPending() {
        val current = mutableStateOf(state(records = listOf(order, order.copy(publicId = "order-two", planPublicId = "plan-two"))))
        var requests = 0
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(requestCancel = { requests++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("orders.row.order-two").assert(hasCustomAction())
        compose.runOnIdle {
            current.value = current.value.copy(orders = OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user), cancelToken = 1))
        }
        compose.onNodeWithTag("orders.row.order-two").assert(!hasCustomAction())
        swipe("order-two")
        compose.runOnIdle { assertEquals(0, requests) }
    }

    @Test
    fun cancelConfirmWithoutATokenIsDisabled() {
        var calls = 0
        compose.setContent { SnapperTheme { SnapperApp(cancelState(OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user))),
            actions(OrderActions(confirmCancel = { calls++ }))) } }
        compose.onNodeWithTag("order.cancel.confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, calls) }
    }

    @Test
    fun rapidDoubleTapOnReviewDoesNotConfirm() {
        val current = mutableStateOf(state(draftFlow().copy(draft = OrderDraft("kraken", instrument.instrumentPublicId, quantity = "0.25", price = "50000"))))
        var reviews = 0
        var confirms = 0
        val callbacks = OrderActions(
            review = {
                reviews++
                current.value = current.value.copy(orders = current.value.orders.copy(review = review()))
            },
            confirm = { confirms++ },
        )
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(callbacks)) } }
        tap("nav.orders")
        val reviewBox = bounds("order.review")
        compose.onNodeWithTag("order.review").performTouchInput { doubleClick() }
        compose.onNodeWithTag("order.review").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, reviews); assertEquals(0, confirms) }
        armedConfirm()
        assertTrue(!bounds("order.confirm").overlaps(reviewBox))
        compose.runOnIdle { assertEquals(0, confirms) }
    }

    @Test
    fun tabsAndWalletPickerAreBlockedWhileSubmitting() {
        val current = mutableStateOf(state())
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions()) } }
        tap("nav.orders")
        compose.onNodeWithTag("wallet.picker").assertIsEnabled()
        compose.runOnIdle { current.value = state(OrderFlowState(isSubmitting = true)) }
        compose.onNodeWithTag("wallet.picker").assertIsNotEnabled()
        listOf("home", "positions", "orders", "alerts").forEach { compose.onNodeWithTag("nav.$it").assertIsNotEnabled() }
        compose.runOnIdle { current.value = state(OrderFlowState(outcome = OrderOutcome.UNKNOWN, isDismissed = true, review = review())) }
        compose.onNodeWithTag("nav.home").assertIsEnabled()
        compose.onNodeWithTag("wallet.picker").assertIsEnabled()
        compose.onNodeWithTag("order.retry").assertExists()
        compose.runOnIdle { current.value = current.value.copy(user = user.copy(activeWalletPublicId = "wallet-other")) }
        compose.onNodeWithTag("order.retry").assertDoesNotExist()
        compose.onNodeWithTag("order.checkStatus").assertExists()
    }

    @Test
    fun unknownCancelOffersADismissWithTheCheckOrdersWarning() {
        var acknowledged = 0
        val flow = OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user), outcome = OrderOutcome.UNKNOWN, isDismissed = true)
        compose.setContent { SnapperTheme { SnapperApp(state(flow), actions(OrderActions(acknowledgeUnknown = { acknowledged++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.unknown.warning").assertTextEquals(text(R.string.order_unknown_check_orders))
        tap("order.unknown.acknowledge")
        compose.runOnIdle { assertEquals(1, acknowledged) }
    }

    @Test
    fun unknownCreateIsAcknowledgeableOnlyOnceItsWalletIsGone() {
        var acknowledged = 0
        val flow = draftFlow().copy(review = review(), outcome = OrderOutcome.UNKNOWN, isDismissed = true)
        val current = mutableStateOf(state(flow))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(OrderActions(acknowledgeUnknown = { acknowledged++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.retry").assertExists()
        compose.onNodeWithTag("order.unknown.acknowledge").assertDoesNotExist()
        val other = WalletDto("wallet-other", "Other", isPaper = true)
        compose.runOnIdle {
            val moved = user.copy(activeWalletPublicId = other.publicId)
            current.value = current.value.copy(user = moved, snapshot = DashboardSnapshot(moved, listOf(other), emptyList(), emptyList(), emptyList()))
        }
        compose.onNodeWithTag("order.retry").assertDoesNotExist()
        compose.onNodeWithTag("order.unknown.warning").assertTextEquals(text(R.string.order_unknown_check_orders))
        tap("order.unknown.acknowledge")
        compose.runOnIdle { assertEquals(1, acknowledged) }
    }

    @Test
    fun scopeClearedUnknownIntentShowsAnAcknowledgeableWarning() {
        var cleared = 0
        compose.setContent { SnapperTheme { SnapperApp(state(OrderFlowState(issue = OrderIssue.UNKNOWN_CLEARED)),
            actions(OrderActions(clearResult = { cleared++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.issue").assertTextEquals(text(R.string.order_unknown_check_orders))
        tap("order.unknown.acknowledge")
        compose.runOnIdle { assertEquals(1, cleared) }
    }

    @Test
    fun scopeRerenderHidesOldConfirmationEvenBeforeStateReset() {
        val current = mutableStateOf(state(draftFlow().copy(review = review())))
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions()) } }
        tap("nav.orders")
        armedConfirm()
        compose.runOnIdle { current.value = current.value.copy(user = user.copy(publicId = "person-two")) }
        compose.onNodeWithTag("order.confirm").assertDoesNotExist()
        compose.runOnIdle { current.value = state(OrderFlowState(pendingCancel = order, cancelScope = OrderScope.from(user), cancelToken = 1)) }
        compose.onNodeWithTag("order.cancel.confirm").assertExists()
        compose.runOnIdle { current.value = current.value.copy(user = user.copy(activeWalletPublicId = "another-wallet")) }
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
    }

    @Test
    fun observationOnlyAndMismatchedInstrumentsAreDisabled() {
        val flow = draftFlow().copy(instruments = listOf(instrument.copy(canTrade = false),
            instrument.copy(instrumentPublicId = "wrong-exchange", exchange = "other"),
            instrument.copy(instrumentPublicId = "unresolved", instrumentResolved = false)))
        compose.setContent { SnapperTheme { SnapperApp(state(flow), actions()) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.instrument").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.instrument.instrument-one").assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument.wrong-exchange").assertIsNotEnabled()
        compose.onNodeWithTag("order.instrument.unresolved").assertIsNotEnabled()
    }

    @Test
    fun unknownOutcomeOffersStatusAndSameIntentRetryWithoutFreshConfirmation() {
        var checks = 0
        var retries = 0
        val flow = draftFlow().copy(review = review(), outcome = OrderOutcome.UNKNOWN)
        compose.setContent { SnapperTheme { SnapperApp(state(flow), actions(OrderActions(checkStatus = { checks++ }, retry = { retries++ }))) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.confirm").assertDoesNotExist()
        compose.onNodeWithTag("order.back").assertDoesNotExist()
        compose.onNodeWithTag("order.checkStatus").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("order.retry").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(1, checks); assertEquals(1, retries) }
    }

    @Test
    fun acceptedCancellationRemainsSuccessfulWhenSnapshotRefreshFailed() {
        compose.setContent { SnapperTheme { SnapperApp(state(OrderFlowState(outcome = OrderOutcome.CANCEL_REQUESTED,
            snapshotRefreshFailed = true)), actions()) } }
        tap("nav.orders")
        compose.onNodeWithTag("order.outcome").assertExists()
        compose.onNodeWithText("Cancellation requested. Refresh to check the order status.").assertExists()
        compose.onNodeWithTag("order.cancel.confirm").assertDoesNotExist()
    }

    @Test
    fun dismissedUnknownOrderReopensTheFrozenIntent() {
        val frozenReview = review()
        val current = mutableStateOf(state(draftFlow().copy(review = frozenReview, outcome = OrderOutcome.UNKNOWN)))
        val callbacks = OrderActions(
            dismiss = { current.value = current.value.copy(orders = current.value.orders.copy(isDismissed = true)) },
            open = { current.value = current.value.copy(orders = current.value.orders.copy(isDismissed = false)) },
        )
        compose.setContent { SnapperTheme { SnapperApp(current.value, actions(callbacks)) } }
        tap("nav.orders")
        tap("order.dismiss")
        compose.onNodeWithTag("order.dismiss").assertDoesNotExist()
        compose.onNodeWithTag("nav.title").assertTextEquals(text(R.string.orders_nav_title))
        compose.onNodeWithTag("order.outcome").assertExists()
        tap("order.new")
        compose.onNodeWithTag("order.dismiss").assertExists()
        compose.onNodeWithTag("order.confirm").assertDoesNotExist()
        compose.runOnIdle { assertEquals(frozenReview, current.value.orders.review) }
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
        compose.onNodeWithText(pendingSubmission, useUnmergedTree = true).performScrollTo().assertExists()
        compose.onNodeWithText(pending, useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "pending"))) }
        compose.onNodeWithText(pending, useUnmergedTree = true).performScrollTo().assertExists()
        compose.onNodeWithText(pendingSubmission, useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "closed"))) }
        compose.onNodeWithText(closed, useUnmergedTree = true).performScrollTo().assertExists()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "canceled"))) }
        compose.onNodeWithText(cancelled, useUnmergedTree = true).performScrollTo().assertExists()
        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "cancelled"))) }
        compose.onNodeWithText(cancelled, useUnmergedTree = true).performScrollTo().assertExists()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "expired"))) }
        compose.onNodeWithText(expired, useUnmergedTree = true).performScrollTo().assertExists()
        compose.onNodeWithText(cancelled, useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle { current.value = state(records = listOf(order.copy(status = "future_order_state"))) }
        compose.onNodeWithText("future_order_state", useUnmergedTree = true).performScrollTo().assertExists()
    }
}
