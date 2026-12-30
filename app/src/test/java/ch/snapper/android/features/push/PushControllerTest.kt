package ch.snapper.android.features.push

import ch.snapper.android.data.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.*
import org.junit.Test

internal const val CONFIG_ID = "00000000-0000-4000-8000-000000000001"
internal const val INSTALL_ID = "00000000-0000-4000-8000-000000000002"
internal const val REG_ID = "00000000-0000-4000-8000-000000000003"
internal const val ALERT_ID = "00000000-0000-4000-8000-000000000004"
internal val configuration = PushConfiguration(CONFIG_ID, "fcm_fid", "test.app", "project", "1:123:android:abc", "public-key", "123")
internal val identity = PushIdentity("https://example.test/", 1, OrderScope("user", "viewer", null, setOf("read:notifications")))
private val testPreviewKey = "A".repeat(43)
internal class MemoryPushStore : PushStore {
    override val installationId = INSTALL_ID
    override var pendingRegistrations = emptyList<PendingPushBinding>()
    override var pendingCleanup = emptyList<AcceptedPushBinding>()
    override var accepted: AcceptedPushBinding? = null
    private val keys = mutableSetOf<String>()
    override fun seen(key: String) = key in keys
    override fun remember(key: String) { keys += key }
    override fun clearSeen() { keys.clear() }
}
internal class FakeNotice : PushNotice {
    var permission = true
    val shown = mutableListOf<PushHint>()
    override fun allowed() = permission
    override fun show(hint: PushHint) { shown += hint }
    override fun cancelAll() { shown.clear() }
}
internal class FakePlatform(val store: MemoryPushStore = MemoryPushStore()) : PushPlatform {
    val notice = FakeNotice()
    override val installationId = INSTALL_ID
    val previewBindings = mutableSetOf<String>()
    private val keys = object : PushPreviewKeys by NoPushPreviewKeys {
        override fun retain(bindingIds: Set<String>) { previewBindings.retainAll(bindingIds) }
        override fun drop(bindingId: String) { previewBindings -= bindingId }
    }
    override val delivery = PushDelivery(store, notice, previewKeys = keys) { 1000 }
    override var lease = 0L
    var registrations = 0
    var unregisters = 0
    var gate: CompletableDeferred<Unit>? = null
    var restart = false
    var fid = "fid-value"
    var provisionedPreviewKey: String? = testPreviewKey
    override fun createPreviewKey(bindingId: String): String? {
        previewBindings += bindingId
        return provisionedPreviewKey
    }
    override fun hasPreviewKey(bindingId: String) = bindingId in previewBindings
    override fun dropPreviewKey(bindingId: String) = delivery.dropPreviewKey(bindingId)
    override fun permissionGranted() = notice.permission
    override suspend fun register(configuration: PushConfiguration): String {
        registrations++; lease++
        if (restart) throw PushRestartRequiredException()
        withContext(NonCancellable) { gate?.await() }
        return fid
    }
    override suspend fun unregister(expectedLease: Long) { if (expectedLease == lease) unregisters++ }
}
internal class FakePushClient : PushClient {
    var posts = 0
    var reads = 0
    var details = 0
    var unavailable = false
    var unknown = false
    var rejected = false
    var inventoryFailure = false
    var revokeFailure = false
    var revokeGate: CompletableDeferred<Unit>? = null
    var detailGate: CompletableDeferred<Unit>? = null
    val detailGatesById = mutableMapOf<String, CompletableDeferred<Unit>>()
    var prepareGate: CompletableDeferred<Unit>? = null
    var transform: (PushRegistration) -> PushRegistration = { it }
    var config = configuration
    var command: PushRegistrationCommand? = null
    var previewSupported = false
    val previewHeaders = mutableListOf<String>()
    var differentCurrentBinding = false
    var gate: CompletableDeferred<Unit>? = null
    var rows = emptyList<PushRegistration>()
    var preferenceRows = emptyList<PushPreference>()
    var ruleWrites = 0
    var loseRuleReceipt = false
    var ruleGate: CompletableDeferred<Unit>? = null
    override suspend fun pushConfiguration() = PushConfigurationInfo(if (unavailable) "unavailable" else "configured", if (unavailable) null else config, previewSupported)
    override suspend fun pushRegistrationState(configurationId: String, installationId: String): PushRegistrationState {
        reads++
        withContext(NonCancellable) { prepareGate?.await() }
        return PushRegistrationState("opaque-revision", if (differentCurrentBinding) "other-binding" else rows.singleOrNull()?.bindingId)
    }
    override suspend fun registerPushWithPreview(command: PushRegistrationCommand, previewKey: String): PushRegistration {
        previewHeaders += previewKey
        return registerPush(command)
    }
    override suspend fun registerPush(command: PushRegistrationCommand): PushRegistration {
        posts++; this.command = command
        withContext(NonCancellable) { gate?.await() }
        if (rejected) throw PushRejectedException("android_push_revision_changed")
        val row = transform(receipt(command))
        rows = listOf(row)
        if (unknown) throw PushUncertainException()
        return row
    }
    fun receipt(command: PushRegistrationCommand) = PushRegistration(REG_ID, command.expectedUserPublicId, command.installationId,
        command.bindingId, command.configurationId, "fcm_fid", "android", "test.app", "active")
    override suspend fun pushInventory(): List<PushRegistration> { check(!inventoryFailure); return rows }
    override suspend fun pushPreferences(registrationId: String) = preferenceRows
    override suspend fun upsertDevicePushRule(registrationId: String, rule: DevicePushRule): PushPreference {
        ruleWrites++
        val saved = PushPreference(
            "rule-$ruleWrites", registrationId, rule.alertType, rule.enabled, rule.minPriority,
            rule.operatorPublicId, rule.walletPublicId, rule.quietHoursStartMin, rule.quietHoursEndMin,
            rule.muteUntil, rule.timezone,
        )
        preferenceRows = preferenceRows.filterNot { it.devicePublicId == registrationId && it.ruleKey == saved.ruleKey } + saved
        withContext(NonCancellable) { ruleGate?.await() }
        if (loseRuleReceipt) throw PushUncertainException()
        return saved
    }
    override suspend fun revokeDevicePushRule(registrationId: String, ruleId: String): PushPreference {
        ruleWrites++
        val old = preferenceRows.single { it.devicePublicId == registrationId && it.publicId == ruleId }
        preferenceRows = preferenceRows.filterNot { it == old }
        return old
    }
    override suspend fun revokePush(registrationId: String) { check(!revokeFailure); withContext(NonCancellable) { revokeGate?.await() }; rows = rows.filterNot { it.publicId == registrationId } }
    override suspend fun pushAlert(alertId: String): AlertDto {
        details++
        withContext(NonCancellable) { (detailGatesById[alertId] ?: detailGate)?.await() }
        return AlertDto(alertId, "2026-01-01T00:00:00Z", "drift", "low", title = "Authorized alert", body = "Private detail")
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PushControllerTest {
    private val previewOwner = identity.copy(actor = identity.actor.copy(
        effectivePermissions = identity.actor.effectivePermissions + "manage:self_account",
    ))

    @Test
    fun previewIsOptInAndReplacesTheActiveBindingWithoutReregisteringFirebase() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent()
        controller.actions.setPreview(true); runCurrent()
        assertEquals(0, client.posts)
        controller.enable(); runCurrent()
        assertTrue(controller.state.value.previewSupported)
        assertFalse(controller.state.value.previewEnabled)
        val generic = requireNotNull(platform.delivery.binding())
        assertTrue(client.previewHeaders.isEmpty())
        controller.actions.setPreview(true); runCurrent()
        val detailed = requireNotNull(platform.delivery.binding())
        assertNotEquals(generic.registration.bindingId, detailed.registration.bindingId)
        assertEquals(generic.firebaseInstallationId, detailed.firebaseInstallationId)
        assertEquals(listOf(testPreviewKey), client.previewHeaders)
        assertEquals(1, platform.registrations)
        assertTrue(detailed.previewSubscribed)
        assertTrue(controller.state.value.previewEnabled)
        controller.actions.setPreview(false); runCurrent()
        val retired = requireNotNull(platform.delivery.binding())
        assertNotEquals(detailed.registration.bindingId, retired.registration.bindingId)
        assertEquals(generic.firebaseInstallationId, retired.firebaseInstallationId)
        assertEquals(3, client.posts)
        assertFalse(retired.previewSubscribed)
        assertFalse(controller.state.value.previewEnabled)
        assertTrue(platform.previewBindings.isEmpty())
        assertEquals(1, client.previewHeaders.size)
    }

    @Test
    fun unsupportedAndCleartextBackendsKeepTheGenericRegistration() = runTest {
        for ((owner, advertised) in listOf(previewOwner to false, previewOwner.copy(backend = "http://example.test/") to true)) {
            val client = FakePushClient().apply { previewSupported = advertised }
            val platform = FakePlatform()
            val controller = PushController(backgroundScope, { PushBinding(owner, client) }, platform, "test.app", "1")
            controller.refresh(); runCurrent(); controller.enable(); runCurrent()
            controller.actions.setPreview(true); runCurrent()
            assertFalse(controller.state.value.previewSupported)
            assertEquals(1, client.posts)
            assertTrue(client.previewHeaders.isEmpty())
            assertTrue(platform.previewBindings.isEmpty())
        }
    }

    @Test
    fun failedOptInKeepsTheOldReceiptAndDropsTheNewKey() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val old = platform.delivery.binding()
        client.differentCurrentBinding = true
        controller.actions.setPreview(true); runCurrent()
        assertEquals(1, client.posts)
        assertEquals(old, platform.delivery.binding())
        assertTrue(platform.previewBindings.isEmpty())
        client.differentCurrentBinding = false
        client.rejected = true
        controller.actions.setPreview(true); runCurrent()
        assertEquals(2, client.posts)
        assertEquals(old, platform.delivery.binding())
        assertTrue(platform.previewBindings.isEmpty())
        assertTrue(platform.store.pendingRegistrations.isEmpty())
        assertTrue(controller.state.value.previewChangeFailed)
    }

