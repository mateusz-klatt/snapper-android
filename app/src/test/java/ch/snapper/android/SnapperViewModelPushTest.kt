package ch.snapper.android

import androidx.lifecycle.ViewModelStore
import ch.snapper.android.data.*
import ch.snapper.android.features.push.*
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SnapperViewModelPushTest {
    @Test fun coldReadOnlySessionDiscardsPersistedPushDeliveryWithoutBackendMutation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession().apply {
                user.value = profile.copy(effectivePermissions = listOf("read:notifications"))
            }
            val platform = FakePlatform()
            accept(platform, client.profile)
            val saved = requireNotNull(platform.delivery.binding())
            client.push.rows = listOf(saved.registration)
            platform.notice.show(hint())
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("read-only", model)
            model.openPushHint(hint()); advanceUntilIdle()

            assertTrue(model.state.value.accountLanguageReady)
            assertNull(platform.delivery.binding())
            assertNull(platform.store.accepted)
            assertTrue(platform.notice.shown.isEmpty())
            assertFalse(platform.delivery.matches(hint()))
            assertEquals(listOf(saved), platform.delivery.pendingCleanup())
            assertEquals(listOf(saved.registration), client.push.rows)
            assertTrue(client.bindings.isEmpty())
            assertEquals(0, client.push.posts)
            assertEquals(0, client.push.details)
            assertEquals(0, platform.registrations)
            assertEquals(0, platform.unregisters)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun auditorDoesNotBindOrRegisterPush() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession().apply {
                user.value = profile.copy(role = "auditor", effectivePermissions = listOf("read:notifications"))
            }
            val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("auditor", model); advanceUntilIdle()
            model.actions.push.refresh(); model.actions.push.enable(); advanceUntilIdle()
            assertTrue(client.bindings.isEmpty())
            assertEquals(0, client.push.posts)
            assertEquals(0, platform.registrations)
            assertTrue(model.state.value.accountLanguageReady)
            assertNull(model.state.value.error)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun coldHintWaitsForAuthenticationAndLanguageBeforeReadingPrivateAlert() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        val client = PushSession().apply { languageGate = CompletableDeferred() }
        val platform = FakePlatform()
        try {
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model)
            accept(platform, client.profile)
            model.openPushHint(hint())
            runCurrent()
            assertFalse(model.state.value.accountLanguageReady)
            assertEquals(0, client.push.details)
            client.languageGate!!.complete(Unit); advanceUntilIdle()
            assertEquals(1, client.push.details)
            assertEquals(ALERT_ID, model.state.value.push.opened?.alert?.publicId)
            assertEquals(false, model.state.value.push.opened?.routed)
            assertEquals(0, platform.registrations)
        } finally { client.languageGate?.complete(Unit); store.clear(); Dispatchers.resetMain() }
    }

    @Test fun repeatedForegroundHintsReuseImmutableClientAndRouteEachTapOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
            val bindings = client.bindings.size
            model.openPushHint(hint()); advanceUntilIdle()
            assertEquals("Private detail", model.state.value.push.opened?.alert?.body)
            model.actions.push.alertRouted(ALERT_ID); runCurrent(); assertEquals(true, model.state.value.push.opened?.routed)
            model.openPushHint(hint()); advanceUntilIdle()
            assertEquals(false, model.state.value.push.opened?.routed)
            assertEquals(2, client.push.details)
            assertEquals(bindings, client.bindings.size)
            assertEquals(0, client.push.posts)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun walletSelectionKeepsAcceptedDeviceAndRule() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
            val saved = requireNotNull(platform.delivery.binding())
            val rule = PushPreference("rule-existing", REG_ID, "margin_warning", true, "high", "desk", "wallet")
            client.push.rows = listOf(saved.registration)
            client.push.preferenceRows = listOf(rule)
            model.actions.push.refresh(); advanceUntilIdle()
            model.openPushHint(hint()); advanceUntilIdle()
            assertNotNull(model.state.value.push.opened?.alert)

            model.selectWallet("second-wallet"); advanceUntilIdle()

            assertEquals("second-wallet", model.state.value.user?.activeWalletPublicId)
            assertEquals("second-wallet", client.bindings.last().actor.activeWalletPublicId)
            assertNull(model.state.value.push.opened?.alert)
            assertEquals(saved, platform.store.accepted)
            assertEquals(listOf(saved.registration), client.push.rows)
            assertEquals(PushStatus.ACCEPTED, model.state.value.push.status)
            assertEquals(PushPreferenceStatus.READY, model.state.value.push.preferenceStatus)
            assertEquals(listOf(rule), model.state.value.push.preferences)
            assertEquals(0, platform.unregisters)
            assertEquals(0, platform.registrations)
            assertEquals(0, client.push.posts)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun rejectedWalletSelectionRestoresCurrentDeviceRules() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession().apply { walletSelection = { throw IOException() } }
            val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
            val saved = requireNotNull(platform.delivery.binding())
            val rule = PushPreference("rule-existing", REG_ID, "margin_warning", true, "high")
            client.push.rows = listOf(saved.registration)
            client.push.preferenceRows = listOf(rule)
            model.actions.push.refresh(); advanceUntilIdle()

            model.selectWallet("unavailable-wallet"); advanceUntilIdle()

            assertEquals(client.profile, model.state.value.user)
            assertEquals(UiError.NETWORK, model.state.value.error)
            assertEquals(saved, platform.store.accepted)
            assertEquals(listOf(saved.registration), client.push.rows)
            assertEquals(PushStatus.ACCEPTED, model.state.value.push.status)
            assertEquals(listOf(rule), model.state.value.push.preferences)
            assertEquals(0, platform.unregisters)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun observedWalletChangeDiscardsHeldDetailAndRefreshesRulesForSameDevice() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        val gate = CompletableDeferred<Unit>()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
            val saved = requireNotNull(platform.delivery.binding())
            client.push.rows = listOf(saved.registration)
            val rule = PushPreference("rule-existing", REG_ID, "margin_warning", true, "high")
            client.push.preferenceRows = listOf(rule)
            client.push.detailGate = gate; model.openPushHint(hint()); runCurrent()
            assertEquals(1, client.push.details)

            client.user.value = client.profile.copy(activeWalletPublicId = "other-wallet")
            runCurrent(); gate.complete(Unit); advanceUntilIdle()

            assertNull(model.state.value.push.opened?.alert)
            assertEquals(saved, platform.store.accepted)
            assertEquals(listOf(rule), model.state.value.push.preferences)
            assertEquals(0, platform.unregisters)
            model.openPushHint(hint()); advanceUntilIdle()
            assertEquals(2, client.push.details)
            assertEquals(ALERT_ID, model.state.value.push.opened?.alert?.publicId)
        } finally { gate.complete(Unit); store.clear(); Dispatchers.resetMain() }
    }

    @Test fun walletSelectionThatLosesPermissionRetiresDelivery() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession().apply {
                walletSelection = { id -> profile.copy(activeWalletPublicId = id, effectivePermissions = listOf("read:notifications")) }
            }
            val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)

            model.selectWallet("other-wallet"); advanceUntilIdle()

            assertNull(platform.store.accepted)
            assertFalse(platform.delivery.matches(hint()))
            assertNull(model.state.value.push.opened?.alert)
            assertTrue(model.state.value.push.preferences.isEmpty())
            assertEquals(1, platform.unregisters)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun exactLegacyOwnerUpgradesAcrossRestartAndWalletChangeKeepingSeenHints() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val savedProfile = client.profile.copy(activeWalletPublicId = "previous-wallet")
            val identity = PushIdentity(ORIGIN, 0, OrderScope.from(savedProfile))
            client.user.value = savedProfile
            accept(platform, savedProfile, digest = identity.legacyScopeDigest())
            val legacy = requireNotNull(platform.store.accepted)
            val seenHint = "$REG_ID:$ALERT_ID"
            platform.store.remember(seenHint)
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle()
            val migrated = legacy.copy(scopeDigest = identity.scopeDigest())

            assertEquals(migrated, platform.store.accepted)
            assertTrue(platform.store.seen(seenHint))
            assertEquals(0, platform.registrations)
            assertEquals(0, platform.unregisters)
            store.clear()

            val restartedClient = PushSession()
            restartedClient.user.value = savedProfile.copy(activeWalletPublicId = "next-wallet")
            val restarted = FakePlatform(platform.store)
            val restored = SnapperViewModel(PushSettings(), { restartedClient }, ORIGIN, false, restarted)
            store.put("restarted", restored); advanceUntilIdle()

            assertEquals(migrated, restarted.delivery.binding())
            assertTrue(restarted.store.seen(seenHint))
            assertEquals(0, restarted.registrations)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun legacyBindingWithUnprovenPriorWalletFailsClosed() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val otherWallet = client.profile.copy(activeWalletPublicId = "other-wallet")
            val legacy = PushIdentity(ORIGIN, 0, OrderScope.from(otherWallet)).legacyScopeDigest()
            accept(platform, otherWallet, digest = legacy)
            val unproven = platform.store.accepted
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle()

            assertNull(platform.store.accepted)
            assertEquals(listOf(unproven), platform.delivery.pendingCleanup())
            assertEquals(0, client.push.posts)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun heldPrivateDetailCannotReturnAfterAccountOrPermissionChanges() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            for (change in listOf<(UserDto) -> UserDto>(
                { it.copy(publicId = "other-user", username = "other") },
                { it.copy(effectivePermissions = emptyList()) },
            )) {
                val client = PushSession(); val platform = FakePlatform()
                val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
                store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
                val gate = CompletableDeferred<Unit>(); client.push.detailGate = gate
                model.openPushHint(hint()); runCurrent(); assertEquals(1, client.push.details)
                client.user.value = change(client.profile); runCurrent()
                gate.complete(Unit); advanceUntilIdle()
                assertNull(model.state.value.push.opened?.alert)
                assertNull(platform.delivery.binding())
                model.openPushHint(hint()); advanceUntilIdle()
                assertEquals(1, client.push.details)
            }
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun logoutDiscardsHeldDetailAndQueuedHintBeforeAnotherLogin() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        val client = PushSession(); val gate = CompletableDeferred<Unit>()
        try {
            val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle(); accept(platform, client.profile)
            client.push.detailGate = gate; model.openPushHint(hint()); runCurrent()
            model.logout(); runCurrent(); gate.complete(Unit); advanceUntilIdle()
            assertNull(model.state.value.user); assertNull(model.state.value.push.opened?.alert)
            assertNull(platform.delivery.binding())
            model.login("viewer", "synthetic"); advanceUntilIdle()
            assertEquals(1, client.push.details); assertNull(model.state.value.push.opened?.alert)
        } finally { gate.complete(Unit); store.clear(); Dispatchers.resetMain() }
    }

    @Test fun logoutClearsPreviewImmediatelyAndAttemptsRevocationBeforeClosingTheSession() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        val gate = CompletableDeferred<Unit>()
        try {
            val client = PushSession()
            val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model)
            advanceUntilIdle()
            accept(platform, client.profile)
            val binding = requireNotNull(platform.delivery.binding()).copy(previewSubscribed = true)
            platform.delivery.accept(binding)
            platform.createPreviewKey(binding.registration.bindingId)
            client.push.rows = listOf(binding.registration)
            client.push.revokeGate = gate

            model.logout()
            runCurrent()

            assertNull(model.state.value.user)
            assertNotNull(client.user.value)
            assertNull(platform.store.accepted)
            assertTrue(platform.previewBindings.isEmpty())

            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(client.push.rows.isEmpty())
            assertNull(client.user.value)
        } finally {
            gate.complete(Unit)
            store.clear()
            Dispatchers.resetMain()
        }
    }

    @Test fun wrongBackendBindingAndMissingReadPermissionNeverReadPrivateDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler)); val store = ViewModelStore()
        try {
            val client = PushSession(); val platform = FakePlatform()
            val model = SnapperViewModel(PushSettings(), { client }, ORIGIN, false, platform)
            store.put("vm", model); advanceUntilIdle()
            accept(platform, client.profile, "https://unrelated.invalid")
            model.openPushHint(hint()); advanceUntilIdle()
            assertNull(platform.delivery.binding()); assertEquals(0, client.push.details)
            client.user.value = client.profile.copy(effectivePermissions = emptyList()); advanceUntilIdle()
            accept(platform, requireNotNull(client.user.value))
            model.openPushHint(hint()); advanceUntilIdle()
            assertEquals(0, client.push.details); assertNull(model.state.value.push.opened?.alert)
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    private fun hint() = PushHint(CONFIG_ID, "binding", REG_ID, ALERT_ID, 2000)
    private fun accept(platform: FakePlatform, user: UserDto, backend: String = ORIGIN, digest: String? = null) {
        val options = configuration.copy(packageName = BuildConfig.APPLICATION_ID)
        val registration = PushRegistration(REG_ID, user.publicId, INSTALL_ID, "binding", CONFIG_ID, "fcm_fid", "android", options.packageName, "active")
        val scope = digest ?: PushIdentity(backend, 0, OrderScope.from(user)).scopeDigest()
        platform.delivery.accept(AcceptedPushBinding(backend, scope, options, registration, "fid-value"))
    }
    companion object { private const val ORIGIN = "https://example.test" }
}

