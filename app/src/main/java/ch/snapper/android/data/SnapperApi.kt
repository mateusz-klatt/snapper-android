package ch.snapper.android.data

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.DELETE
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PATCH
import retrofit2.http.Query
import retrofit2.http.Path

/**
 * The page the dashboard snapshot asks `GET /api/orders` for: the backend's default `limit` (newest orders first, no
 * total count). A page this full may be truncated; see `ordersComplete`.
 */
const val ORDERS_PAGE_LIMIT = 100

internal interface SnapperApi {
    @GET("api/devices/android/config") suspend fun pushConfiguration(): Response<Envelope<PushConfigurationInfo>>
    @GET("api/devices/android/registration-state") suspend fun pushRegistrationState(@Query("configuration_id") configurationId: String, @Query("installation_id") installationId: String): Envelope<PushRegistrationState>
    @POST("api/devices/android") suspend fun registerPush(
        @Body request: Envelope<PushRegistrationCommand>,
        @Header(ANDROID_PREVIEW_KEY_HEADER) previewKey: String? = null,
    ): Envelope<PushRegistration>
    @GET("api/devices/android") suspend fun pushInventory(): Envelope<List<PushRegistration>>
    @GET("api/devices/{registration}/prefs") suspend fun pushPreferences(@Path("registration") registration: String): Envelope<List<PushPreference>>
    @PATCH("api/devices/{registration}/prefs")
    suspend fun upsertDevicePushRule(
        @Path("registration") registration: String,
        @Body request: Envelope<DevicePushRule>,
    ): Envelope<PushPreference>
    @POST("api/devices/{registration}/prefs/{rule}/revoke")
    suspend fun revokeDevicePushRule(
        @Path("registration") registration: String,
        @Path("rule") rule: String,
        @Body request: Envelope<RevokeDevicePushRule>,
    ): Envelope<PushPreference>
    @DELETE("api/devices/{registration}") suspend fun revokePush(@Path("registration") registration: String): Response<Unit>
    @GET("api/alerts/{alert}") suspend fun pushAlert(@Path("alert") alert: String): Envelope<AlertDto>

    @POST("api/auth/me/update") suspend fun updateAccountLanguage(@Body request: Envelope<UpdateAccountLanguagePayload>): Envelope<UserDto>
    @GET("api/market/cache/stats/configured") suspend fun configuredPairStats(): Envelope<ConfiguredPairStatsDto>
    @POST("api/auth/ws_token") suspend fun liveTicket(): Envelope<LiveTicketPayload>
    @GET("api/candles/cache") suspend fun cachedHourly(
        @Query("exchange") exchange: String, @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String = "1h", @Query("limit") limit: Int = 25,
    ): Envelope<MarketCachedCandlesDto>
    @GET("api/instruments/{exchange}/{symbol}/related") suspend fun related(
        @Path("exchange") exchange: String, @Path("symbol") symbol: String,
    ): Envelope<RelatedMarketPayloadDto>

    @GET("api/processes/summary") suspend fun processSummary(): Envelope<ProcessSummaryDto>
    @GET("api/processes/configured") suspend fun configuredProcesses(): Envelope<List<ConfiguredProcessDto>>
    @POST("api/processes/{name}/start") suspend fun startProcess(@Path("name") name: String, @Body request: Envelope<ProcessStartPayload>): Envelope<ProcessStartDto>
    @POST("api/processes/{name}/stop") suspend fun stopProcess(@Path("name") name: String): Envelope<ProcessStopDto>
    @PATCH("api/processes/{name}/desired-state") suspend fun processDesiredState(@Path("name") name: String, @Body request: Envelope<ProcessDesiredStatePayload>): Envelope<ProcessDesiredStateDto>
    @GET("api/ai-reviews") suspend fun auditReviews(): AiReviewListResponse<AiAuditReviewDto>
    @GET("api/ai-reviews/pending") suspend fun pendingReviews(): AiReviewListResponse<AiPendingReviewDto>
    @POST("api/ai-reviews/{review}/decision") suspend fun submitDecision(@Path("review") review: String, @Body request: Envelope<AiDecisionPayload>): AiDecisionResponse
    @POST("api/execution-plans") suspend fun createBracket(@Body request: Envelope<PositionBracketPayload>): Envelope<ExecutionPlanDto>
    @POST("api/trailing-stops") suspend fun createTrailing(@Body request: Envelope<PositionTrailingPayload>): Envelope<ExecutionPlanDto>

