package ch.snapper.android.features.system

import ch.snapper.android.UiError
import ch.snapper.android.data.*
import ch.snapper.android.features.access.Capabilities
import ch.snapper.android.features.access.Surface

/** Payloads only: the shared session transport unwraps envelopes and owns authentication. */
interface SystemClient {
    suspend fun systemHealth(): SystemHealthCheckDataDto
    suspend fun systemStatus(): SystemSystemStatusDataDto
    suspend fun systemStrategies(): List<SystemStrategyProcessDto>
    suspend fun systemBacktests(): List<SystemBacktestRunDataDto>
    suspend fun systemUsers(): List<SystemUserProfileDto>
    suspend fun systemDelegates(): List<SystemDelegateReadDto>
}

/** Each feed loads under the read gate of its [surface] in the [Capabilities] table, so a feed never outlives its screen. */
enum class SystemFeed(val surface: Surface) {
    HEALTH(Surface.HEALTH), STATUS(Surface.HEALTH),
    STRATEGIES(Surface.STRATEGIES), BACKTESTS(Surface.BACKTESTS),
    USERS(Surface.USERS), DELEGATES(Surface.DELEGATES);

    /** The full screen gate, identity conditions included (Backtests need an active wallet). */
    fun isAllowed(capabilities: Capabilities): Boolean = capabilities.allows(surface)

    /** Permission-only check for rendering a feed's own state; the route has already applied the full gate. */
    fun isGranted(permissions: Set<String>): Boolean = Capabilities(permissions).grants(surface)
}

data class SystemFeedState<T>(val value: T? = null, val isLoading: Boolean = false, val error: UiError? = null)

data class SystemState(
    val permissions: Set<String> = emptySet(),
    /** A refresh found no session to read [permissions] from, so a restored detail fails with Retry instead of spinning. */
    val unavailable: Boolean = false,
    val health: SystemFeedState<SystemHealthCheckDataDto> = SystemFeedState(),
    val status: SystemFeedState<SystemSystemStatusDataDto> = SystemFeedState(),
    val strategies: SystemFeedState<List<SystemStrategyProcessDto>> = SystemFeedState(),
    val backtests: SystemFeedState<List<SystemBacktestRunDataDto>> = SystemFeedState(),
    val users: SystemFeedState<List<SystemUserProfileDto>> = SystemFeedState(),
    val delegates: SystemFeedState<List<SystemDelegateReadDto>> = SystemFeedState(),
)

fun interface SystemActions {
    fun refresh(feed: SystemFeed)
}