private class PushSettings : SettingsStore {
    override val preferences = MutableStateFlow(ClientPreferences(null, "en"))
    override suspend fun setLocale(code: String) { preferences.value = preferences.value.withLocale(code) }
    override suspend fun setBackendUrl(origin: String) { preferences.value = preferences.value.copy(backendUrl = origin) }
    override suspend fun updateDisplayPreferences(transform: (DisplayPreferences) -> DisplayPreferences): DisplayPreferences =
        transform(preferences.value.displayPreferences).also { preferences.value = preferences.value.copy(displayPreferences = it) }
}
private class PushSession : SessionClient, PushClient, AccountLanguageClient {
    val profile = UserDto("viewer", "viewer", "user", effectivePermissions = listOf("read:notifications", "manage:self_account"))
    override val user = MutableStateFlow<UserDto?>(profile)
    val push = FakePushClient().apply { config = configuration.copy(packageName = BuildConfig.APPLICATION_ID) }
    val bindings = mutableListOf<PushIdentity>()
    var languageGate: CompletableDeferred<Unit>? = null
    var walletSelection: (String?) -> UserDto = { id -> requireNotNull(user.value).copy(activeWalletPublicId = id) }
    override fun bindPush(identity: PushIdentity): PushBinding { bindings += identity; return PushBinding(identity, push) }
    override suspend fun updateLanguage(identity: AccountLanguageIdentity, language: String): AccountLanguageReceipt { languageGate?.await(); return AccountLanguageReceipt(identity, language) }
    override suspend fun snapshot() = DashboardSnapshot(requireNotNull(user.value), emptyList(), emptyList(), emptyList(), emptyList())
    override suspend fun restore() = user.value
    override suspend fun login(username: String, password: String, rememberMe: Boolean) = profile.also { user.value = it }
    override suspend fun logout() { user.value = null }
    override fun close() = Unit
    override suspend fun candles(exchange: String, instrument: String, timeframe: String, limit: Int) = emptyList<CandleDto>()
    override suspend fun selectWallet(publicId: String?) = walletSelection(publicId).also { user.value = it }
    override suspend fun orderExchanges(scope: OrderScope): List<String> = error("Unexpected order catalogue")
    override suspend fun orderInstruments(scope: OrderScope, exchange: String): List<InstrumentDto> = error("Unexpected order catalogue")
    override suspend fun createOrder(scope: OrderScope, payload: CreateOrderPayload): ExecutionPlanDto = error("Unexpected trade")
    override suspend fun cancelOrder(scope: OrderScope, order: OrderDto): ExecutionPlanDto = error("Unexpected trade")
    override suspend fun pushConfiguration() = error("Unbound push call")
    override suspend fun pushRegistrationState(configurationId: String, installationId: String): PushRegistrationState = error("Unbound push call")
    override suspend fun registerPush(command: PushRegistrationCommand): PushRegistration = error("Unbound push call")
    override suspend fun pushInventory(): List<PushRegistration> = error("Unbound push call")
    override suspend fun pushPreferences(registrationId: String): List<PushPreference> = error("Unbound push call")
    override suspend fun revokePush(registrationId: String): Unit = error("Unbound push call")
    override suspend fun pushAlert(alertId: String): AlertDto = error("Unbound push call")
}