    @GET("api/operators") suspend fun desks(): Envelope<List<DeskDto>>
    @POST("api/auth/desks/{operator}/members/{username}") suspend fun attachViewer(
        @Path("operator") operator: String, @Path("username") username: String,
    ): Envelope<String>
    @GET("api/health") suspend fun systemHealth(): Envelope<SystemHealthCheckDataDto>
    @GET("api/status") suspend fun systemStatus(): Envelope<SystemSystemStatusDataDto>
    @GET("api/strategies") suspend fun systemStrategies(): Envelope<List<SystemStrategyProcessDto>>
    @GET("api/backtests") suspend fun systemBacktests(): Envelope<List<SystemBacktestRunDataDto>>
    @GET("api/auth/users") suspend fun systemUsers(): Envelope<List<SystemUserProfileDto>>
    @GET("api/ai-delegates") suspend fun systemDelegates(): Envelope<List<SystemDelegateReadDto>>
    @GET("api/executions") suspend fun executions(@Query("wallet_public_id") walletPublicId: String?): Envelope<List<ExecutionDto>>
    @GET("api/alert_defaults") suspend fun notificationDefaults(): Envelope<List<NotificationDefaultDto>>
    @GET("api/signals") suspend fun signals(@Query("wallet_public_id") walletPublicId: String?): Envelope<List<SignalDto>>
    @GET("api/portfolio/accounts") suspend fun venueAccounts(
        @Query("wallet_public_id") walletPublicId: String?,
        @Query("include_optional_position_marks") includeOptionalPositionMarks: Boolean = true,
    ): Envelope<List<VenueAccountDto>>
    @GET("api/portfolio/pnl/series") suspend fun pnlSeries(
        @Query("wallet_public_id") walletPublicId: String, @Query("mode") mode: String,
        @Query("granularity") granularity: String, @Query("from") from: String,
        @Query("to") to: String, @Query("valuation_ccy") valuationCcy: String,
    ): Envelope<PnlSeriesDto>
    @PATCH("api/alert_defaults") suspend fun updateNotificationDefaults(@Body request: Envelope<UpdateNotificationDefaultPayload>): Envelope<NotificationDefaultDto>
    @GET("api/exchanges") suspend fun exchanges(): Envelope<List<String>>
    @GET("api/exchanges/{exchange}/instruments/detail") suspend fun instruments(@Path("exchange") exchange: String): Envelope<List<InstrumentDto>>
    @POST("api/orders") suspend fun createOrder(@Body request: Envelope<CreateOrderPayload>): Envelope<ExecutionPlanDto>
    @POST("api/orders") suspend fun createOrderRaw(@Body request: okhttp3.RequestBody): Envelope<ExecutionPlanDto>
    @POST("api/orders/{plan}/cancel") suspend fun cancelOrder(@Path("plan") plan: String, @Body request: Envelope<CancelOrderPayload>): Envelope<ExecutionPlanDto>
    @POST("api/auth/login") suspend fun login(@Body request: Envelope<LoginPayload>): Envelope<AuthPayload>
    @POST("api/auth/refresh") suspend fun refresh(@Body request: Envelope<RefreshPayload>): Envelope<AuthPayload>
    @POST("api/auth/logout") suspend fun logout(@Header("Cookie") cookies: String, @Header("X-CSRF-Token") csrf: String?): Response<Unit>
    @GET("api/auth/me") suspend fun me(): Envelope<UserDto>
    @GET("api/wallets") suspend fun wallets(): Envelope<List<WalletDto>>
    @GET("api/positions") suspend fun positions(@Query("wallet_public_id") walletPublicId: String?): Envelope<List<PositionDto>>
    @GET("api/orders") suspend fun orders(@Query("wallet_public_id") walletPublicId: String?, @Query("limit") limit: Int = ORDERS_PAGE_LIMIT): Envelope<List<OrderDto>>
    @GET("api/alerts/history") suspend fun alerts(@Query("limit") limit: Int = 100): Envelope<List<AlertDto>>
    @GET("api/candles") suspend fun candles(
        @Query("exchange") exchange: String,
        @Query("instrument") instrument: String,
        @Query("timeframe") timeframe: String,
        @Query("limit") limit: Int,
    ): Envelope<List<CandleDto>>
}