    @Test
    fun capabilityWithdrawnBeforeOptInKeepsTheGenericRegistration() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val generic = requireNotNull(platform.delivery.binding())
        client.previewSupported = false

        controller.actions.setPreview(true)
        runCurrent()

        assertEquals(generic, platform.delivery.binding())
        assertFalse(controller.state.value.previewSupported)
        assertFalse(controller.state.value.previewEnabled)
        assertTrue(controller.state.value.previewChangeFailed)
        assertEquals(1, client.posts)
        assertTrue(platform.previewBindings.isEmpty())
    }

    @Test
    fun unavailableOrInvalidProvisioningKeyCannotReplaceTheGenericBinding() = runTest {
        listOf(null, "unusable").forEach { invalidKey ->
            val client = FakePushClient().apply { previewSupported = true }
            val platform = FakePlatform().apply { provisionedPreviewKey = invalidKey }
            val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
            controller.refresh(); runCurrent(); controller.enable(); runCurrent()
            val generic = requireNotNull(platform.delivery.binding())

            controller.actions.setPreview(true)
            runCurrent()

            assertEquals(generic, platform.delivery.binding())
            assertTrue(controller.state.value.previewChangeFailed)
            assertFalse(controller.state.value.previewEnabled)
            assertEquals(1, client.posts)
            assertTrue(client.previewHeaders.isEmpty())
            assertTrue(platform.previewBindings.isEmpty())
            assertTrue(platform.store.pendingRegistrations.isEmpty())
        }
    }

    @Test
    fun notificationPermissionLostWhilePreparingOptInPreventsKeyProvisioning() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val generic = requireNotNull(platform.delivery.binding())
        val preparing = CompletableDeferred<Unit>()
        client.prepareGate = preparing

        controller.actions.setPreview(true)
        runCurrent()
        assertEquals(PushStatus.REGISTERING, controller.state.value.status)
        platform.notice.permission = false
        preparing.complete(Unit)
        runCurrent()

        assertEquals(PushStatus.PERMISSION_REQUIRED, controller.state.value.status)
        assertEquals(generic, platform.delivery.binding())
        assertEquals(1, client.posts)
        assertTrue(client.previewHeaders.isEmpty())
        assertTrue(platform.previewBindings.isEmpty())
    }

    @Test
    fun optOutDropsTheKeyBeforePostingAndCanRetryARejectedReplacement() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        controller.actions.setPreview(true); runCurrent()
        val detailed = requireNotNull(platform.delivery.binding())
        client.gate = CompletableDeferred()
        client.rejected = true
        controller.actions.setPreview(false); runCurrent()
        assertFalse(platform.hasPreviewKey(detailed.registration.bindingId))
        assertFalse(controller.state.value.previewEnabled)
        assertTrue(controller.state.value.previewRetirementPending)
        client.gate?.complete(Unit); runCurrent()
        assertEquals(PushStatus.ACCEPTED, controller.state.value.status)
        assertTrue(controller.state.value.previewChangeFailed)
        client.rejected = false
        controller.actions.setPreview(false); runCurrent()
        assertFalse(controller.state.value.previewRetirementPending)
        assertFalse(requireNotNull(platform.delivery.binding()).previewSubscribed)
    }

    @Test
    fun invalidationClearsActiveAndPendingKeysBeforeAnyAuthenticatedCleanup() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        controller.actions.setPreview(true); runCurrent()
        val active = requireNotNull(platform.delivery.binding())
        platform.previewBindings += "abandoned-key"
        client.revokeGate = CompletableDeferred()

        val cleanup = controller.disable()
        assertTrue(platform.previewBindings.isEmpty())
        assertNull(platform.delivery.binding())
        assertEquals(listOf(active), platform.store.pendingCleanup)
        runCurrent()
        assertFalse(cleanup.isCompleted)
        client.revokeGate?.complete(Unit)
        runCurrent()
        assertTrue(cleanup.isCompleted)
        assertTrue(platform.store.pendingCleanup.isEmpty())
    }

    @Test
    fun lossOfReadPermissionRetiresLocalKeyAndRetriesOwnedRevocationUnderNewScope() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        var owner = PushBinding(previewOwner, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        controller.actions.setPreview(true); runCurrent()
        val active = requireNotNull(platform.delivery.binding())
        val changed = previewOwner.copy(actor = previewOwner.actor.copy(
            effectivePermissions = setOf("manage:self_account"),
        ))
        owner = PushBinding(changed, client)
        controller.synchronizeDeliveryOwner()
        assertNull(platform.delivery.binding())
        assertFalse(platform.hasPreviewKey(active.registration.bindingId))
        assertEquals(listOf(active), platform.store.pendingCleanup)
        runCurrent()
        assertTrue(platform.store.pendingCleanup.isEmpty())
        assertTrue(client.rows.isEmpty())
    }

    @Test
    fun coldRefreshAdoptsAnExactConfirmedPreviewReplacementWithoutReposting() = runTest {
        val client = FakePushClient().apply { previewSupported = true }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val old = requireNotNull(platform.delivery.binding())
        client.unknown = true
        controller.actions.setPreview(true); runCurrent()
        val pending = platform.store.pendingRegistrations.single()
        assertEquals(old.registration.bindingId, pending.previousBindingId)
        assertTrue(pending.previewSubscribed)
        assertEquals(old, platform.delivery.binding())
        val cold = PushController(backgroundScope, { PushBinding(previewOwner, client) }, platform, "test.app", "1")
        cold.refresh(); runCurrent()
        assertEquals(2, client.posts)
        assertEquals(pending.command.bindingId, platform.delivery.binding()?.registration?.bindingId)
        assertTrue(cold.state.value.previewEnabled)
        assertTrue(platform.store.pendingRegistrations.isEmpty())
    }

    @Test
    fun ambiguousDeviceRuleWriteRequiresAReadAndPreservesOtherScopes() = runTest {
        val manager = identity.copy(actor = identity.actor.copy(
            effectivePermissions = identity.actor.effectivePermissions + "manage:self_account",
        ))
        val scoped = PushPreference("desk-rule", REG_ID, "drift", false, "high", operatorPublicId = "desk")
        val client = FakePushClient().apply {
            preferenceRows = listOf(scoped)
            loseRuleReceipt = true
        }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(manager, client) }, platform, "test.app", "1")
        controller.refresh()
        runCurrent()
        controller.enable()
        runCurrent()
        assertEquals(PushPreferenceStatus.READY, controller.state.value.preferenceStatus)
        assertEquals(listOf(scoped), controller.state.value.preferences)

        val draft = DevicePushRule("drift", true, "low", null, null, null, "UTC")
        assertFalse(controller.actions.removePreference(ALERT_ID, scoped.publicId))
        assertTrue(controller.actions.savePreference(REG_ID, null, draft))
        runCurrent()
        assertEquals(PushPreferenceStatus.UNKNOWN, controller.state.value.preferenceStatus)
        assertFalse(controller.actions.savePreference(REG_ID, null, draft))
        runCurrent()
        assertEquals(1, client.ruleWrites)

        controller.actions.refresh()
        runCurrent()
        val saved = controller.state.value.preferences.single { it.ruleKey.scope.kind == DeviceRuleScopeKind.DEVICE }
        assertTrue(controller.actions.removePreference(REG_ID, saved.publicId))
        runCurrent()
        assertEquals(2, client.ruleWrites)
        assertEquals(listOf(scoped), controller.state.value.preferences)
    }

    @Test
    fun scopedRuleCreationAndEditingKeepAlertTypeScopeAndRegistrationFixed() = runTest {
        val manager = identity.copy(actor = identity.actor.copy(
            effectivePermissions = identity.actor.effectivePermissions + "manage:self_account",
        ))
        val deskRule = PushPreference("desk-rule", REG_ID, "drift", false, "high", operatorPublicId = "desk")
        val globalRule = PushPreference("global-rule", REG_ID, "drift", true, "low")
        val client = FakePushClient().apply { preferenceRows = listOf(deskRule, globalRule) }
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(manager, client) }, platform, "test.app", "1") { desk, wallet ->
            desk == "desk" && (wallet == null || wallet == "wallet")
        }
        controller.refresh()
        runCurrent()
        controller.enable()
        runCurrent()

        val wallet = DevicePushRule("drift", true, "low", null, null, null, "UTC", "desk", "wallet")
        assertFalse(controller.actions.savePreference(REG_ID, null, wallet.copy(operatorPublicId = null)))
        assertFalse(controller.actions.savePreference(REG_ID, null, wallet.copy(walletPublicId = "foreign")))
        assertFalse(controller.actions.savePreference(REG_ID, deskRule.publicId, wallet))
        val deskDraft = wallet.copy(alertType = "order_unknown", walletPublicId = null)
        assertTrue(controller.actions.savePreference(REG_ID, null, deskDraft))
        runCurrent()
        val otherDeskRule = controller.state.value.preferences.single { it.ruleKey == deskDraft.ruleKey }
        assertTrue(controller.actions.savePreference(REG_ID, null, wallet))
        runCurrent()
        assertFalse(controller.actions.savePreference(REG_ID, null, wallet))

        val created = controller.state.value.preferences.single { it.ruleKey == wallet.ruleKey }
        assertFalse(controller.actions.savePreference(REG_ID, created.publicId, wallet.copy(alertType = "order_unknown")))
        assertTrue(controller.actions.savePreference(REG_ID, created.publicId, wallet.copy(enabled = false)))
        runCurrent()
        val edited = controller.state.value.preferences.single { it.ruleKey == wallet.ruleKey }
        assertFalse(edited.enabled)
        assertNotEquals(created.publicId, edited.publicId)
        assertEquals(setOf(globalRule, deskRule, otherDeskRule, edited), controller.state.value.preferences.toSet())

        assertFalse(controller.actions.removePreference(ALERT_ID, edited.publicId))
        assertTrue(controller.actions.removePreference(REG_ID, deskRule.publicId))
        runCurrent()
        assertEquals(setOf(globalRule, otherDeskRule, edited), controller.state.value.preferences.toSet())
        assertEquals(4, client.ruleWrites)
    }

    @Test
    fun retiredDeviceDropsQueuedWritesAndLateRuleReceipts() = runTest {
        val manager = identity.copy(actor = identity.actor.copy(
            effectivePermissions = identity.actor.effectivePermissions + "manage:self_account",
        ))
        val client = FakePushClient()
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(manager, client) }, platform, "test.app", "1")
        val draft = DevicePushRule("drift", true, "low", null, null, null, "UTC")
        controller.refresh()
        runCurrent()
        controller.enable()
        runCurrent()

        assertTrue(controller.actions.savePreference(REG_ID, null, draft))
        controller.invalidate()
        runCurrent()
        assertEquals(0, client.ruleWrites)
        assertEquals(PushState(), controller.state.value)

        controller.refresh()
        runCurrent()
        controller.enable()
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        client.ruleGate = gate
        assertTrue(controller.actions.savePreference(REG_ID, null, draft))
        runCurrent()
        assertEquals(1, client.ruleWrites)
        controller.invalidate()
        gate.complete(Unit)
        runCurrent()
        assertEquals(PushState(), controller.state.value)
    }

    @Test
    fun walletScopeRefreshesCanonicalRulesAfterHeldMutationWithoutReplayingIt() = runTest {
        val manager = identity.copy(actor = identity.actor.copy(
            activeWalletPublicId = "first-wallet",
            effectivePermissions = identity.actor.effectivePermissions + "manage:self_account",
        ))
        val client = FakePushClient()
        val platform = FakePlatform()
        var owner = PushBinding(manager, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent()
        controller.enable(); runCurrent()
        val saved = requireNotNull(platform.delivery.binding())
        val gate = CompletableDeferred<Unit>()
        try {
            client.ruleGate = gate
            val draft = DevicePushRule("drift", true, "low", null, null, null, "UTC")
            assertTrue(controller.actions.savePreference(REG_ID, null, draft))
            runCurrent()
            assertEquals(PushPreferenceStatus.SAVING, controller.state.value.preferenceStatus)

            controller.suspendScope()
            owner = PushBinding(manager.copy(epoch = manager.epoch + 1,
                actor = manager.actor.copy(activeWalletPublicId = "next-wallet")), client)
            controller.synchronizeDeliveryOwner()
            controller.resumeScope()
            assertEquals(PushState(), controller.state.value)
            val latest = client.preferenceRows.single().copy(publicId = "server-revision", enabled = false)
            client.preferenceRows = listOf(latest)
            gate.complete(Unit); runCurrent()

            assertEquals(listOf(latest), controller.state.value.preferences)
            assertEquals(PushPreferenceStatus.READY, controller.state.value.preferenceStatus)
            assertEquals(1, client.ruleWrites)
            assertEquals(1, client.posts)
            assertEquals(saved, platform.delivery.binding())
            assertEquals(0, platform.unregisters)
        } finally { gate.complete(Unit) }
    }

    @Test fun invalidObservedFidNeverPreparesOrDispatchesBackendRegistration() = runTest {
        listOf("", "a".repeat(257), "contains space", "nonascii-ą").forEach { fid ->
            val client = FakePushClient(); val platform = FakePlatform().apply { this.fid = fid }
            val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
            controller.refresh(); runCurrent(); controller.enable(); runCurrent()
            assertEquals(PushStatus.REJECTED, controller.state.value.status)
            assertEquals(0, client.reads); assertEquals(0, client.posts)
        }
    }
    @Test fun stalePreparationCompletionCannotDispatchUnderReplacementSession() = runTest {
        val client = FakePushClient().apply { prepareGate = CompletableDeferred() }; val platform = FakePlatform()
        var owner = PushBinding(identity, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        owner = PushBinding(identity.copy(epoch = 2), client)
        controller.invalidate(); client.prepareGate!!.complete(Unit); runCurrent()
        assertEquals(0, client.posts); assertTrue(platform.delivery.pendingRegistrations().isEmpty())
        assertNull(platform.delivery.binding())
    }

    @Test fun heldCleanupBlocksSameControllerAndCannotUnregisterNewerControllerLease() = runTest {
        val client = FakePushClient(); val platform = FakePlatform()
        val first = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        first.refresh(); runCurrent(); first.enable(); runCurrent()
        client.revokeGate = CompletableDeferred()
        first.disable(); runCurrent(); first.refresh(); first.enable(); runCurrent()
        assertEquals(1, client.posts)
        val next = PushController(backgroundScope, { PushBinding(identity.copy(epoch = 2), client) }, platform, "test.app", "1")
        client.transform = { it.copy(publicId = ALERT_ID) }
        next.refresh(); runCurrent(); next.enable(); runCurrent()
        assertEquals(2, client.posts); assertEquals(PushStatus.ACCEPTED, next.state.value.status)
        client.revokeGate!!.complete(Unit); runCurrent()
        assertEquals(0, platform.unregisters)
        assertEquals(ALERT_ID, platform.delivery.binding()!!.registration.publicId)
        assertEquals(ALERT_ID, client.rows.single().publicId)
    }

    @Test fun malformedOrMismatchedConfigurationsNeverInitializeRuntime() = runTest {
        val invalid = listOf(configuration.copy(protocol = "legacy"), configuration.copy(packageName = "other.app"),
            configuration.copy(configurationId = ""), configuration.copy(projectId = ""), configuration.copy(applicationId = ""),
            configuration.copy(apiKey = " "), configuration.copy(messagingSenderId = "x".repeat(257)))
        invalid.forEach { config ->
            val client = FakePushClient().apply { this.config = config }; val platform = FakePlatform()
            val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
            controller.refresh(); runCurrent(); controller.enable(); runCurrent()
            assertEquals(PushStatus.UNAVAILABLE, controller.state.value.status); assertEquals(0, platform.registrations)
        }
    }

    @Test fun contradictoryReceiptNeverAuthorizesDeliveryOrAllowsAutomaticReplay() = runTest {
        val changes: List<(PushRegistration) -> PushRegistration> = listOf(
            { it.copy(userPublicId = "other") }, { it.copy(bindingId = "other") }, { it.copy(installationId = "other") },
            { it.copy(configurationId = "other") }, { it.copy(packageName = "other") }, { it.copy(status = "retired") },
            { it.copy(protocol = "legacy") }, { it.copy(platform = "ios") },
        )
        changes.forEach { change ->
            val client = FakePushClient().apply { transform = change }; val platform = FakePlatform()
            val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
            controller.refresh(); runCurrent(); controller.enable(); runCurrent()
            assertEquals(PushStatus.UNCERTAIN, controller.state.value.status); assertNull(platform.delivery.binding())
            controller.enable(); runCurrent(); assertEquals(1, client.posts)
        }
    }

    @Test fun authoritativeInventoryRevocationAndConfigurationReplacementClearLocalAcceptance() = runTest {
        val client = FakePushClient(); val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        controller.refresh(); runCurrent(); assertEquals(PushStatus.ACCEPTED, controller.state.value.status)
        client.rows = emptyList(); controller.refresh(); runCurrent()
        assertNull(platform.delivery.binding()); assertEquals(PushStatus.READY, controller.state.value.status)
        controller.enable(); runCurrent(); client.config = configuration.copy(configurationId = ALERT_ID)
        controller.refresh(); runCurrent(); assertNull(platform.delivery.binding())
        assertEquals(ALERT_ID, controller.state.value.configuration!!.configurationId)
    }

    @Test fun failedReconcileKeepsUnknownAndFailedBackendCleanupDoesNotSkipSdkCleanup() = runTest {
        val client = FakePushClient().apply { unknown = true }; val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        client.inventoryFailure = true; controller.reconcile(); runCurrent()
        assertEquals(PushStatus.UNCERTAIN, controller.state.value.status)
        controller.disable(); runCurrent()
        assertEquals(1, platform.unregisters); assertEquals(PushStatus.CLEANUP_PENDING, controller.state.value.status)
        assertEquals(1, platform.delivery.pendingRegistrations().size)
        client.inventoryFailure = false; client.revokeFailure = true; controller.disable(); runCurrent()
        assertEquals(2, platform.unregisters); assertEquals(1, platform.delivery.pendingCleanup().size)
    }

    @Test fun delayedAuthorizedDetailIsDiscardedAfterPermissionScopeChanges() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); var owner = PushBinding(identity, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val receipt = platform.delivery.binding()!!.registration
        client.detailGate = CompletableDeferred()
        controller.open(PushHint(CONFIG_ID, receipt.bindingId, REG_ID, ALERT_ID, 2000)); runCurrent()
        owner = PushBinding(identity.copy(actor = identity.actor.copy(effectivePermissions = emptySet())), client)
        client.detailGate!!.complete(Unit); runCurrent()
        assertNull(controller.state.value.opened?.alert)
    }

    @Test fun permissionRevokedDuringPostRetainsReceiptForCleanupAndLeavesRegistering() = runTest {
        val client = FakePushClient(); client.gate = CompletableDeferred()
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(1, platform.delivery.pendingRegistrations().size)
        platform.notice.permission = false
        client.gate!!.complete(Unit); runCurrent()
        assertNull(platform.delivery.binding())
        assertEquals(PushStatus.PERMISSION_REQUIRED, controller.state.value.status)
        assertEquals(REG_ID, platform.delivery.pendingCleanup().single().registration.publicId)
        controller.disable(); runCurrent()
        assertTrue(client.rows.isEmpty()); assertTrue(platform.delivery.pendingCleanup().isEmpty())
    }

    @Test fun uncertainPostSurvivesControllerLossAndExplicitDisableReconcilesWithoutReplay() = runTest {
        val client = FakePushClient(); client.unknown = true
        val platform = FakePlatform()
        val first = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        first.refresh(); runCurrent(); first.enable(); runCurrent()
        assertEquals(PushStatus.UNCERTAIN, first.state.value.status)
        assertEquals(1, platform.store.pendingRegistrations.size)
        val cold = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        cold.disable(); runCurrent()
        assertEquals(1, client.posts)
        assertTrue(client.rows.isEmpty())
        assertTrue(platform.store.pendingRegistrations.isEmpty())
    }

    @Test fun legacyPendingCleanupRequiresTheExactOriginalWalletAuthority() = runTest {
        val original = identity.copy(actor = identity.actor.copy(activeWalletPublicId = "original"))
        val client = FakePushClient()
        var owner = PushBinding(original.copy(actor = original.actor.copy(activeWalletPublicId = "other")), client)
        val platform = FakePlatform()
        val registration = PushRegistration(REG_ID, original.actor.publicId, INSTALL_ID, "binding", CONFIG_ID,
            "fcm_fid", "android", "test.app", "active")
        val legacy = AcceptedPushBinding(original.backend, original.legacyScopeDigest(), configuration, registration, "fid")
        platform.delivery.queueCleanup(legacy)
        client.rows = listOf(registration)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")

        controller.disable(); runCurrent()
        assertEquals(listOf(registration), client.rows)
        assertEquals(listOf(legacy), platform.delivery.pendingCleanup())

        owner = PushBinding(original, client)
        controller.disable(); runCurrent()
        assertTrue(client.rows.isEmpty())
        assertTrue(platform.delivery.pendingCleanup().isEmpty())
    }

    @Test fun deniedPermissionAndUnavailableBackendNeverInitializeSdkOrPost() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); platform.notice.permission = false
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(PushStatus.PERMISSION_REQUIRED, controller.state.value.status)
        assertEquals(0, platform.registrations); assertEquals(0, client.posts)
        client.unavailable = true; controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(PushStatus.UNAVAILABLE, controller.state.value.status); assertEquals(0, platform.registrations)
    }

    @Test fun explicitEnablePreparesRevisionAndDoubleTapSendsExactlyOnce() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); platform.gate = CompletableDeferred()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); controller.enable(); runCurrent()
        assertEquals(1, platform.registrations); assertEquals(0, client.posts)
        platform.gate!!.complete(Unit); runCurrent()
        assertEquals(1, client.posts); assertEquals("opaque-revision", client.command!!.expectedRevision)
        assertEquals("fid-value", platform.delivery.binding()!!.firebaseInstallationId)
        assertEquals(PushStatus.ACCEPTED, controller.state.value.status)
    }

    @Test fun ambiguousPostCanOnlyReconcileAndNeverReplaysOrRemints() = runTest {
        val client = FakePushClient(); client.unknown = true; val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val captured = client.command
        assertEquals(PushStatus.UNCERTAIN, controller.state.value.status); assertNull(platform.delivery.binding())
        controller.enable(); controller.refresh(); runCurrent(); assertSame(captured, client.command); assertEquals(1, client.posts)
        controller.reconcile(); runCurrent()
        assertEquals(PushStatus.ACCEPTED, controller.state.value.status); assertEquals(1, client.posts)
    }

    @Test fun absentReconciliationDoesNotResolveUnknownOrCreateNewBinding() = runTest {
        val client = FakePushClient(); client.unknown = true; val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        client.rows = emptyList(); controller.reconcile(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(PushStatus.UNCERTAIN, controller.state.value.status); assertEquals(1, client.posts)
    }

    @Test fun noncancellableOldPostCannotSurviveABASessionReplacement() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); var owner = PushBinding(identity, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); client.gate = CompletableDeferred(); controller.enable(); runCurrent()
        owner = PushBinding(identity.copy(epoch = 2, backend = "https://other.test/"), client); controller.disable()
        owner = PushBinding(identity.copy(epoch = 3), client); controller.invalidate()
        client.gate!!.complete(Unit); runCurrent()
        assertNull(platform.delivery.binding()); assertEquals(PushStatus.OFF, controller.state.value.status)
        assertEquals(1, client.posts)
    }

    @Test fun permissionRevocationDuringSdkTaskPreventsBackendRegistration() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); platform.gate = CompletableDeferred()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent(); platform.notice.permission = false
        platform.gate!!.complete(Unit); runCurrent()
        assertEquals(0, client.posts); assertNull(platform.delivery.binding())
        assertEquals(PushStatus.PERMISSION_REQUIRED, controller.state.value.status)
    }

    @Test fun differentProjectRequiresRestartAndDoesNotPost() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); platform.restart = true
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(PushStatus.RESTART_REQUIRED, controller.state.value.status); assertEquals(0, client.posts)
    }

    @Test fun knownRefusalDoesNotCreateAcceptedDeliveryBinding() = runTest {
        val client = FakePushClient(); client.rejected = true; val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        assertEquals(PushStatus.REJECTED, controller.state.value.status); assertNull(platform.delivery.binding())
    }

    @Test fun tapRequiresMatchingCurrentScopeAndFreshAuthorizedAlert() = runTest {
        val client = FakePushClient(); val platform = FakePlatform(); var owner = PushBinding(identity, client)
        val controller = PushController(backgroundScope, { owner }, platform, "test.app", "1")
        controller.refresh(); runCurrent(); controller.enable(); runCurrent()
        val receipt = platform.delivery.binding()!!.registration
        val hint = PushHint(CONFIG_ID, receipt.bindingId, REG_ID, ALERT_ID, 2000)
        controller.open(hint); runCurrent()
        val opened = controller.state.value.opened!!
        assertEquals("Private detail", opened.alert.body)
        assertEquals(PushOpened(opened.alert, identity.backend, identity.actor.publicId, identity.actor.delegatePublicId), opened)
        controller.actions.alertRouted(ALERT_ID); assertEquals(opened.copy(routed = true), controller.state.value.opened)
        owner = PushBinding(identity.copy(actor = identity.actor.copy(effectivePermissions = emptySet())), client)
        controller.open(hint); runCurrent(); assertEquals(opened.copy(routed = true), controller.state.value.opened); assertEquals(1, client.details)
        controller.disable(); runCurrent(); controller.open(hint); runCurrent(); assertEquals(1, client.details)
    }

    @Test
    fun lateReceiptCannotReplaceNewerTapAndRoutingMarksOnlyTheOpenedAlert() = runTest {
        val client = FakePushClient()
        val platform = FakePlatform()
        val controller = PushController(backgroundScope, { PushBinding(identity, client) }, platform, "test.app", "1")
        controller.refresh()
        runCurrent()
        controller.enable()
        runCurrent()
        val registration = requireNotNull(platform.delivery.binding()).registration
        val first = PushHint(CONFIG_ID, registration.bindingId, REG_ID, ALERT_ID, 2000)
        val second = first.copy(alertId = "00000000-0000-4000-8000-000000000005")
        val delayed = CompletableDeferred<Unit>()
        client.detailGatesById[first.alertId] = delayed

        controller.open(first)
        runCurrent()
        controller.open(second)
        runCurrent()
        assertEquals(second.alertId, controller.state.value.opened?.alert?.publicId)
        delayed.complete(Unit)
        runCurrent()
        assertEquals(second.alertId, controller.state.value.opened?.alert?.publicId)
        assertEquals(2, client.details)

        controller.actions.alertRouted(first.alertId)
        assertEquals(false, controller.state.value.opened?.routed)
        controller.actions.alertRouted(second.alertId)
        assertEquals(true, controller.state.value.opened?.routed)
        assertEquals(second.alertId, controller.state.value.opened?.alert?.publicId)

        client.detailGatesById[first.alertId] = CompletableDeferred(Unit)
        controller.open(first)
        runCurrent()
        assertEquals(PushOpened(controller.state.value.opened!!.alert, identity.backend, identity.actor.publicId,
            identity.actor.delegatePublicId), controller.state.value.opened)
        assertEquals(first.alertId, controller.state.value.opened?.alert?.publicId)
        assertEquals(3, client.details)
    }
}
