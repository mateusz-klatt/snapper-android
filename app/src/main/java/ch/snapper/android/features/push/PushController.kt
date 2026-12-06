package ch.snapper.android.features.push

import ch.snapper.android.data.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface PushPlatform {
    val installationId: String
    fun permissionGranted(): Boolean
    suspend fun register(configuration: PushConfiguration): String
    val lease: Long
    suspend fun unregister(expectedLease: Long)
    val delivery: PushDelivery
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
    private data class Intent(val owner: PushBinding, val configuration: PushConfiguration, val command: PushRegistrationCommand)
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
                    )
                } else if (accepted == null && state.value.opened != null) {
                    clearOpened()
                }
            }
        }
    }
    val actions = PushActions(
        ::refresh, ::enable, ::disable, ::reconcile,
        alertRouted = ::alertRouted,
        savePreference = ::savePreference,
        removePreference = ::removePreference,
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
        if (owner == null) invalidate() else verifyDeliveryOwner(owner)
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
        mutable.value = state.value.copy(status = PushStatus.READY, configuration = configuration)
        refreshInventory(owner, request)
    }

    private suspend fun refreshInventory(owner: PushBinding, request: Long) {
        val inventory = owner.client.pushInventory()
        if (!current(owner, request)) return
        val active = platform.delivery.binding()
        if (active != null && inventory.none { it == active.registration }) platform.delivery.invalidate()
        mutable.value = state.value.copy(inventory = inventory, status = if (platform.delivery.binding() != null) PushStatus.ACCEPTED else PushStatus.READY)
        val accepted = platform.delivery.binding()
        if (accepted == null) {
            mutable.value = state.value.copy(preferences = emptyList(), preferenceDeviceId = null)
            return
        }
        refreshPreferences(owner, request, accepted)
    }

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
        if (busy || cleanupsInFlight > 0 || intent != null) return
        val owner = binding() ?: return
        val config = state.value.configuration ?: return
        if (!platform.permissionGranted()) { mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED); return }
        val request = revision
        busy = true
        mutable.value = state.value.copy(status = PushStatus.REGISTERING)
        scope.launch {
            try {
                register(owner, request, config)
            } catch (error: Exception) {
                registrationFailed(owner, request, error)
            } finally { finishRequest() }
        }
    }

    private fun registrationFailed(owner: PushBinding, request: Long, error: Exception) {
        if (!current(owner, request)) return
        val status = when (error) {
            is PushRestartRequiredException -> PushStatus.RESTART_REQUIRED
            is PushRejectedException -> clearRejectedIntent()
            else -> if (intent != null) PushStatus.UNCERTAIN else PushStatus.REJECTED
        }
        mutable.value = state.value.copy(status = status)
    }

    private fun clearRejectedIntent(): PushStatus {
        val cleared = runCatching { intent?.let { platform.delivery.resolved(it.command.bindingId) } }.isSuccess
        intent = null
        return if (cleared) PushStatus.REJECTED else PushStatus.CLEANUP_PENDING
    }

    private suspend fun register(owner: PushBinding, request: Long, config: PushConfiguration) {
        val fid = sdkMutex.withLock { platform.register(config) }
        if (!current(owner, request)) return
        if (!platform.permissionGranted()) { mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED); return }
        require(fid.isNotBlank() && fid.length <= 256 && fid.all { it.code in 33..126 })
        val prepared = owner.client.pushRegistrationState(config.configurationId, platform.installationId)
        if (!current(owner, request)) return
        val command = PushRegistrationCommand(protocol = "fcm_fid", configurationId = config.configurationId, packageName = packageName,
            installationId = platform.installationId, bindingId = UUID.randomUUID().toString(), expectedRevision = prepared.revision,
            firebaseInstallationId = fid, expectedUserPublicId = owner.identity.actor.publicId, appVersion = version)
        val captured = Intent(owner, config, command)
        platform.delivery.dispatched(PendingPushBinding(owner.identity.backend, owner.identity.scopeDigest(), config, command))
        intent = captured
        val receipt = owner.client.registerPush(command)
        if (current(owner, request)) accept(captured, receipt)
        else platform.delivery.queueCleanup(acceptedBinding(captured, receipt))
    }

    private fun acceptedBinding(captured: Intent, receipt: PushRegistration): AcceptedPushBinding {
        val command = captured.command
        require(receipt.userPublicId == command.expectedUserPublicId && receipt.bindingId == command.bindingId &&
            receipt.installationId == command.installationId && receipt.configurationId == command.configurationId &&
            receipt.packageName == packageName && receipt.status == "active" && receipt.protocol == "fcm_fid" && receipt.platform == "android")
        return AcceptedPushBinding(captured.owner.identity.backend, captured.owner.identity.scopeDigest(), captured.configuration, receipt, command.firebaseInstallationId)
    }

    private suspend fun accept(captured: Intent, receipt: PushRegistration) {
        val accepted = acceptedBinding(captured, receipt)
        if (!platform.permissionGranted()) {
            platform.delivery.invalidate()
            platform.delivery.queueCleanup(accepted)
            platform.delivery.resolved(captured.command.bindingId)
            intent = null
            mutable.value = state.value.copy(status = PushStatus.PERMISSION_REQUIRED)
            return
        }
        platform.delivery.accept(accepted)
        platform.delivery.resolved(captured.command.bindingId)
        intent = null
        mutable.value = state.value.copy(status = PushStatus.ACCEPTED, inventory = listOf(receipt))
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

    fun disable() {
        val owner = binding()
        val lease = platform.lease
        invalidate()
        val request = revision
        cleanupsInFlight++
        mutable.value = state.value.copy(status = PushStatus.CLEANUP_PENDING)
        scope.launch {
            try {
                val backendCleaned = runCatching { if (owner != null) cleanupBackend(owner) }.isSuccess
                val sdkCleaned = sdkMutex.withLock { runCatching { platform.unregister(lease) }.isSuccess }
                if (request == revision) {
                    val pending = runCatching { platform.delivery.pendingCleanup().isNotEmpty() || platform.delivery.pendingRegistrations().isNotEmpty() }.getOrDefault(true)
                    mutable.value = state.value.copy(status = if (!sdkCleaned || !backendCleaned || pending) PushStatus.CLEANUP_PENDING else PushStatus.OFF)
                }
            } finally { cleanupsInFlight-- }
        }
    }

    private suspend fun cleanupBackend(owner: PushBinding) {
        val identity = owner.identity
        val digests = setOf(identity.scopeDigest(), identity.legacyScopeDigest())
        val pending = platform.delivery.pendingRegistrations().filter {
            it.backend == identity.backend && it.scopeDigest in digests && it.command.expectedUserPublicId == identity.actor.publicId
        }
        if (pending.isNotEmpty()) {
            val inventory = owner.client.pushInventory()
            pending.forEach { dispatched ->
                inventory.firstOrNull { it.bindingId == dispatched.command.bindingId }?.let { receipt ->
                    val captured = Intent(owner, dispatched.configuration, dispatched.command)
                    platform.delivery.queueCleanup(acceptedBinding(captured, receipt))
                    platform.delivery.resolved(dispatched.command.bindingId)
                }
            }
        }

        val cleanup = platform.delivery.pendingCleanup().filter {
            it.backend == identity.backend && it.scopeDigest in digests && it.registration.userPublicId == identity.actor.publicId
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
