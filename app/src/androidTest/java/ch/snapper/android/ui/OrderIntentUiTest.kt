package ch.snapper.android.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelStore
import ch.snapper.android.ClientPreferences
import ch.snapper.android.OrderDraft
import ch.snapper.android.OrderForm
import ch.snapper.android.SettingsStore
import ch.snapper.android.SnapperViewModel
import ch.snapper.android.data.CandleDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.DisplayPreferences
import ch.snapper.android.data.ExecutionPlanDto
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.MemoryPendingSlots
import ch.snapper.android.data.PendingOrderStore
import ch.snapper.android.data.Envelope
import ch.snapper.android.data.encodeOrderWire
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.PendingOrderRecord
import ch.snapper.android.data.PendingPhase
import ch.snapper.android.data.SessionClient
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test

/**
 * Drives the real view model: retry refusals, 409, restore after recreation and logout with an unresolved create. The
 * notice is in the authenticated shell, so every case acts on it from Home or Settings, not from Orders.
 */
class OrderIntentUiTest {
    @get:Rule val compose = createComposeRule()
    private val models = ViewModelStore()
    private val store = PendingOrderStore(MemoryPendingSlots())
    private val wallet = WalletDto("wallet-one", "Practice", isPaper = true)
    private val user = UserDto("trader", "operator", publicId = "person-one", activeWalletPublicId = wallet.publicId,
        effectivePermissions = listOf("read:orders", "read:market_data", "create:orders"))
    private val instrument = InstrumentDto("instrument-one", "symbol-one", "BTC-USD", "kraken", true, true)
    private val origin = "https://snapper.example"
    private val namespace = PendingOrderRecord.namespace(origin, user.publicId)

    @After fun tearDown() = models.clear()

    private fun seed(phase: PendingPhase, age: Long = 0) {
        val body = requireNotNull(OrderForm.build(OrderDraft("kraken", instrument.instrumentPublicId, quantity = "0.25", price = "50000"),
            instrument, wallet, "intent-one"))
        val wire = encodeOrderWire(Envelope(body, type = "create_order_command"))
        val record = PendingOrderRecord.create(origin, OrderScope.from(user), wallet.label, body, wire, Instant.now().minusSeconds(age).toEpochMilli())
        runBlocking { assertEquals(null, store.reserveIfEmpty(record.copy(phase = phase))) }
    }

    private fun show(client: IntentFakeClient): SnapperViewModel {
        val model = SnapperViewModel(IntentSettings(), { client }, origin, false, pendingOrders = store)
            .also { models.put("intent-${models.keys().size}", it) }
        compose.setContent {
            val state by model.state.collectAsState()
            SnapperTheme { SnapperApp(state, model.actions) }
        }
        compose.waitUntil(5_000) { model.state.value.snapshot != null && model.state.value.orders.unresolved != null }
        compose.onNodeWithTag("nav.home").assertIsSelected()
        compose.onNodeWithTag("order.unresolved").assertExists()
        return model
    }

    private fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

    private fun visible(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun retryRefusedByCapsStaysUnknownAndOffersNoFreshOrder() {
        seed(PendingPhase.UNKNOWN)
        val client = IntentFakeClient(user, wallet) { throw OrderRejectedException(422, "caps_violation") }
        show(client)
        tap("order.retry")
        compose.waitUntil(5_000) { client.created.size == 1 && visible("order.issue") }
        compose.onNodeWithTag("order.unresolved.unknown").performScrollTo().assertExists()
        compose.onNodeWithTag("order.retry").performScrollTo().assertExists()
        compose.openTab("orders")
        compose.onNodeWithTag("order.new").performScrollTo().assertIsNotEnabled()
        assertEquals("intent-one", client.created.single().idempotencyKey)
        assertNotNull(runBlocking { store.load(namespace) }.record)
    }

    @Test fun conflictOnRetryShowsAlreadySubmittedAndOnlyAcknowledge() {
        seed(PendingPhase.UNKNOWN)
        val client = IntentFakeClient(user, wallet) { throw OrderRejectedException(409) }
        show(client)
        tap("order.retry")
        compose.waitUntil(5_000) { visible("order.unresolved.alreadySubmitted") }
        compose.onNodeWithText("This order was already submitted. Check Orders.").performScrollTo().assertExists()
        compose.onNodeWithTag("order.retry").assertDoesNotExist()
        tap("order.unknown.acknowledge")
        compose.waitUntil(5_000) { !visible("order.unresolved") }
        assertEquals(null, runBlocking { store.load(namespace) }.record)
    }

    @Test fun recreationRestoresASendingIntentAsUnknownWithItsAge() {
        seed(PendingPhase.SENDING, age = 3 * 3600 + 60)
        models.put("dead-process", SnapperViewModel(IntentSettings(), { IntentFakeClient(user, wallet) }, origin, false, pendingOrders = store))
        models.clear()
        show(IntentFakeClient(user, wallet))
        compose.onNodeWithTag("order.unresolved.unknown").performScrollTo().assertExists()
        compose.onNodeWithText("Submitted 3 hours ago").performScrollTo().assertExists()
        compose.onNodeWithTag("order.retry").performScrollTo().assertExists()
    }

    @Test fun logoutWarnsAboutTheUnknownOrderButIsNotBlocked() {
        seed(PendingPhase.UNKNOWN)
        val model = show(IntentFakeClient(user, wallet))
        compose.openTab("settings")
        compose.onNodeWithTag("order.unresolved").assertExists()
        tap("settings.logout")
        compose.onNodeWithTag("settings.orderWarning").assertExists()
        compose.onNodeWithTag("settings.confirm").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { model.state.value.user == null }
        assertNotNull(runBlocking { store.load(namespace) }.record)
    }
}

private class IntentSettings : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(backendUrl = null, language = "en"))
    override suspend fun updateDisplayPreferences(transform: (DisplayPreferences) -> DisplayPreferences): DisplayPreferences =
        transform(preferences.value.displayPreferences).also { preferences.value = preferences.value.copy(displayPreferences = it) }
    override suspend fun setBackendUrl(origin: String) { preferences.value = preferences.value.copy(backendUrl = origin) }
    override suspend fun setLanguage(language: String) { preferences.value = preferences.value.copy(language = language) }
}

private class IntentFakeClient(private val profile: UserDto, private val wallet: WalletDto,
    private val create: suspend () -> ExecutionPlanDto = { ExecutionPlanDto("plan-one", "pending", wallet.publicId) }) : SessionClient {
    override val user = MutableStateFlow<UserDto?>(null)
    val created: MutableList<CreateOrderPayload> = CopyOnWriteArrayList()
    override suspend fun restore(): UserDto = profile.also { user.value = it }
    override suspend fun login(username: String, password: String, rememberMe: Boolean): UserDto = restore()
    override suspend fun selectWallet(publicId: String?): UserDto = profile
    override suspend fun logout() { user.value = null }
    override suspend fun snapshot(): DashboardSnapshot = DashboardSnapshot(profile, listOf(wallet), emptyList(), emptyList(), emptyList())
    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int): List<CandleDto> = emptyList()
    override suspend fun orderExchanges(scope: OrderScope): List<String> = listOf("kraken")
    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> = emptyList()
    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto {
        created.add(payload)
        return create()
    }
    override suspend fun cancelOrder(scope: OrderScope, order: OrderDto): ExecutionPlanDto = error("No cancel expected")
    override fun close() = Unit
}
