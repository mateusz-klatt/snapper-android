package ch.snapper.android

import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.access.Capability
import ch.snapper.android.features.access.Surface
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.snapper.android.data.OriginPolicy
import ch.snapper.android.data.SavedSessionLockedException
import ch.snapper.android.data.SessionClient
import ch.snapper.android.data.SessionExpiredException
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.OrderScopeChangedException
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.WalletDto
import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.MemoryPendingSlots
import ch.snapper.android.data.PendingLoad
import ch.snapper.android.data.PendingOrderRecord
import ch.snapper.android.data.PendingOrderStore
import ch.snapper.android.data.PendingRecovery
import ch.snapper.android.data.PendingPhase
import ch.snapper.android.data.PendingOutcome
import java.time.Instant
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import ch.snapper.android.data.LiveSelection
import ch.snapper.android.data.LiveSessionClient
import ch.snapper.android.data.LiveTransportClient
import ch.snapper.android.features.live.LiveConnectionStatus
import ch.snapper.android.features.live.LiveRefreshTarget
import ch.snapper.android.features.live.MarketStreamState
import java.time.Clock
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.HttpException
import ch.snapper.android.data.AccountLanguageBinding
import ch.snapper.android.data.AccountLanguageIdentity
import ch.snapper.android.data.AccountLanguageClient
import ch.snapper.android.features.accountlanguage.*
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import ch.snapper.android.features.push.*
import ch.snapper.android.data.PushClient
import ch.snapper.android.data.PushIdentity
import ch.snapper.android.data.PushBinding
import ch.snapper.android.data.AiReviewsClient
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.features.home.HomeState
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.features.wallet.WalletSelection
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class SnapperViewModel(
    private val settings: SettingsStore,
    private val sessionFactory: (String) -> SessionClient,
    private val defaultOrigin: String,
    private val allowLocalHttp: Boolean,
    private val pushPlatform: PushPlatform? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val pendingOrders: PendingOrderStore = PendingOrderStore(MemoryPendingSlots(), kotlinx.coroutines.Dispatchers.Unconfined),
    private val deviceLanguages: () -> List<Locale> = { listOf(Locale.getDefault()) },
) : ViewModel() {
    /** Serializes every locale and display preference write so the combined locale is never split. */
    private val preferenceMutex = kotlinx.coroutines.sync.Mutex()
    private val mutableState = MutableStateFlow(AppUiState(accountLanguageReady = false, home = HomeState(now = clock.instant())))
    val state = mutableState.asStateFlow()
    private var session: SessionClient? = null
    private var sessionObserver: Job? = null
    private var operation: Job? = null
    private var marketRequest: Job? = null
    private var revision = 0L
    private var sessionEpoch = 0L
    private var marketRevision = 0L
    private var orderRevision = 0L
    private var catalogRevision = 0L
    private var catalogRequest: Job? = null
    private var orderMutation: Job? = null
    private var createJob: Job? = null
    private var requestedNamespace: String? = null
    private var reviewTokens = 0L
    private var cancelTokens = 0L
    private var dispatchedCancel: Long? = null
    private var inFlightKey: String? = null
    private var reviewedKey: Pair<CreateOrderPayload, String>? = null
    private var foreground = false
    private var homeVisible = false
    private var homeTicker: Job? = null
    private var allowWalletAutoSelect = true
    @VisibleForTesting
    internal val homeTickerJob: Job? get() = homeTicker
    private var pendingAiRevision = 0L
    private var pendingAiRequest: Job? = null
    private val features = FeatureCoordinator(viewModelScope, { session }, { state.value }, { change -> mutableState.update(change) })
    private val privileged = ActionsCoordinator(viewModelScope, { session }, { state.value },
        { change -> mutableState.update(change) }, ::refresh)
    private val live = LiveCoordinator(viewModelScope, ::liveBinding, ::requestLiveSnapshot, ::refreshLiveFeature, ::publishLive)

    /** The market WebSocket stream state behind the Market screen's Live dot (decision D3); mirrored into [MarketState.stream]. */
    val marketStream: StateFlow<MarketStreamState> get() = live.marketStream

    private val accountLanguage = AccountLanguageController(viewModelScope, ::languageBinding, ::languageAccepted)

    private var languageDescriptionRevision = 0L
    private var languageDescriptionJob: Job? = null
    private var languageSession: SessionClient? = null
    private var cachedLanguageBinding: AccountLanguageBinding? = null

    private var pushSession: SessionClient? = null
    private var cachedPushBinding: PushBinding? = null
    private var pendingPushHint: PushHint? = null
    private val push = pushPlatform?.let {
        PushController(
            viewModelScope, ::pushBinding, it, BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME,
            ::canCreateDeviceRule,
        )
    }

    private fun canCreateDeviceRule(operatorPublicId: String?, walletPublicId: String?): Boolean {
        if (operatorPublicId == null) return walletPublicId == null
        val current = state.value
        if (!current.desks.loaded || current.desks.loading || current.desks.desks.none { it.publicId == operatorPublicId }) return false
        val snapshot = current.snapshot?.takeIf { sameScope(it.user, current.user) }
        return walletPublicId == null || snapshot?.wallets?.any { it.publicId == walletPublicId } == true
    }
    private fun pushBinding(): PushBinding? {
        val client = session as? PushClient ?: return null
        val profile = session?.user?.value ?: return null
        if (!sameScope(profile, state.value.user) || !profile.hasPermission("manage:self_account")) return null
        val identity = PushIdentity(state.value.backendUrl, sessionEpoch, OrderScope.from(profile))
        if (pushSession !== session || cachedPushBinding?.identity != identity) {
            pushSession = session
            cachedPushBinding = client.bindPush(identity)
        }
        return cachedPushBinding
    }
    fun openPushHint(hint: PushHint) {
        pendingPushHint = hint
        consumePushHint()
    }
    private fun consumePushHint() {
        if (!state.value.accountLanguageReady || state.value.user == null) return
        push?.synchronizeDeliveryOwner()
        push?.resumeScope()
        pendingPushHint?.let { push?.open(it) }
        pendingPushHint = null
    }

    private fun resetPushScope(retireRegistration: Boolean): Job? {
        pendingPushHint = null
        val cleanup = push?.let { controller ->
            val attempt = if (retireRegistration) controller.disable() else {
                controller.suspendScope()
                null
            }
            mutableState.update { it.copy(push = controller.state.value) }
            attempt
        }
        pushSession = null
        cachedPushBinding = null
        return cleanup
    }

    private fun languageBinding(): AccountLanguageBinding? {
        val client = session as? AccountLanguageClient ?: return null
        val profile = session?.user?.value ?: return null
        if (!sameScope(profile, state.value.user) || !profile.hasPermission("manage:self_account")) return null
        val identity = AccountLanguageIdentity(state.value.backendUrl, sessionEpoch, OrderScope.from(profile))
        if (languageSession !== session || cachedLanguageBinding?.identity != identity) {
            languageSession = session
            cachedLanguageBinding = client.bindLanguage(identity)
        }
        return cachedLanguageBinding
    }

    private fun invalidateLanguage() {
        languageDescriptionRevision++
        languageDescriptionJob?.cancel()
        accountLanguage.invalidate()
        languageSession = null
        cachedLanguageBinding = null
        mutableState.update { it.copy(accountLanguageReady = false, accountLanguage = AccountLanguageState()) }
    }

    private suspend fun synchronizeLanguage(): Boolean {
        val client = session ?: return false
        val profile = state.value.user ?: return false
        val epoch = sessionEpoch
        val binding = languageBinding()
        if (binding != null) {
            // A write from the previous scope may still be in flight, so its result must land before the comparison.
            accountLanguage.awaitSettled()
            if (languageBinding() != binding) return false
            val resolved = AccountLanguageResolver.resolve(state.value.language, deviceLanguages())
            // Every wallet or permission change starts a new scope, but the language belongs to the user account.
            if (resolved != null && resolved != client.user.value?.defaultLanguage) accountLanguage.choose(resolved)
            accountLanguage.awaitSettled()
            if (languageBinding() != binding) return false
        }
        if (session !== client || sessionEpoch != epoch || !sameScope(profile, state.value.user) ||
            !sameScope(profile, client.user.value)) return false
        mutableState.update { it.copy(accountLanguageReady = true) }
        consumePushHint()
        live.synchronizeBinding()
        return true
    }

    private fun languageAccepted(identity: AccountLanguageIdentity, language: String) {
        if (languageBinding()?.identity != identity || !state.value.accountLanguageReady ||
            accountLanguage.state.value.desired != language) return
        queueDescriptionRefresh()
    }

    private fun queueDescriptionRefresh() {
        val capturedClient = session ?: return
        val capturedEpoch = sessionEpoch
        val captured = languageBinding()
        val desired = accountLanguage.state.value.desired
        val request = languageDescriptionRevision
        languageDescriptionJob?.cancel()
        languageDescriptionJob = viewModelScope.launch {
            state.first { !it.isLoading && !it.isRestoring }
            if (session !== capturedClient || sessionEpoch != capturedEpoch || languageBinding() != captured ||
                request != languageDescriptionRevision ||
                accountLanguage.state.value.desired != desired || !state.value.accountLanguageReady) return@launch
            features.marketContextActions.retryRelated()
            refresh()
        }
    }

    private fun chooseAccountLanguage(language: String) {
        if (accountLanguage.state.value.desired == language) return
        languageDescriptionRevision++
        languageDescriptionJob?.cancel()
        accountLanguage.choose(language)
    }

    val actions = AppActions(
        login = ::login,
        refresh = ::refresh,
        selectWallet = ::selectWallet,
        logout = ::logout,
        saveBackend = ::saveBackend,
        selectLocale = ::selectLocale,
        retryAccountLanguage = accountLanguage::retry,
        push = push?.actions ?: PushActions(),
        loadHome = { loadHome(force = true) },
        homeVisible = ::setHomeVisible,
        clearError = ::clearError,
        loadMarket = ::loadMarket,
        loadCatalog = features::loadCatalog,
        marketCatalog = features.catalogActions,
        desks = features.deskActions,
        system = features.systemActions,
        records = features.recordsActions,
        notificationDefaults = features.notificationActions,
        signals = features.signalActions,
        pnl = features.pnlActions,
        refreshVenueAccounts = features::refreshAccounts,
        venueAccountsVisible = features::setAccountsVisible,
        processes = privileged.processActions,
        aiReviews = privileged.aiActions,
        positionActions = privileged.positionActions,
        loadProcesses = privileged::loadProcesses,
        loadAiReviews = privileged::loadAiReviews,
        openPositionAction = privileged::openPosition,
        selectFormattingRegion = ::selectFormattingRegion,
        selectFinancialColor = ::selectFinancialColor,
        marketContext = features.marketContextActions,
        marketDiagnostics = features.marketDiagnosticsActions,
        marketVisible = ::setMarketVisible,
        selectMarket = ::selectMarket,
        orders = OrderActions(
            open = ::openOrder, dismiss = ::dismissOrder, updateDraft = ::updateOrderDraft,
            selectExchange = ::selectOrderExchange, review = ::reviewOrder, back = ::editOrder,
            confirm = { token -> submitOrder(false, token) }, retry = { submitOrder(true) },
            requestCancel = ::requestOrderCancel, dismissCancel = ::dismissOrderCancel,
            confirmCancel = ::confirmOrderCancel, acknowledgeCancel = ::acknowledgeOrderCancel, clearResult = ::clearOrderFeedback,
            dismissCancelCleared = { mutableState.update { it.copy(cancelCleared = false) } },
            checkStatus = { refresh(); syncIntent(force = true) },
            retryCatalog = ::retryOrderCatalog, acknowledgeUnknown = ::acknowledgeUnknownOrder,
        ),
    )

    init {
        push?.let { controller -> viewModelScope.launch { controller.state.collect { value -> mutableState.update { it.copy(push = value) } } } }
        viewModelScope.launch { accountLanguage.state.collect { value -> mutableState.update { it.copy(accountLanguage = value) } } }
        viewModelScope.launch { live.marketStream.collect { value -> mutableState.update { it.copy(market = it.market.copy(stream = value)) } } }
        viewModelScope.launch {
            state.map { it.backendUrl to it.user?.let(OrderScope::from) }.distinctUntilChanged().collect { syncIntent() }
        }
        viewModelScope.launch { pendingOrders.state.collect { publishIntent() } }
        runOperation { request ->
            val preferences = settings.preferences.first()
            if (request != revision) return@runOperation
            val origin = preferences.backendUrl ?: defaultOrigin
            mutableState.update { it.copy(backendUrl = origin, language = preferences.language, displayPreferences = preferences.displayPreferences) }
            if (origin.isNotBlank()) restoreSession(request)
        }
    }

    /**
     * Restores the saved session. Only an expired or missing session ends at the login; a failure that leaves the session
     * unknown keeps [AppUiState.restorePending] set, so the shell keeps the restored stack and offers a retry (#46).
     */
    private suspend fun restoreSession(request: Long, allowUnlockPrompt: Boolean = true) {
        val client = currentSession()
        val user = try {
            client.restore()
        } catch (error: CancellationException) {
            throw error
        } catch (_: SavedSessionLockedException) {
            if (request == revision && session === client) {
                mutableState.update {
                    it.copy(
                        restorePending = allowUnlockPrompt,
                        savedSessionUnlockRequest = request.takeIf { allowUnlockPrompt },
                    )
                }
            }
            return
        } catch (error: Exception) {
            val pending = error !is SessionExpiredException && !(error is HttpException && error.code() == 401)
            if (request == revision && session === client) mutableState.update { it.copy(restorePending = pending) }
            throw error
        }
        if (request != revision || session !== client) return
        mutableState.update { it.copy(user = user, restorePending = false) }
        if (user == null) return
        live.synchronizeBinding()
        if (synchronizeLanguage() && request == revision && session === client) refreshSnapshot(client, request)
    }

    private fun retryRestore() {
        if (state.value.isLoading || !state.value.restorePending || state.value.savedSessionUnlockRequest != null) return
        runOperation { request -> restoreSession(request) }
    }

    internal fun completeSavedSessionUnlock(request: Long, authenticated: Boolean) {
        if (request != revision || state.value.savedSessionUnlockRequest != request) return
        if (!authenticated) {
            clearError()
            return
        }
        runOperation { next -> restoreSession(next, allowUnlockPrompt = false) }
    }

    /**
     * Clears the visible error. Dismissing a pending restore (the restoring view's Sign in) also closes its generation,
     * as [clearVisibleSession] does: a restore still in flight is cancelled and can no longer publish a user (#63 review).
     */
    private fun clearError() {
        if (!state.value.restorePending) return mutableState.update { it.copy(error = null) }
        revision++
        operation?.cancel()
        mutableState.update {
            it.copy(error = null, restorePending = false, isLoading = false, isRestoring = false,
                savedSessionUnlockRequest = null)
        }
    }

    fun onForeground() {
        foreground = true
        if (state.value.user != null && state.value.language.isEmpty()) {
            AccountLanguageResolver.resolve("", deviceLanguages())?.let(::chooseAccountLanguage)
        }
        features.setForeground(true)
        live.setForeground(true)
        updateHomeTicker()
        val current = state.value
        if ((current.user != null || current.restorePending) && !current.isLoading && !current.isRestoring &&
            current.savedSessionUnlockRequest == null) refresh()
    }

    fun onBackground() {
        foreground = false
        updateHomeTicker()
        features.setForeground(false)
        live.setForeground(false)
        marketRequest?.cancel()
        marketRevision++
    }

    fun setHomeVisible(visible: Boolean) {
        if (homeVisible == visible) return
        homeVisible = visible
        updateHomeTicker()
    }

    private fun updateHomeTicker() {
        val current = state.value
        val shouldRun = foreground && homeVisible && current.user != null && current.accountLanguageReady &&
            current.home.status == LiveConnectionStatus.SUBSCRIBED
        if (shouldRun && homeTicker?.isActive == true) return
        if (shouldRun) {
            homeTicker = viewModelScope.launch {
                while (isActive) {
                    delay(1_000)
                    mutableState.update { it.copy(home = it.home.copy(now = clock.instant())) }
                }
            }
        } else {
            homeTicker?.cancel()
            homeTicker = null
        }
    }

    fun loadHome(force: Boolean = false) {
        if (state.value.user == null || !state.value.accountLanguageReady) return
        features.systemActions.refresh(SystemFeed.STATUS)
        loadPendingAiReviewCount(force)
    }

    private fun invalidateHomePending() {
        pendingAiRevision++
        pendingAiRequest?.cancel()
        pendingAiRequest = null
    }

    private fun loadPendingAiReviewCount(force: Boolean = false) {
        val client = session
        val reviewClient = client as? AiReviewsClient
        val user = state.value.user
        val current = client?.user?.value
        val canPending = user != null && current != null && sameScope(user, current) &&
            Capabilities.of(user).let { it.allows(Surface.AI_REVIEWS) && it.canReadAiReviewInbox }
        if (!canPending || reviewClient == null) {
            invalidateHomePending()
            mutableState.update { it.copy(home = it.home.copy(pendingAiReviewCount = 0)) }
            return
        }
        if (!force && pendingAiRequest?.isActive == true) return
        val capturedEpoch = sessionEpoch
        val capturedScope = OrderScope.from(user)
        val capturedDelegate = user.delegatePublicId
        val request = ++pendingAiRevision
        pendingAiRequest?.cancel()
        pendingAiRequest = viewModelScope.launch {
            try {
                val count = reviewClient.pendingReviews().size
                val nowUser = state.value.user
                val liveUser = client.user.value
                if (session === client && sessionEpoch == capturedEpoch && request == pendingAiRevision &&
                    nowUser != null && liveUser != null &&
                    OrderScope.from(nowUser) == capturedScope && nowUser.delegatePublicId == capturedDelegate &&
                    OrderScope.from(liveUser) == capturedScope && liveUser.delegatePublicId == capturedDelegate
                ) {
                    mutableState.update { it.copy(home = it.home.copy(pendingAiReviewCount = count)) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (session === client && sessionEpoch == capturedEpoch && request == pendingAiRevision) {
                    mutableState.update { it.copy(home = it.home.copy(pendingAiReviewCount = 0)) }
                }
            }
        }
    }

    private fun currentSession(): SessionClient {
        session?.let { return it }
        val client = sessionFactory(state.value.backendUrl)
        session = client
        sessionObserver = viewModelScope.launch {
            client.user.collect { profile -> updateObservedProfile(client, profile) }
        }
        return client
    }

    private fun updateObservedProfile(client: SessionClient, profile: UserDto?) {
        if (session !== client || state.value.user == null) return
        if (profile == null) {
            invalidateObservedProfile(null)
            return
        }
        if (sameScope(profile, state.value.user)) {
            mutableState.update { it.copy(user = profile) }
            live.synchronizeBinding()
            return
        }
        invalidateObservedProfile(profile)
        live.synchronizeBinding()
        val languageEpoch = sessionEpoch
        viewModelScope.launch {
            val settled = synchronizeLanguage()
            if (settled && session === client && sessionEpoch == languageEpoch && state.value.snapshot == null &&
                state.value.accountLanguageReady && languageBinding() != null) queueDescriptionRefresh()
        }
    }

    private fun invalidateObservedProfile(profile: UserDto?) {
        val pushAuthorityChanged = !samePushAuthority(state.value.user, profile)
        if (profile == null || pushAuthorityChanged) allowWalletAutoSelect = true
        clearWalletScope(
            profile = profile,
            preserveOrderSegment = !pushAuthorityChanged,
            retirePushRegistration = pushAuthorityChanged,
        )
    }

    fun login(username: String, password: String) {
        if (state.value.isLoading || username.isBlank() || password.isEmpty()) return
        runOperation(isLogin = true) { request ->
            val client = currentSession()
            val epoch = sessionEpoch
            val user = client.login(username.trim(), password)
            if (request != revision || session !== client || epoch != sessionEpoch) return@runOperation
            if (state.value.user != null) resetPushScope(retireRegistration = true)
            allowWalletAutoSelect = true
            invalidateLanguage()
            mutableState.update { it.copy(user = user, snapshot = null) }
            live.synchronizeBinding()
            if (synchronizeLanguage() && request == revision && session === client) refreshSnapshot(client, request)
        }
    }

    fun refresh() {
        if (state.value.restorePending) return retryRestore()
        if (state.value.isLoading || state.value.user == null || !state.value.accountLanguageReady) return
        runOperation { request -> refreshSnapshot(currentSession(), request) }
    }

    fun selectWallet(publicId: String?) {
        if (state.value.isLoading || state.value.user == null || orderBusy()) return
        if (publicId == state.value.user?.activeWalletPublicId && state.value.snapshot != null && state.value.error == null) return
        allowWalletAutoSelect = false
        clearWalletScope(
            profile = state.value.user,
            preserveOrderSegment = true,
            retirePushRegistration = false,
            scopeConfirmed = false,
        )
        runOperation { request ->
            try {
                val client = currentSession()
                val profile = selectWalletProfile(client, publicId, request, sessionEpoch)
                if (request != revision || session !== client || !sameScope(profile, client.user.value)) return@runOperation
                if (!samePushAuthority(state.value.user, profile)) resetPushScope(retireRegistration = true)
                mutableState.update { it.copy(user = profile) }
                confirmUnknownCancelScope()
                live.synchronizeBinding()
                if (synchronizeLanguage() && request == revision && session === client) refreshSnapshot(client, request)
            } finally {
                confirmUnknownCancelScope()
            }
        }
    }

    /**
     * Settles unknown cancels kept through a wallet switch that was only requested: those whose backend and scope are
     * still current stay (rebound to the current session generation, so they can still resolve), the rest are cleared
     * with the shell-level notice. A switch the backend rejected therefore keeps them and their block.
     */
    private fun confirmUnknownCancelScope() {
        val unknown = state.value.orders.unknownCancels
        val requested = state.value.orders.requestedCancels
        if (unknown.isEmpty() && requested.isEmpty()) return
        val scope = orderScope()
        val current = { key: OrderCancelKey -> scope != null && key.scope == scope && key.backendUrl == state.value.backendUrl }
        val (kept, dropped) = unknown.partition { current(it.key) }
        updateOrders { flow ->
            flow.copy(unknownCancels = kept.map { it.copy(key = it.key.copy(generation = sessionEpoch)) },
                requestedCancels = requested.filter(current).map { it.copy(generation = sessionEpoch) })
        }
        if (dropped.isNotEmpty()) mutableState.update { it.copy(cancelCleared = true) }
    }

    private fun clearWalletScope(
        profile: UserDto?,
        preserveOrderSegment: Boolean,
        retirePushRegistration: Boolean,
        scopeConfirmed: Boolean = true,
    ) {
        resetOrderFlow(scopeChanged = scopeConfirmed)
        resetPushScope(retireRegistration = retirePushRegistration)
        invalidateLanguage()
        invalidateHomePending()
        features.invalidate(preserveOrderSegment = preserveOrderSegment)
        privileged.invalidate()
        live.invalidate()
        marketRequest?.cancel()
        marketRevision++
        sessionEpoch++
        mutableState.update {
            it.copy(user = profile, snapshot = null, market = MarketState(), home = HomeState(now = clock.instant()), sessionGeneration = sessionEpoch)
        }
        updateHomeTicker()
    }

    private suspend fun selectWalletProfile(client: SessionClient, publicId: String?, request: Long, epoch: Long): UserDto {
        val previous = state.value.user
        try {
            return client.selectWallet(publicId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (request == revision && session === client && sessionEpoch == epoch && previous != null &&
                sameScope(previous, state.value.user) && sameScope(previous, client.user.value)) {
                synchronizeLanguage()
            }
            throw error
        }
    }

    private suspend fun refreshSnapshot(client: SessionClient, request: Long) {
        val snapshot = client.snapshot()
        if (session !== client || request != revision || !sameScope(snapshot.user, client.user.value)) return
        val autoWalletId = WalletSelection.autoSelectTarget(allowWalletAutoSelect, snapshot.user.activeWalletPublicId, snapshot.wallets)
        if (autoWalletId != null) {
            allowWalletAutoSelect = false
            val profile = try {
                // The account and "no active wallet" preconditions are re-checked under the repository lock.
                client.selectWalletIfUnselected(snapshot.user, autoWalletId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (error is SessionExpiredException || (error is HttpException && error.code() == 401)) throw error
                if (request != revision || session !== client) return
                // Only a definite client-error rejection (4xx other than 408) proves the wallet did not change,
                // so only then is the unscoped snapshot still current. Any other failure (5xx or 408 from a
                // gateway, I/O or decoding after the request was sent, cookie persistence) may follow a rotation
                // the server already applied: reload the canonical scope instead of trusting the old one.
                if (isDefiniteRejection(error) && sameScope(snapshot.user, client.user.value)) {
                    publishSnapshot(client, request, snapshot)
                } else {
                    reloadCanonicalScope(client, request)
                }
                return
            }
            if (request != revision || session !== client) return
            if (profile == null) {
                // The account or active wallet changed while the selection waited and nothing was sent, so the
                // snapshot is stale. One bounded reload, independent of the auto-select flag: it never selects.
                reloadCanonicalScope(client, request)
                return
            }
            if (!sameScope(profile, client.user.value)) return
            applyAutoSelectedWallet(client, request, profile)
            return
        }
        publishSnapshot(client, request, snapshot)
    }

    private fun isDefiniteRejection(error: Exception): Boolean =
        error is HttpException && error.code() in 400..499 && error.code() != 408

    /**
     * Reads /me plus the snapshot once and publishes whatever scope the server reports now, resetting
     * wallet-scoped state first when it differs from what is displayed. Never recurses and never auto-selects.
     */
    private suspend fun reloadCanonicalScope(client: SessionClient, request: Long) {
        val canonical = client.snapshot()
        if (session !== client || request != revision || !sameScope(canonical.user, client.user.value)) return
        if (!sameScope(canonical.user, state.value.user)) {
            clearWalletScope(
                profile = canonical.user,
                preserveOrderSegment = true,
                retirePushRegistration = !samePushAuthority(state.value.user, canonical.user),
            )
            live.synchronizeBinding()
            if (!synchronizeLanguage() || request != revision || session !== client) return
        }
        publishSnapshot(client, request, canonical)
    }

    private suspend fun applyAutoSelectedWallet(client: SessionClient, request: Long, profile: UserDto) {
        if (!sameScope(profile, state.value.user)) {
            clearWalletScope(
                profile = profile,
                preserveOrderSegment = true,
                retirePushRegistration = !samePushAuthority(state.value.user, profile),
            )
        } else {
            mutableState.update { it.copy(user = profile) }
        }
        live.synchronizeBinding()
        if (synchronizeLanguage() && request == revision && session === client) {
            val scoped = client.snapshot()
            publishSnapshot(client, request, scoped)
        }
    }

    private fun publishSnapshot(client: SessionClient, request: Long, snapshot: DashboardSnapshot) {
        if (session === client && request == revision && sameScope(snapshot.user, client.user.value)) {
            mutableState.update {
                it.copy(user = snapshot.user, snapshot = snapshot,
                    orders = reconcileCancels(it.orders.copy(snapshotRefreshFailed = false), snapshot, it.backendUrl, sessionEpoch))
            }
            if (homeVisible) loadHome(force = true)
        }
    }

    private fun sameScope(first: UserDto, second: UserDto?): Boolean = second != null &&
        first.username == second.username && first.publicId == second.publicId &&
        first.primaryOperatorPublicId == second.primaryOperatorPublicId &&
        first.delegatePublicId == second.delegatePublicId &&
        first.activeWalletPublicId == second.activeWalletPublicId &&
        first.effectivePermissions.orEmpty().toSet() == second.effectivePermissions.orEmpty().toSet()

    private fun samePushAuthority(first: UserDto?, second: UserDto?): Boolean = first != null && second != null &&
        sameScope(first.copy(activeWalletPublicId = null), second.copy(activeWalletPublicId = null))

    fun logout() {
        if (orderBusy()) return
        val pushCleanup = clearVisibleSession()
        runOperation { retireSession(pushCleanup) }
    }

    fun saveBackend(rawOrigin: String) {
        if (state.value.isLoading || orderBusy()) return
        val canonical = try {
            OriginPolicy.normalize(rawOrigin, allowLocalHttp)
        } catch (_: IllegalArgumentException) {
            mutableState.update { it.copy(error = UiError.INVALID_ORIGIN) }
            return
        }
        if (canonical == state.value.backendUrl) return
        val pushCleanup = clearVisibleSession()
        runOperation { request ->
            retireSession(pushCleanup)
            settings.setBackendUrl(canonical)
            if (request == revision) mutableState.update { it.copy(backendUrl = canonical) }
        }
    }

    private fun clearVisibleSession(): Job? {
        allowWalletAutoSelect = true
        val pushCleanup = resetPushScope(retireRegistration = true)
        invalidateLanguage()
        invalidateHomePending()
        features.invalidate()
        privileged.invalidate()
        live.invalidate()
        resetOrderFlow(scopeChanged = true)
        revision++
        sessionEpoch++
        marketRevision++
        operation?.cancel()
        marketRequest?.cancel()
        sessionObserver?.cancel()
        mutableState.update {
            it.copy(user = null, snapshot = null, market = MarketState(), home = HomeState(now = clock.instant()), error = null,
                restorePending = false, sessionGeneration = sessionEpoch, savedSessionUnlockRequest = null)
        }
        updateHomeTicker()
        return pushCleanup
    }

    private suspend fun retireSession(pushCleanup: Job?) {
        val old = session
        session = null
        try {
            withTimeoutOrNull(1_500) { pushCleanup?.join() }
            withTimeoutOrNull(3_000) { old?.logout() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            // Local credentials are cleared even when remote revocation is unavailable.
        } catch (_: HttpException) {
            // Server rejection must not preserve local credentials.
        } finally {
            old?.closeAndForgetSession()
        }
    }

    /** One combined locale (iOS `LocaleSwitcher`): a country code sets both the catalog language and the region. */
    fun selectLocale(code: String) {
        if (!ch.snapper.android.data.LocaleSelection.isValid(code)) return
        viewModelScope.launch {
            preferenceMutex.withLock {
                try {
                    settings.setLocale(code)
                    val language = ch.snapper.android.data.LocaleSelection.languageOf(code)
                    mutableState.update { it.copy(language = language, displayPreferences = it.displayPreferences.copy(countryCode = code)) }
                    AccountLanguageResolver.resolve(language, deviceLanguages())?.let(::chooseAccountLanguage)
                } catch (_: IOException) {
                    mutableState.update { it.copy(error = UiError.SERVICE) }
                }
            }
        }
    }

    /**
     * The formatting region under the locale grid: a country code, "" for the device's region, or null to follow the
     * locale again. It changes number, date and currency formats only, never the language.
     */
    fun selectFormattingRegion(code: String?) {
        if (code != null && !ch.snapper.android.data.LocaleSelection.isValid(code)) return
        viewModelScope.launch {
            preferenceMutex.withLock {
                try {
                    val region = code ?: ch.snapper.android.data.LocaleSelection.localeOf(state.value.language)
                    val committed = settings.updateDisplayPreferences { it.copy(countryCode = region) }
                    mutableState.update { it.copy(displayPreferences = it.displayPreferences.copy(countryCode = committed.countryCode)) }
                } catch (_: IOException) {
                    mutableState.update { it.copy(error = UiError.SERVICE) }
                }
            }
        }
    }

    fun selectFinancialColor(preference: ch.snapper.android.data.FinancialColorPreference) {
        updateDisplayPreferences { it.copy(financialColor = preference) }
    }

    private fun updateDisplayPreferences(transform: (ch.snapper.android.data.DisplayPreferences) -> ch.snapper.android.data.DisplayPreferences) {
        viewModelScope.launch {
            preferenceMutex.withLock {
                try {
                    val committed = settings.updateDisplayPreferences(transform)
                    mutableState.update { it.copy(displayPreferences = it.displayPreferences.copy(financialColor = committed.financialColor)) }
                } catch (_: IOException) {
                    mutableState.update { it.copy(error = UiError.SERVICE) }
                }
            }
        }
    }

    /**
     * Drops the order flow but never an unresolved intent (I14): a persisted create stays in [OrderFlowState.unresolved],
     * and unknown cancels stay unless [scopeChanged] (a confirmed scope change, logout, expiry or backend). Then they, or a
     * cancel whose POST was already dispatched, raise the shell-level [AppUiState.cancelCleared] notice, which stays until
     * it is dismissed. A cancel still in preflight sent nothing, so it is simply dropped.
     */
    private fun resetOrderFlow(scopeChanged: Boolean = false) {
        val flow = state.value.orders
        val inFlight = flow.cancel?.takeIf { it.phase == CancelPhase.SUBMITTING && it.token == dispatchedCancel }
            ?.let { UnknownCancel(it.order, it.key) }
        val unknown = flow.unknownCancels + listOfNotNull(inFlight)
        val cleared = scopeChanged && unknown.isNotEmpty()
        orderRevision++
        catalogRevision++
        catalogRequest?.cancel()
        orderMutation?.cancel()
        inFlightKey = null
        reviewedKey = null
        mutableState.update {
            it.copy(orders = OrderFlowState(unresolved = it.orders.unresolved, isSubmitting = createJob?.isActive == true,
                unknownCancels = if (scopeChanged) emptyList() else unknown,
                requestedCancels = if (scopeChanged) emptyList() else it.orders.requestedCancels), cancelCleared = it.cancelCleared || cleared)
        }
        publishIntent()
    }

    /** The single submitting gate: a create, a Retry or a cancel in flight. */
    private fun orderBusy(): Boolean = state.value.orders.isSubmitting || createJob?.isActive == true

    private fun currentNamespace(): String? = state.value.user?.let { PendingOrderRecord.namespace(state.value.backendUrl, it.publicId) }

    /** The current backend and identity's slot as every activity sees it, or null until it has been read. */
    private fun slot(): PendingLoad? = currentNamespace()?.let { pendingOrders.state.value.slots[it] }
    private val intent: PendingOrderRecord? get() = slot()?.record
    private val intentUnreadable: Boolean get() = slot()?.unreadable == true

    /** The current namespace's entry for a settle that could not be stored, whatever its slot now reads. */
    private fun recovery(): PendingRecovery? = currentNamespace()?.let { pendingOrders.state.value.recoveries[it] }

    /** Whether the persisted slot of the current backend and identity has been read; until then nothing may start. */
    private fun intentReady(): Boolean = slot() != null

    /** A record, an unreadable slot or a recovery entry blocks a new create until it is acknowledged or cleared. */
    private fun createBlocked(): Boolean = intent != null || intentUnreadable || recovery() != null

    /** Reads the slot of the current backend and identity off the UI thread when either changed (or when [force]d). */
    private fun syncIntent(force: Boolean = false) {
        val namespace = currentNamespace()
        if (namespace == requestedNamespace && !force) { publishIntent(); return }
        requestedNamespace = namespace
        publishIntent()
        if (namespace != null) viewModelScope.launch { pendingOrders.load(namespace) }
    }

    /**
     * Shows the intent as unknown, or as parked (no Retry) outside the exact scope it was reviewed in. A first attempt
     * that is still in flight stays in the review dialog instead.
     */
    private fun publishIntent() {
        val record = intent
        val shared = pendingOrders.state.value
        val recovery = recovery()
        val busy = currentNamespace() in shared.inFlight
        val unresolved = when {
            !intentReady() -> null
            intentUnreadable -> recovered(recovery, busy)
            record == null -> recovery?.let { recovered(it, busy) }
            record.idempotencyKey == inFlightKey -> null
            else -> record.verifiedBody().let { body ->
                val known = recovery?.takeIf { it.key == record.idempotencyKey }?.outcome
                UnresolvedCreate(body, record.walletLabel, Instant.ofEpochMilli(record.createdAtMillis),
                    canRetry = body != null && !record.alreadySubmitted && (recovery == null || known == PendingOutcome.UNKNOWN) &&
                        !busy && createJob?.isActive != true && record.backend == state.value.backendUrl && record.scope == orderScope(),
                    alreadySubmitted = record.alreadySubmitted || known == PendingOutcome.ALREADY_SUBMITTED,
                    busy = busy, knownOutcome = known)
            }
        }
        if (state.value.orders.unresolved != unresolved) updateOrders { it.copy(unresolved = unresolved) }
    }

    /** An unreadable or emptied slot, shown from its [recovery] entry when there is one: never retryable. */
    private fun recovered(recovery: PendingRecovery?, busy: Boolean) = UnresolvedCreate(null, "", null, canRetry = false,
        alreadySubmitted = recovery?.outcome == PendingOutcome.ALREADY_SUBMITTED, busy = busy, knownOutcome = recovery?.outcome)

    /**
     * Deletes the unresolved intent (only while the slot still holds it) after the warning that it may have been placed;
     * also "Clear local record" after a settled outcome could not be stored. It claims the namespace inside its
     * coroutine, so it is refused while any activity sends, retries or clears in that namespace, and a coroutine
     * cancelled before it starts never holds a claim.
     */
    fun acknowledgeUnknownOrder() {
        val namespace = currentNamespace() ?: return
        if (orderBusy() || !intentReady() || !createBlocked()) return
        val unreadable = intentUnreadable
        val key = intent?.idempotencyKey
        val recovery = recovery()
        viewModelScope.launch {
            var claimed = false
            try {
                claimed = pendingOrders.claim(namespace)
                if (!claimed) return@launch
                val cleared = when {
                    unreadable -> pendingOrders.delete(namespace, null)
                    key != null -> pendingOrders.delete(namespace, key)
                    else -> pendingOrders.forget(namespace, requireNotNull(recovery).key)
                }
                val shared = pendingOrders.state.value
                val occupied = shared.slots[namespace]?.let { it.record != null || it.unreadable } == true || namespace in shared.recoveries
                updateOrders { it.copy(issue = if (cleared || !occupied) null else OrderIssue.SAVE_FAILED) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                updateOrders { it.copy(issue = OrderIssue.SAVE_FAILED) }
            } finally {
                if (claimed) pendingOrders.release(namespace)
            }
        }
    }

    private fun dismissOrder() {
        if (state.value.orders.isSubmitting) return
        resetOrderFlow()
    }

    /** Dismisses only the result notice; it never bumps the flow revision, so a pending reload still publishes. */
    private fun clearOrderFeedback() {
        if (state.value.orders.isSubmitting) return
        updateOrders { it.copy(outcome = null, issue = null, snapshotRefreshFailed = false) }
    }

    private fun orderWallet(): WalletDto? = state.value.snapshot?.wallets
        ?.firstOrNull { it.publicId == state.value.user?.activeWalletPublicId }

    private fun orderScope(): OrderScope? = state.value.user?.let(OrderScope::from)

    private fun orderCurrent(client: SessionClient, scope: OrderScope, request: Long): Boolean =
        session === client && request == orderRevision && orderScope() == scope &&
            client.user.value?.let(OrderScope::from) == scope

    private fun updateOrders(change: (OrderFlowState) -> OrderFlowState) {
        mutableState.update { it.copy(orders = change(it.orders)) }
    }

    fun openOrder() {
        val client = session ?: return
        val scope = orderScope() ?: return
        if (orderWallet() == null || state.value.isLoading || orderBusy() || state.value.orders.cancel != null || !intentReady() ||
            createBlocked() ||
            !Capabilities.of(scope).let { it.allows(Capability.ORDER_CREATE) && it.allows(Surface.MARKET) }) return
        resetOrderFlow()
        val request = orderRevision
        val catalog = ++catalogRevision
        updateOrders { it.copy(draft = OrderDraft(), loadingCatalog = true) }
        catalogRequest = viewModelScope.launch {
            try {
                val exchanges = client.orderExchanges(scope)
                if (!orderCurrent(client, scope, request) || catalog != catalogRevision) return@launch
                updateOrders { it.copy(exchanges = exchanges, loadingCatalog = false, issue = null) }
                exchanges.firstOrNull()?.let(::selectOrderExchange)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (orderCurrent(client, scope, request) && catalog == catalogRevision) {
                    updateOrders { it.copy(loadingCatalog = false, issue = OrderIssue.CATALOG) }
                }
            }
        }
    }

    fun selectOrderExchange(exchange: String) {
        val client = session ?: return
        val scope = orderScope() ?: return
        val flow = state.value.orders
        val draft = flow.draft ?: return
        if (flow.isSubmitting || flow.review != null || exchange !in flow.exchanges) return
        catalogRequest?.cancel()
        val catalog = ++catalogRevision
        val request = orderRevision
        updateOrders { it.copy(draft = draft.copy(exchange = exchange, instrumentPublicId = ""), instruments = emptyList(), loadingCatalog = true, issue = null) }
        catalogRequest = viewModelScope.launch {
            try {
                val instruments = client.orderInstruments(scope, exchange)
                if (orderCurrent(client, scope, request) && catalog == catalogRevision) {
                    updateOrders { it.copy(instruments = instruments, loadingCatalog = false, issue = null) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (orderCurrent(client, scope, request) && catalog == catalogRevision) {
                    updateOrders { it.copy(loadingCatalog = false, issue = OrderIssue.CATALOG) }
                }
            }
        }
    }

    fun retryOrderCatalog() {
        val draft = state.value.orders.draft ?: return
        if (draft.exchange.isEmpty()) openOrder() else selectOrderExchange(draft.exchange)
    }

    fun updateOrderDraft(draft: OrderDraft) {
        val flow = state.value.orders
        if (flow.draft == null || flow.review != null || flow.isSubmitting || draft.exchange != flow.draft.exchange) return
        updateOrders { it.copy(draft = draft, issue = null) }
    }

    fun reviewOrder() {
        val flow = state.value.orders
        val wallet = orderWallet() ?: return
        val scope = orderScope() ?: return
        val draft = flow.draft ?: return
        if (!flow.canReview || !Capabilities.of(scope).allows(Capability.ORDER_CREATE) || !intentReady() || createBlocked()) return
        val instrument = flow.instruments.firstOrNull { it.instrumentPublicId == draft.instrumentPublicId }
        val candidate = OrderForm.build(draft, instrument, wallet, "") ?: return
        val key = reviewedKey?.takeIf { it.first == candidate }?.second ?: UUID.randomUUID().toString()
        reviewedKey = candidate to key
        val body = candidate.copy(idempotencyKey = key)
        updateOrders { it.copy(review = OrderReview(body, wallet.label, scope, ++reviewTokens), issue = null) }
    }

    fun editOrder() {
        if (state.value.orders.isSubmitting) return
        updateOrders { it.copy(review = null, issue = null) }
    }

    /**
     * Confirm (with the [token] of the review it showed) or Retry. Both go through the single submitting gate, persist
     * before the send and re-read the slot right before dispatch; the exact persisted request bytes are what is sent.
     */
    fun submitOrder(retry: Boolean = false, token: Long? = state.value.orders.review?.token) {
        val client = session ?: return
        if (orderBusy() || !intentReady()) return
        val request = orderRevision
        val record = if (retry) {
            val current = intent ?: return
            if (state.value.orders.unresolved?.canRetry != true || !orderCurrent(client, current.scope, request) ||
                current.verifiedBody() == null) return
            current.copy(phase = PendingPhase.SENDING, attempts = current.attempts + 1)
        } else {
            val review = state.value.orders.review ?: return
            if (token != review.token || createBlocked()) return
            if (!orderCurrent(client, review.scope, request)) { resetOrderFlow(); return }
            runCatching {
                PendingOrderRecord.create(state.value.backendUrl, review.scope, review.walletLabel, review.body, client.orderWire(review.body), clock.millis())
            }.getOrNull() ?: return
        }
        if (record.verifiedBody() == null) return
        if (!retry) inFlightKey = record.idempotencyKey
        updateOrders { it.copy(isSubmitting = true, issue = null) }
        publishIntent()
        createJob = viewModelScope.launch {
            var claimed = false
            try {
                claimed = pendingOrders.claim(record.namespace)
                if (!claimed) { abortSend(record, null); return@launch }
                if (!persistBeforeSend(client, record, request, retry)) return@launch
                val error = try {
                    client.createOrderWire(record.scope, record.wire)
                    null
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    error
                }
                settleCreate(client, record, request, error, retry)
            } finally {
                if (claimed) pendingOrders.release(record.namespace)
            }
        }
    }

    /**
     * Reserves an empty slot (a Retry re-marks its own record), then re-reads it right before dispatch. False means
     * nothing may be sent: another instance holds the slot, the save failed, or the request is no longer current.
     */
    private suspend fun persistBeforeSend(client: SessionClient, record: PendingOrderRecord, request: Long, retry: Boolean): Boolean {
        try {
            val saved = if (retry) pendingOrders.replace(record) else pendingOrders.reserveIfEmpty(record) == null
            val stored = if (saved) pendingOrders.load(record.namespace).record else null
            if (stored == record && orderCurrent(client, record.scope, request)) return true
            val released = retry || stored != record || pendingOrders.delete(record.namespace, record.idempotencyKey)
            abortSend(record, if (released) null else OrderIssue.SAVE_FAILED)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            abortSend(record, OrderIssue.SAVE_FAILED)
        }
        return false
    }

    private fun abortSend(record: PendingOrderRecord, issue: OrderIssue?) {
        if (inFlightKey == record.idempotencyKey) inFlightKey = null
        createJob = null
        updateOrders { it.copy(isSubmitting = false, issue = issue) }
        syncIntent(force = true)
    }

    /** The outcome to keep showing, and gating new creates, when its record could not be settled. */
    private fun knownOutcome(result: CreateResult): PendingOutcome = when (result) {
        CreateResult.CREATED -> PendingOutcome.CREATED
        CreateResult.REJECTED -> PendingOutcome.REJECTED
        CreateResult.ALREADY_SUBMITTED -> PendingOutcome.ALREADY_SUBMITTED
        CreateResult.UNKNOWN -> PendingOutcome.UNKNOWN
    }

    /**
     * Persists the result first, even when the scope moved on, and only for the record the slot still holds; a stale
     * result never settles another intent. The UI changes only if the request is still current. The settle and, when
     * it is refused, the recovery entry and its tombstone run as one non-cancellable step, so a view model torn down
     * after the send can neither skip them nor release the claim between them.
     */
    private suspend fun settleCreate(client: SessionClient, record: PendingOrderRecord, request: Long, error: Exception?, retry: Boolean) {
        val result = classifyCreate(error, retry)
        val settled = when (result) {
            CreateResult.CREATED, CreateResult.REJECTED -> null
            CreateResult.ALREADY_SUBMITTED -> record.copy(phase = PendingPhase.UNKNOWN, alreadySubmitted = true)
            CreateResult.UNKNOWN -> record.copy(phase = PendingPhase.UNKNOWN)
        }
        withContext(NonCancellable) {
            val stored = try {
                if (settled == null) pendingOrders.delete(record.namespace, record.idempotencyKey) else pendingOrders.replace(settled)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            }
            if (!stored) pendingOrders.remember(record.namespace, record.idempotencyKey, knownOutcome(result))
        }
        if (inFlightKey == record.idempotencyKey) inFlightKey = null
        createJob = null
        if (!orderCurrent(client, record.scope, request)) {
            updateOrders { it.copy(isSubmitting = false) }
            publishIntent()
            return
        }
        when (result) {
            CreateResult.CREATED -> orderAccepted(client, record.scope, request, OrderOutcome.CREATED)
            CreateResult.REJECTED -> {
                val issue = when (error) {
                    is OrderRejectedException -> orderRejection(error) ?: OrderIssue.REJECTED
                    is IllegalArgumentException -> OrderIssue.INVALID_FORM
                    else -> OrderIssue.SESSION_CHANGED
                }
                if (issue == OrderIssue.SESSION_CHANGED) resetOrderFlow()
                updateOrders { it.copy(isSubmitting = false, issue = issue) }
            }
            else -> updateOrders {
                OrderFlowState(unresolved = it.unresolved, unknownCancels = it.unknownCancels, requestedCancels = it.requestedCancels,
                    issue = (error as? OrderRejectedException)?.takeIf { retry }?.let(::orderRejection))
            }
        }
        publishIntent()
    }

    /**
     * Opens the cancel dialog for the row offered under [offered] (I8): only for the backend, scope and session
     * generation the row was rendered in, and only for a binding that re-resolves against the current snapshot. A dialog
     * already pending is never replaced and nothing opens while a mutation, a draft or a refresh is in flight (I11). A
     * target whose earlier cancel is unknown stays blocked; other orders do not. A stale offer leaves
     * [OrderIssue.STALE_CANCEL].
     */
    fun requestOrderCancel(offered: OrderCancelKey) {
        val client = session ?: return
        val flow = state.value.orders
        val scope = orderScope() ?: return
        if (orderBusy() || flow.draft != null || flow.cancel != null || state.value.isLoading ||
            cancelBlocked(flow, offered.order)) return
        val sameSession = offered.backendUrl == state.value.backendUrl && offered.scope == scope && offered.generation == sessionEpoch &&
            client.user.value?.let(OrderScope::from) == scope
        val current = if (sameSession) resolveOrderCancel(offered.order, state.value.snapshot?.orders.orEmpty(), state.value.user) else null
        resetOrderFlow()
        if (current == null) {
            updateOrders { it.copy(issue = OrderIssue.STALE_CANCEL) }
            return
        }
        updateOrders { it.copy(cancel = PendingCancel(current, offered, ++cancelTokens)) }
    }

    /** Closes the cancel dialog unless its request is in flight. */
    fun dismissOrderCancel() {
        if (state.value.orders.cancel?.phase == CancelPhase.SUBMITTING || orderBusy()) return
        resetOrderFlow()
    }

    /** Drops an unknown cancel after the warning that it may have been applied. */
    fun acknowledgeOrderCancel(key: OrderCancelKey) {
        updateOrders { flow -> flow.copy(unknownCancels = flow.unknownCancels.filterNot { it.key == key }) }
    }

    /**
     * Cancels the dialog's order only for its [token], once (I11), never while a refresh is in flight (I10), and only
     * when its binding re-resolves against the snapshot current now, in the session it was offered in (I8, I9). The
     * request uses the plan of the re-resolved row; a stale binding fails with [OrderIssue.STALE_CANCEL] and sends nothing.
     */
    fun confirmOrderCancel(token: Long) {
        val client = session ?: return
        val pending = state.value.orders.cancel ?: return
        if (pending.token != token || pending.phase != CancelPhase.CONFIRMING || orderBusy() || state.value.isLoading) return
        val key = pending.key
        val request = orderRevision
        if (!orderCurrent(client, key.scope, request) || key.generation != sessionEpoch || key.backendUrl != state.value.backendUrl) {
            resetOrderFlow()
            return
        }
        val order = resolveOrderCancel(key.order, state.value.snapshot?.orders.orEmpty(), state.value.user)
        if (order == null) {
            updateOrders { it.copy(cancel = pending.copy(phase = CancelPhase.FAILED), issue = OrderIssue.STALE_CANCEL) }
            return
        }
        val sent = pending.copy(order = order, phase = CancelPhase.SUBMITTING)
        updateOrders { it.copy(cancel = sent, isSubmitting = true, outcome = null, issue = null) }
        orderMutation = viewModelScope.launch {
            val error = try {
                client.cancelOrderTracked(key.scope, order) { dispatchedCancel = sent.token }
                null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                error
            }
            settleCancel(client, sent, request, error)
        }
    }

    /**
     * Applies a cancel result only while its session, generation, revision and scope still match (I12); a stale one is
     * dropped, never applied to the new scope, because the reset that made it stale already raised the cleared notice
     * if its POST had been dispatched. A failure before dispatch is [CancelResult.NOT_SENT].
     */
    private suspend fun settleCancel(client: SessionClient, sent: PendingCancel, request: Long, error: Exception?) {
        val key = sent.key
        if (!orderCurrent(client, key.scope, request) || key.generation != sessionEpoch || state.value.orders.cancel?.token != sent.token) return
        when (classifyCancel(error, dispatchedCancel == sent.token)) {
            CancelResult.REQUESTED -> {
                updateOrders { it.copy(requestedCancels = it.requestedCancels + key) }
                orderAccepted(client, key.scope, request, OrderOutcome.CANCEL_REQUESTED)
            }
            CancelResult.REJECTED -> updateOrders {
                it.copy(isSubmitting = false, cancel = sent.copy(phase = CancelPhase.FAILED), issue = cancelRejection(error))
            }
            CancelResult.NOT_SENT -> if (error is OrderScopeChangedException || error is SessionExpiredException ||
                error is IllegalArgumentException) {
                updateOrders { it.copy(isSubmitting = false, cancel = null) }
                resetOrderFlow()
                updateOrders { it.copy(issue = OrderIssue.SESSION_CHANGED) }
            } else {
                updateOrders { it.copy(isSubmitting = false, cancel = sent.copy(phase = CancelPhase.FAILED), issue = cancelRejection(error)) }
            }
            CancelResult.UNKNOWN -> updateOrders {
                it.copy(isSubmitting = false, cancel = null, unknownCancels = it.unknownCancels + UnknownCancel(sent.order, key))
            }
        }
    }

    /**
     * Shows a confirmed create or cancel, then reloads through the shared refresh gate: [AppUiState.isLoading] is set
     * before the submitting state clears, so no cancel can bind to, or confirm against, the pre-mutation snapshot until
     * the reload settles (I10).
     */
    private fun orderAccepted(client: SessionClient, scope: OrderScope, request: Long, outcome: OrderOutcome) {
        if (!orderCurrent(client, scope, request)) return
        runOperation { operation -> reloadAfterOrder(client, scope, request, operation) }
        updateOrders {
            OrderFlowState(outcome = outcome, unresolved = it.unresolved, unknownCancels = it.unknownCancels, requestedCancels = it.requestedCancels)
        }
    }

    /**
     * Publishes the reload under its own guards (its operation revision, the session and the scope it was accepted in),
     * not the order flow's revision, so dismissing the success notice never voids a valid snapshot. A failure only marks
     * the notice; the accepted target stays blocked until a later snapshot is published.
     */
    private suspend fun reloadAfterOrder(client: SessionClient, scope: OrderScope, request: Long, operation: Long) {
        try {
            val snapshot = client.snapshot()
            if (session === client && orderScope() == scope && OrderScope.from(snapshot.user) == scope) publishSnapshot(client, operation, snapshot)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (orderCurrent(client, scope, request)) updateOrders { it.copy(snapshotRefreshFailed = true) }
        }
    }

    private fun orderRejection(error: OrderRejectedException): OrderIssue? = when {
        error.statusCode == 409 -> null
        error.statusCode == 401 -> OrderIssue.SESSION_CHANGED
        error.statusCode == 403 -> OrderIssue.FORBIDDEN
        error.errorCode == "unknown_instrument" -> OrderIssue.UNKNOWN_INSTRUMENT
        error.errorCode == "instrument_market_data_only" -> OrderIssue.OBSERVATION_ONLY
        error.errorCode == "caps_violation" -> OrderIssue.CAPS_VIOLATION
        else -> OrderIssue.REJECTED
    }

    private fun liveBinding(): LiveBinding? {
        if (!state.value.accountLanguageReady) return null
        val client = session ?: return null
        val profile = state.value.user ?: return null
        val current = client.user.value ?: return null
        if (!sameScope(profile, current)) return null
        val tickets = client as? LiveSessionClient ?: return null
        val transport = client as? LiveTransportClient ?: return null
        val identity = LiveIdentity(state.value.backendUrl, OrderScope.from(profile), profile.primaryOperatorPublicId,
            profile.delegatePublicId, sessionEpoch)
        return LiveBinding(identity, tickets, transport.liveTransport(), clock)
    }

    fun setMarketVisible(visible: Boolean) {
        live.setMarketVisible(visible)
        if (!visible) { marketRequest?.cancel(); marketRevision++ }
    }

    private fun publishLive(value: LiveViewState) {
        mutableState.update { previous ->
            val selection = value.market.selection
            val market = if (selection == null) previous.market.copy(liveStatus = value.status) else MarketState(
                exchange = selection.exchange, instrument = selection.instrument, timeframe = selection.timeframe,
                candles = value.market.candles, isLoading = value.market.loading,
                error = if (value.market.snapshotFailed) UiError.NETWORK else null,
                liveStatus = if (value.status == LiveConnectionStatus.SUBSCRIBED && selection.candleTopic !in value.acceptedTopics)
                    LiveConnectionStatus.STOPPED else value.status,
                tick = value.market.tick,
                stream = previous.market.stream,
            )
            previous.copy(
                market = market,
                home = previous.home.copy(
                    status = value.status,
                    acceptedTopics = value.acceptedTopics,
                    connectedAt = value.connectedAt,
                    lastHeartbeatAt = value.lastHeartbeatAt,
                    now = clock.instant(),
                ),
            )
        }
        updateHomeTicker()
    }

    private suspend fun refreshLiveFeature(target: LiveRefreshTarget) {
        when (target) {
            LiveRefreshTarget.ORDERS -> {
                val identity = liveBinding()?.identity ?: return
                operation?.join()
                if (liveBinding()?.identity != identity) return
                refresh()
                operation?.join()
            }
            LiveRefreshTarget.AI_REVIEWS -> {
                privileged.refreshLive(target)
                if (homeVisible) loadPendingAiReviewCount(force = true)
            }
            LiveRefreshTarget.PROCESSES -> privileged.refreshLive(target)
            else -> features.refreshLive(target)
        }
    }

    fun selectMarket(exchange: String, instrument: String, timeframe: String) = selectMarket(exchange, instrument, timeframe, false)
    fun loadMarket(exchange: String, instrument: String, timeframe: String) = selectMarket(exchange, instrument, timeframe, true)

    private fun selectMarket(exchange: String, instrument: String, timeframe: String, force: Boolean) {
        if (state.value.user?.hasPermission("read:market_data") != true) return
        val selection = LiveSelection(exchange.trim(), instrument.trim(), timeframe.trim())
        features.prepareMarketDiagnostics(selection.exchange, selection.instrument, selection.timeframe)
        if (state.value.accountLanguageReady) features.selectMarketContext(selection.exchange, selection.instrument)
        if (liveBinding() != null) live.selectMarket(selection, force)
        else {
            val previous = state.value.market
            if (force || previous.exchange != selection.exchange || previous.instrument != selection.instrument ||
                previous.timeframe != selection.timeframe || previous.candles.isEmpty()) {
                loadMarketSnapshot(selection, null)
            }
        }
    }

    private fun requestLiveSnapshot(ticket: MarketLoadTicket) {
        if (liveBinding()?.identity == ticket.identity) loadMarketSnapshot(ticket.selection, ticket)
    }

    private fun loadMarketSnapshot(selection: LiveSelection, ticket: MarketLoadTicket?) {
        val client = session ?: return
        features.probeMarketDiagnostics(selection.exchange, selection.instrument, selection.timeframe)
        marketRequest?.cancel()
        val request = ++marketRevision
        val epoch = sessionEpoch
        val query = MarketState(selection.exchange, selection.instrument, selection.timeframe, isLoading = true)
        if (ticket == null) mutableState.update { it.copy(market = query.copy(stream = it.market.stream)) }
        marketRequest = viewModelScope.launch { fetchMarketSnapshot(client, epoch, request, query, ticket) }
    }

    private fun marketSnapshotCurrent(client: SessionClient, epoch: Long, request: Long): Boolean =
        session === client && epoch == sessionEpoch && request == marketRevision

    private suspend fun fetchMarketSnapshot(
        client: SessionClient, epoch: Long, request: Long, query: MarketState, ticket: MarketLoadTicket?,
    ) {
        try {
            val candles = client.candles(query.exchange, query.instrument, query.timeframe)
            if (!marketSnapshotCurrent(client, epoch, request)) return
            if (ticket != null) live.snapshotCompleted(ticket, candles)
            else mutableState.update { it.copy(market = query.copy(candles = candles, isLoading = false, stream = it.market.stream)) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!marketSnapshotCurrent(client, epoch, request)) return
            if (ticket != null) live.snapshotFailed(ticket)
            else mutableState.update { it.copy(market = query.copy(isLoading = false, error = classify(error), stream = it.market.stream)) }
        }
    }

    private fun runOperation(isLogin: Boolean = false, action: suspend (Long) -> Unit) {
        operation?.cancel()
        val request = ++revision
        mutableState.update { it.copy(isLoading = true, error = null, savedSessionUnlockRequest = null) }
        operation = viewModelScope.launch {
            try {
                action(request)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == revision) {
                    mutableState.update { it.copy(error = classify(error, isLogin)) }
                }
            } finally {
                if (request == revision) {
                    mutableState.update { it.copy(isLoading = false, isRestoring = false) }
                }
            }
        }
    }

    private fun classify(error: Exception, isLogin: Boolean = false): UiError = when {
        error is SessionExpiredException -> UiError.SESSION_EXPIRED
        error is HttpException && error.code() == 401 -> if (isLogin) UiError.INVALID_CREDENTIALS else UiError.SESSION_EXPIRED
        error is HttpException -> UiError.SERVICE
        error is IllegalArgumentException -> UiError.INVALID_ORIGIN
        error is IOException -> UiError.NETWORK
        else -> UiError.UNKNOWN
    }

    override fun onCleared() {
        homeTicker?.cancel()
        pendingAiRequest?.cancel()
        live.invalidate()
        sessionObserver?.cancel()
        session?.close()
        session = null
    }
}
