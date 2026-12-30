package ch.snapper.android.features.push

import ch.snapper.android.data.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

interface PushPlatform {
    val installationId: String
    fun permissionGranted(): Boolean
    suspend fun register(configuration: PushConfiguration): String
    val lease: Long
    suspend fun unregister(expectedLease: Long)
    val delivery: PushDelivery
    fun createPreviewKey(bindingId: String): String? = null
    fun hasPreviewKey(bindingId: String): Boolean = false
    fun dropPreviewKey(bindingId: String) = Unit
}
class PushRestartRequiredException : Exception()
enum class PushStatus { OFF, LOADING, UNAVAILABLE, PERMISSION_REQUIRED, READY, REGISTERING, ACCEPTED, REJECTED, UNCERTAIN, RESTART_REQUIRED, CLEANUP_PENDING }
enum class PushPreferenceStatus { LOADING, READY, SAVING, LOAD_FAILED, REJECTED, UNKNOWN }

data class PushState(
    val status: PushStatus = PushStatus.OFF,
    val configuration: PushConfiguration? = null,
    val inventory: List<PushRegistration> = emptyList(),
    val preferences: List<PushPreference> = emptyList(),
    val opened: PushOpened? = null,
    val preferenceDeviceId: String? = null,
    val preferenceStatus: PushPreferenceStatus = PushPreferenceStatus.LOADING,
    val previewSupported: Boolean = false,
    val previewEnabled: Boolean = false,
    val previewRetirementPending: Boolean = false,
    val previewChangeFailed: Boolean = false,
)
/**
 * The alert a notification tap opened, read with the authority of one signed-in actor ([actorPublicId] acting through
 * [delegatePublicId]) on one [backend]. The shell routes it to the Alert Detail once and then reports [routed], so a
 * remount never routes it again; the alert stays as that detail's fallback until the snapshot holds it.
 */
data class PushOpened(
    val alert: AlertDto,
    val backend: String,
    val actorPublicId: String,
    val delegatePublicId: String?,
    val routed: Boolean = false,
)
data class PushActions(
    val refresh: () -> Unit = {}, val enable: () -> Unit = {}, val disable: () -> Unit = {},
    val reconcile: () -> Unit = {}, val alertRouted: (String) -> Unit = {},
    val savePreference: (String, String?, DevicePushRule) -> Boolean = { _, _, _ -> false },
    val removePreference: (String, String) -> Boolean = { _, _ -> false },
    val setPreview: (Boolean) -> Unit = {},
)
/** Durable notification authority. Request bindings still carry the selected wallet and login epoch. */
fun PushIdentity.scopeDigest(): String = digest(includeWallet = false)

internal fun PushIdentity.legacyScopeDigest(): String = digest(includeWallet = true)

private fun PushIdentity.digest(includeWallet: Boolean): String {
    val values = buildList {
        if (!includeWallet) add("push-account")
        add(backend)
        add(actor.publicId)
        add(actor.username)
        if (includeWallet) add(actor.activeWalletPublicId.orEmpty())
        add(actor.primaryOperatorPublicId.orEmpty())
        add(actor.delegatePublicId.orEmpty())
        addAll(actor.effectivePermissions.sorted())
    }
    return MessageDigest.getInstance("SHA-256").digest(values.joinToString("") { "${it.length}:$it" }.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
/** All requests retain an immutable owner. Mutations never use a generic dashboard retry. */
class PushController(
    private val scope: CoroutineScope, private val binding: () -> PushBinding?, private val platform: PushPlatform,
    private val packageName: String, private val version: String,
    private val canCreateScope: (String?, String?) -> Boolean = { desk, wallet -> desk == null && wallet == null },
) {
    private data class Intent(
        val owner: PushBinding,
        val configuration: PushConfiguration,
        val command: PushRegistrationCommand,
        val previousBindingId: String? = null,
        val previewSubscribed: Boolean = false,
    )
    private var intent: Intent? = null
    private var revision = 0L
    private var alertRequest = 0L
    private var busy = false
    private var reconcileAfterScopeChange = false
    private var refreshWhenIdle = false
    private var cleanupsInFlight = 0
    private val sdkMutex = Mutex()
    private val mutable = MutableStateFlow(PushState())
    val state = mutable.asStateFlow()
    init {
        scope.launch {
            platform.delivery.bindings.collect { accepted ->
                if (accepted == null && state.value.status == PushStatus.ACCEPTED) {
                    mutable.value = state.value.copy(
                        status = PushStatus.READY, preferences = emptyList(), preferenceDeviceId = null, opened = null,
                        previewEnabled = false, previewRetirementPending = false, previewChangeFailed = false,
                    )
                } else if (accepted == null && state.value.opened != null) {
                    clearOpened()
                }
            }
        }
    }
    val actions = PushActions(
        ::refresh, ::enable, { disable() }, ::reconcile,
        alertRouted = ::alertRouted,
        savePreference = ::savePreference,
        removePreference = ::removePreference,
        setPreview = ::setPreview,
    )
    private fun current(owner: PushBinding, request: Long): Boolean = request == revision && binding()?.let {
        it.identity == owner.identity && it.client === owner.client
    } == true

    fun invalidate() {
        resetRequests()
        platform.delivery.invalidate()
        // Do not cancel a dispatched SDK operation and overlap it with its successor.
    }

    fun suspendScope() {
        binding()?.let(::verifyDeliveryOwner)
        resetRequests()
        reconcileAfterScopeChange = platform.delivery.binding() != null
    }

    fun resumeScope() {
        if (!reconcileAfterScopeChange) return
        reconcileAfterScopeChange = false
        if (busy) refreshWhenIdle = true else refresh()
    }

    private fun resetRequests() {
        revision++
        intent?.let(::discardPreviewKey)
        intent = null
        reconcileAfterScopeChange = false
        refreshWhenIdle = false
        mutable.value = PushState()
    }

    private fun finishRequest() {
        busy = false
        if (!refreshWhenIdle) return
        refreshWhenIdle = false
        refresh()
    }

    fun synchronizeDeliveryOwner() {
        val owner = binding()
        if (owner == null) {
            invalidate()
        } else {
            verifyDeliveryOwner(owner)
            if (!busy && platform.delivery.binding() == null) retryPreviewCleanup(owner)
        }
    }

    private fun verifyDeliveryOwner(owner: PushBinding) {
        val saved = platform.delivery.binding() ?: return
        val identity = owner.identity
        if (saved.backend != identity.backend || saved.registration.userPublicId != identity.actor.publicId) {
            platform.delivery.invalidate()
            return
        }
        val digest = identity.scopeDigest()
        when (saved.scopeDigest) {
            digest -> Unit
            identity.legacyScopeDigest() -> {
                if (matchesInstalledReceipt(saved)) platform.delivery.migrateScopeDigest(saved, digest)
                else platform.delivery.invalidate()
            }
            else -> platform.delivery.invalidate()
        }
    }

    private fun matchesInstalledReceipt(saved: AcceptedPushBinding): Boolean = runCatching {
        val receipt = saved.registration
        valid(saved.configuration) && receipt.installationId == platform.installationId &&
            receipt.configurationId == saved.configuration.configurationId && receipt.packageName == packageName &&
            receipt.status == "active" && receipt.protocol == "fcm_fid" && receipt.platform == "android"
    }.getOrDefault(false)

    fun refresh() {
        if (busy || cleanupsInFlight > 0 || state.value.status == PushStatus.UNCERTAIN) return
        val owner = binding() ?: return
        val request = revision
        busy = true
        mutable.value = state.value.copy(status = PushStatus.LOADING)
        scope.launch {
            try {
                refreshConfiguration(owner, request)
            } catch (_: Exception) {
                if (current(owner, request)) mutable.value = state.value.copy(status = PushStatus.UNAVAILABLE)
            } finally { finishRequest() }
        }
    }

    private suspend fun refreshConfiguration(owner: PushBinding, request: Long) {
        val info = owner.client.pushConfiguration()
        if (!current(owner, request)) return
        val configuration = info.configuration?.takeIf { info.availability == "configured" && valid(it) }
        if (configuration == null) {
            platform.delivery.invalidate()
            mutable.value = PushState(PushStatus.UNAVAILABLE)
            return
        }
        val saved = platform.delivery.binding()
        if (saved != null && saved.configuration != configuration) platform.delivery.invalidate()
        verifyDeliveryOwner(owner)
        mutable.value = state.value.copy(
            status = PushStatus.READY,
            configuration = configuration,
            previewSupported = info.previewSupported && previewAuthorized(owner),
            previewChangeFailed = false,
        )
        refreshInventory(owner, request)
    }

    private suspend fun refreshInventory(owner: PushBinding, request: Long) {
        val inventory = owner.client.pushInventory()
        if (!current(owner, request)) return
        val active = platform.delivery.binding()
        if (active != null && recoverPreviewReplacement(owner, active, inventory)) return
        val confirmed = active?.registration?.bindingId
        if (confirmed != null && platform.delivery.pendingRegistrations().any { it.command.bindingId == confirmed }) {
            platform.delivery.resolved(confirmed)
        }
        if (active != null && inventory.none { it == active.registration }) platform.delivery.invalidate()
        mutable.value = state.value.copy(inventory = inventory, status = if (platform.delivery.binding() != null) PushStatus.ACCEPTED else PushStatus.READY)
        val accepted = platform.delivery.binding()
        updatePreviewState(accepted)
        if (accepted == null) {
            retryPreviewCleanup(owner)
            mutable.value = state.value.copy(preferences = emptyList(), preferenceDeviceId = null)
            return
        }
        refreshPreferences(owner, request, accepted)
    }

    private suspend fun recoverPreviewReplacement(
        owner: PushBinding, active: AcceptedPushBinding, inventory: List<PushRegistration>,
    ): Boolean {
        if (!matchesInstalledReceipt(active) || active.scopeDigest != owner.identity.scopeDigest()) return false
        val pending = platform.delivery.pendingRegistrations().lastOrNull {
            it.previousBindingId == active.registration.bindingId && it.backend == owner.identity.backend &&
                it.scopeDigest == owner.identity.scopeDigest() && it.configuration == active.configuration &&
                it.command.expectedUserPublicId == owner.identity.actor.publicId &&
                it.command.firebaseInstallationId == active.firebaseInstallationId
        } ?: return false
        val captured = Intent(owner, pending.configuration, pending.command, pending.previousBindingId, pending.previewSubscribed)
        val receipt = inventory.firstOrNull { it.bindingId == pending.command.bindingId }
        intent = captured
        updatePreviewState(active)
        mutable.value = state.value.copy(status = PushStatus.UNCERTAIN, inventory = inventory)
        if (receipt != null) {
            try {
                accept(captured, receipt)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Leave the journal for a fresh authorized read or explicit cleanup.
            }
        }
        return true
    }

    private fun updatePreviewState(accepted: AcceptedPushBinding?) {
        val subscribed = accepted?.previewSubscribed == true
        val enabled = accepted != null && subscribed && !accepted.previewSuppressed &&
            runCatching { platform.hasPreviewKey(accepted.registration.bindingId) }.getOrDefault(false)
        mutable.value = state.value.copy(previewEnabled = enabled, previewRetirementPending = subscribed && !enabled)
    }

    private fun previewAuthorized(owner: PushBinding): Boolean = owner.identity.backend.toHttpUrlOrNull()?.isHttps == true &&
        "read:notifications" in owner.identity.actor.effectivePermissions &&
        "manage:self_account" in owner.identity.actor.effectivePermissions

    private fun currentDevice(owner: PushBinding, request: Long, accepted: AcceptedPushBinding): Boolean =
        current(owner, request) && platform.delivery.binding() == accepted

    private suspend fun refreshPreferences(owner: PushBinding, request: Long, accepted: AcceptedPushBinding) {
        val deviceId = accepted.registration.publicId
        val display = state.value
        mutable.value = display.copy(
            preferenceDeviceId = deviceId, preferenceStatus = PushPreferenceStatus.LOADING,
            preferences = display.preferences.takeIf { display.preferenceDeviceId == deviceId }.orEmpty(),
        )
        try {
            val rows = owner.client.pushPreferences(deviceId)
            check(rows.all { it.devicePublicId == deviceId } && rows.distinctBy { it.ruleKey }.size == rows.size)
            if (currentDevice(owner, request, accepted)) {
                mutable.value = state.value.copy(preferences = rows, preferenceStatus = PushPreferenceStatus.READY)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (currentDevice(owner, request, accepted)) {
                mutable.value = state.value.copy(preferenceStatus = PushPreferenceStatus.LOAD_FAILED)
            }
        }
    }

    private fun savePreference(deviceId: String, existingId: String?, rule: DevicePushRule): Boolean {
        if (rule.alertType !in deviceRuleAlertTypes || rule.minPriority !in deviceRulePriorities) return false
        if (rule.walletPublicId != null && rule.operatorPublicId == null) return false
        val preferences = state.value.preferences
        val key = rule.ruleKey
        val authorized = if (existingId == null) {
            canCreateScope(rule.operatorPublicId, rule.walletPublicId) && preferences.none { it.ruleKey == key }
        } else {
            preferences.any { it.devicePublicId == deviceId && it.publicId == existingId && it.ruleKey == key }
        }
        if (!authorized) return false
        return mutatePreference(deviceId) { client, rows ->
            val saved = client.upsertDevicePushRule(deviceId, rule)
            check(saved.devicePublicId == deviceId && saved.ruleKey == key)
            rows.filterNot { it.ruleKey == key } + saved
        }
    }

    private fun removePreference(deviceId: String, ruleId: String): Boolean {
        val existing = state.value.preferences.singleOrNull { it.devicePublicId == deviceId && it.publicId == ruleId }
            ?: return false
        return mutatePreference(deviceId) { client, rows ->
            val removed = client.revokeDevicePushRule(deviceId, existing.publicId)
            check(removed.publicId == existing.publicId && removed.devicePublicId == deviceId && removed.ruleKey == existing.ruleKey)
            rows.filterNot { it.publicId == existing.publicId }
        }
    }

    private fun mutatePreference(
        deviceId: String,
        write: suspend (PushClient, List<PushPreference>) -> List<PushPreference>,
    ): Boolean {
        val display = state.value
        if (busy || cleanupsInFlight > 0 || display.status != PushStatus.ACCEPTED ||
            display.preferenceStatus !in setOf(PushPreferenceStatus.READY, PushPreferenceStatus.REJECTED)
        ) return false
        val owner = binding() ?: return false
        if ("manage:self_account" !in owner.identity.actor.effectivePermissions) return false
        val accepted = platform.delivery.binding() ?: return false
        if (display.preferenceDeviceId != deviceId || accepted.registration.publicId != deviceId ||
            accepted.scopeDigest != owner.identity.scopeDigest()
        ) return false
        val request = revision
        busy = true
        mutable.value = display.copy(preferenceStatus = PushPreferenceStatus.SAVING)
        scope.launch {
            try {
                if (!currentDevice(owner, request, accepted)) return@launch
                val rows = write(owner.client, display.preferences)
                if (currentDevice(owner, request, accepted)) {
                    mutable.value = state.value.copy(preferences = rows, preferenceStatus = PushPreferenceStatus.READY)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (currentDevice(owner, request, accepted)) {
                    val status = if (error is PushRejectedException && error.statusCode != 404) {
                        PushPreferenceStatus.REJECTED
                    } else PushPreferenceStatus.UNKNOWN
                    mutable.value = state.value.copy(preferenceStatus = status)
                }
            } finally { finishRequest() }
        }
        return true
    }

    private fun valid(config: PushConfiguration): Boolean = config.protocol == "fcm_fid" && config.packageName == packageName &&
        listOf(config.configurationId, config.projectId, config.applicationId, config.apiKey, config.messagingSenderId).all { it.isNotBlank() && it.length <= 256 }

    fun enable() {
        if (busy || cleanupsInFlight > 0 || previewCleanup?.isActive == true || intent != null) return
        if (platform.delivery.binding()?.previewSubscribed == true) return
        val owner = binding() ?: return
        val config = state.value.configuration ?: return
        if (!platform.permissionGranted()) { mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED); return }
        startRegistration(owner, config)
    }

    private fun setPreview(enabled: Boolean) {
        val display = state.value
        if (busy || cleanupsInFlight > 0 || intent != null || display.status != PushStatus.ACCEPTED) return
        val owner = binding() ?: return
        val active = platform.delivery.binding() ?: return
        if (!matchesInstalledReceipt(active) || active.scopeDigest != owner.identity.scopeDigest() || display.configuration != active.configuration) return
        if (enabled) {
            if (!previewAuthorized(owner) || !display.previewSupported || display.previewEnabled || !platform.permissionGranted()) return
        } else if (!active.previewSubscribed) return
        startRegistration(owner, active.configuration, active, enabled)
    }

    private fun startRegistration(
        owner: PushBinding, config: PushConfiguration, previous: AcceptedPushBinding? = null, preview: Boolean = false,
    ) {
        val request = revision
        busy = true
        mutable.value = state.value.copy(status = PushStatus.REGISTERING, previewChangeFailed = false)
        scope.launch {
            try {
                var prior = previous
                if (prior != null) {
                    if (!currentDevice(owner, request, prior)) return@launch
                    if (preview) {
                        if (!confirmPreviewCapability(owner, request, prior)) return@launch
                    } else {
                        platform.dropPreviewKey(prior.registration.bindingId)
                        prior = platform.delivery.binding()
                        updatePreviewState(prior)
                        if (prior == null) throw PushRejectedException()
                    }
                }
                register(owner, request, config, prior, preview)
            } catch (error: Exception) {
                registrationFailed(owner, request, error, previous)
            } finally { finishRequest() }
        }
    }

    private suspend fun confirmPreviewCapability(
        owner: PushBinding, request: Long, previous: AcceptedPushBinding,
    ): Boolean {
        val info = owner.client.pushConfiguration()
        if (!currentDevice(owner, request, previous)) return false
        if (info.previewSupported && info.configuration == previous.configuration && info.availability == "configured") return true
        mutable.value = state.value.copy(status = PushStatus.ACCEPTED, previewSupported = false, previewChangeFailed = true)
        return false
    }

    private fun registrationFailed(owner: PushBinding, request: Long, error: Exception, previous: AcceptedPushBinding?) {
        if (!current(owner, request)) return
        val status = when (error) {
            is PushRestartRequiredException -> PushStatus.RESTART_REQUIRED
            is PushRejectedException -> clearRejectedIntent()
            else -> if (intent != null) PushStatus.UNCERTAIN else PushStatus.REJECTED
        }
        val active = platform.delivery.binding()
        val keptPrior = previous != null && previous.registration.bindingId == active?.registration?.bindingId &&
            status == PushStatus.REJECTED
        updatePreviewState(active)
        mutable.value = state.value.copy(
            status = if (keptPrior) PushStatus.ACCEPTED else status,
            previewChangeFailed = keptPrior,
        )
    }

    private fun clearRejectedIntent(): PushStatus {
        val cleared = runCatching {
            intent?.let {
                discardPreviewKey(it)
                platform.delivery.resolved(it.command.bindingId)
            }
        }.isSuccess
        intent = null
        return if (cleared) PushStatus.REJECTED else PushStatus.CLEANUP_PENDING
    }

    private fun discardPreviewKey(captured: Intent) {
        if (captured.previewSubscribed) platform.dropPreviewKey(captured.command.bindingId)
    }

    private suspend fun register(
        owner: PushBinding, request: Long, config: PushConfiguration, previous: AcceptedPushBinding?, preview: Boolean,
    ) {
        val fid = previous?.firebaseInstallationId ?: sdkMutex.withLock { platform.register(config) }
        if (!current(owner, request)) return
        if ((previous == null || preview) && !platform.permissionGranted()) {
            mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED)
            return
        }
        require(fid.isNotBlank() && fid.length <= 256 && fid.all { it.code in 33..126 })
        val prepared = owner.client.pushRegistrationState(config.configurationId, platform.installationId)
        if (!current(owner, request)) return
        if (preview && !platform.permissionGranted()) {
            mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED)
            return
        }
        if (previous != null && (!currentDevice(owner, request, previous) || prepared.currentBindingId != previous.registration.bindingId)) {
            throw PushRejectedException()
        }
        val command = PushRegistrationCommand(protocol = "fcm_fid", configurationId = config.configurationId, packageName = packageName,
            installationId = platform.installationId, bindingId = UUID.randomUUID().toString(), expectedRevision = prepared.revision,
            firebaseInstallationId = fid, expectedUserPublicId = owner.identity.actor.publicId, appVersion = version)
        val captured = Intent(owner, config, command, previous?.registration?.bindingId, preview)
        dispatchRegistration(captured, request)
    }

    private suspend fun dispatchRegistration(captured: Intent, request: Long) {
        val owner = captured.owner
        val command = captured.command
        val key = try {
            val created = if (captured.previewSubscribed) {
                platform.createPreviewKey(command.bindingId)?.takeIf(String::isCanonicalAndroidPreviewKey)
                    ?: throw PushRejectedException()
            } else null
            platform.delivery.dispatched(PendingPushBinding(
                owner.identity.backend, owner.identity.scopeDigest(), captured.configuration, command,
                captured.previousBindingId, captured.previewSubscribed,
            ))
            created
        } catch (error: Exception) {
            discardPreviewKey(captured)
            throw error
        }
        intent = captured
        try {
            val receipt = if (key == null) owner.client.registerPush(command) else owner.client.registerPushWithPreview(command, key)
            if (current(owner, request)) accept(captured, receipt)
            else {
                discardPreviewKey(captured)
                platform.delivery.queueCleanup(acceptedBinding(captured, receipt))
            }
        } catch (error: Exception) {
            if (!current(owner, request)) discardPreviewKey(captured)
            throw error
        }
    }

    private fun acceptedBinding(captured: Intent, receipt: PushRegistration): AcceptedPushBinding {
        val command = captured.command
        require(receipt.userPublicId == command.expectedUserPublicId && receipt.bindingId == command.bindingId &&
            receipt.installationId == command.installationId && receipt.configurationId == command.configurationId &&
            receipt.packageName == packageName && receipt.status == "active" && receipt.protocol == "fcm_fid" && receipt.platform == "android")
        return AcceptedPushBinding(
            captured.owner.identity.backend, captured.owner.identity.scopeDigest(), captured.configuration, receipt,
            command.firebaseInstallationId, previewSubscribed = captured.previewSubscribed,
        )
    }

    private suspend fun accept(captured: Intent, receipt: PushRegistration) {
        val accepted = acceptedBinding(captured, receipt)
        if (!platform.permissionGranted()) {
            discardPreviewKey(captured)
            platform.delivery.invalidate()
            platform.delivery.queueCleanup(accepted)
            platform.delivery.resolved(captured.command.bindingId)
            intent = null
            mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED)
            return
        }
        try {
            platform.delivery.accept(accepted)
        } catch (error: Exception) {
            discardPreviewKey(captured)
            throw error
        }
        platform.delivery.resolved(captured.command.bindingId)
        intent = null
        mutable.value = state.value.copy(status = PushStatus.ACCEPTED, inventory = listOf(receipt), previewChangeFailed = false)
        updatePreviewState(accepted)
        refreshPreferences(captured.owner, revision, accepted)
    }

    /** Pure read reconciliation: uncertainty never triggers another POST or a fresh binding automatically. */
    fun reconcile() {
        if (busy || cleanupsInFlight > 0) return
        val captured = intent ?: return
        val request = revision
        if (!current(captured.owner, request)) return
        busy = true
        scope.launch {
            try {
                val rows = captured.owner.client.pushInventory()
                if (!current(captured.owner, request)) return@launch
                rows.firstOrNull { it.bindingId == captured.command.bindingId }?.let { accept(captured, it) }
            } catch (_: Exception) { /* Preserve uncertainty, including failed reads. */ }
            finally { finishRequest() }
        }
    }

    fun disable(): Job {
        val owner = binding()
        val lease = platform.lease
        val backendAttempt = CompletableDeferred<Unit>()
        invalidate()
        val request = revision
        cleanupsInFlight++
        mutable.value = state.value.copy(status = PushStatus.CLEANUP_PENDING)
        scope.launch {
            try {
                val backendCleaned = try {
                    runCatching { if (owner != null) cleanupBackend(owner) }.isSuccess
                } finally {
                    backendAttempt.complete(Unit)
                }
                val sdkCleaned = sdkMutex.withLock { runCatching { platform.unregister(lease) }.isSuccess }
                if (request == revision) {
                    val pending = runCatching { platform.delivery.pendingCleanup().isNotEmpty() || platform.delivery.pendingRegistrations().isNotEmpty() }.getOrDefault(true)
                    mutable.value = state.value.copy(status = if (!sdkCleaned || !backendCleaned || pending) PushStatus.CLEANUP_PENDING else PushStatus.OFF)
                }
            } finally { cleanupsInFlight-- }
        }.invokeOnCompletion { backendAttempt.complete(Unit) }
        return backendAttempt
    }

    private var previewCleanup: Job? = null

    private fun retryPreviewCleanup(owner: PushBinding) {
        if (previewCleanup?.isActive == true || !hasRetiredPreview(owner.identity)) return
        previewCleanup = scope.launch {
            try {
                cleanupBackend(owner, previewsOnly = true)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Retry from the durable cleanup journal on the next authenticated refresh.
            }
        }
    }

    private fun hasRetiredPreview(identity: PushIdentity): Boolean = runCatching {
        platform.delivery.pendingCleanup().any {
            it.previewSubscribed && it.backend == identity.backend && it.registration.userPublicId == identity.actor.publicId
        } || platform.delivery.pendingRegistrations().any {
            it.previewSubscribed && it.backend == identity.backend && it.command.expectedUserPublicId == identity.actor.publicId
        }
    }.getOrDefault(false)

    private suspend fun cleanupBackend(owner: PushBinding, previewsOnly: Boolean = false) {
        val identity = owner.identity
        val digests = setOf(identity.scopeDigest(), identity.legacyScopeDigest())
        val pending = platform.delivery.pendingRegistrations().filter {
            it.backend == identity.backend && it.command.expectedUserPublicId == identity.actor.publicId &&
                (it.previewSubscribed || !previewsOnly && it.scopeDigest in digests)
        }
        if (pending.isNotEmpty()) {
            val inventory = owner.client.pushInventory()
            pending.forEach { dispatched ->
                inventory.firstOrNull { it.bindingId == dispatched.command.bindingId }?.let { receipt ->
                    val captured = Intent(owner, dispatched.configuration, dispatched.command, dispatched.previousBindingId, dispatched.previewSubscribed)
                    discardPreviewKey(captured)
                    platform.delivery.queueCleanup(acceptedBinding(captured, receipt))
                    platform.delivery.resolved(dispatched.command.bindingId)
                }
            }
        }

        val cleanup = platform.delivery.pendingCleanup().filter {
            it.backend == identity.backend && it.registration.userPublicId == identity.actor.publicId &&
                (it.previewSubscribed || !previewsOnly && it.scopeDigest in digests)
        }
        cleanup.forEach { old ->
            try {
                owner.client.revokePush(old.registration.publicId)
                platform.delivery.cleaned(old)
            } catch (error: PushRejectedException) {
                if (error.statusCode == 404) platform.delivery.cleaned(old)
            } catch (_: Exception) {
                // Durable pending record survives offline/expired-auth cleanup. No credential is persisted here.
            }
        }
    }

    private fun clearOpened() {
        alertRequest++
        mutable.value = state.value.copy(opened = null)
    }

    private fun alertRouted(publicId: String) {
        val opened = state.value.opened?.takeIf { it.alert.publicId == publicId } ?: return
        mutable.value = state.value.copy(opened = opened.copy(routed = true))
    }

    fun open(hint: PushHint) {
        val owner = binding() ?: return
        val request = revision
        val saved = platform.delivery.binding() ?: return
        if (!platform.delivery.matches(hint) || saved.scopeDigest != owner.identity.scopeDigest() || "read:notifications" !in owner.identity.actor.effectivePermissions) return
        val openRequest = ++alertRequest
        scope.launch {
            try {
                if (openRequest != alertRequest || !currentDevice(owner, request, saved) || !platform.delivery.matches(hint)) {
                    return@launch
                }
                val alert = owner.client.pushAlert(hint.alertId)
                if (openRequest == alertRequest && currentDevice(owner, request, saved) &&
                    platform.delivery.matches(hint) && alert.publicId == hint.alertId
                ) mutable.value = state.value.copy(opened = PushOpened(
                    alert, owner.identity.backend, owner.identity.actor.publicId, owner.identity.actor.delegatePublicId,
                ))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A failed authorized read cannot open an alert.
            }
        }
    }
}
