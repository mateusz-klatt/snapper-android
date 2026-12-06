package ch.snapper.android.features.access

import ch.snapper.android.features.live.LiveRefreshTarget
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.UserDto

/**
 * Permission names of the server catalog (`snapper.auth.domain.permissions.Permission`), exactly as the token-scoped
 * `effective_permissions` of `/api/auth/me` lists them. Gates read these only, never the user's role: a narrowed token
 * can lack a permission its role would grant, and the server enforces the token.
 */
object Permission {
    const val READ_MARKET_DATA = "read:market_data"
    const val READ_POSITIONS = "read:positions"
    const val READ_ORDERS = "read:orders"
    const val CREATE_ORDERS = "create:orders"
    const val CANCEL_ORDERS = "cancel:orders"
    const val READ_NOTIFICATIONS = "read:notifications"
    const val READ_ACCOUNT_STATE = "read:account_state"
    const val READ_SIGNALS = "read:signals"
    const val READ_SYSTEM_STATUS = "read:system_status"
    const val READ_PROCESSES = "read:processes"
    const val MANAGE_PROCESSES = "manage:processes"
    const val READ_AI_REVIEWS = "read:ai_reviews"
    const val SUBMIT_AI_REVIEW_DECISION = "submit:ai_review_decision"
    const val READ_STRATEGIES = "read:strategies"
    const val START_STRATEGIES = "start:strategies"
    const val STOP_STRATEGIES = "stop:strategies"
    const val CONFIGURE_STRATEGIES = "configure:strategies"
    const val READ_BACKTESTS = "read:backtests"
    const val READ_USERS = "read:users"
    const val MANAGE_USERS = "manage:users"
    const val READ_AI_INTEGRATION = "read:ai_integration"
    const val MANAGE_SELF_ACCOUNT = "manage:self_account"
    const val MANAGE_DESK_MEMBERSHIPS = "manage:desk_memberships"
    /** Global read scope; with a content read it lets a read-only token subscribe to that content's live topics. */
    const val READ_ALL_SCOPES = "read:all_scopes"
}

/**
 * The read gate of each screen family: one gate for its Home entry card, its bar item or More row, and its route, so
 * the three can never disagree. [anyOf] is any-of, as the server's `require_any_permission`; empty means any
 * authenticated session. [Capabilities.allows] adds the identity conditions of [BACKTESTS] and [AI_REVIEWS].
 *
 * Server reads behind each gate: Market `GET /api/candles`, `/api/exchanges` (`read:market_data`); Positions
 * `GET /api/positions`; Orders `GET /api/orders`; Alerts `GET /api/alerts/history` (authenticated only on the server;
 * gated on `read:notifications` like iOS); Accounts `GET /api/portfolio/accounts`; Signals `GET /api/signals`; Health
 * `GET /api/status`; Backtests `GET /api/backtests`; Processes `GET /api/processes/configured`; AI Reviews
 * `GET /api/ai-reviews`; Strategies `GET /api/strategies`; Users `GET /api/auth/users` (`read:users` or `manage:users`);
 * Delegates `GET /api/ai-delegates`. Desks (`GET /api/operators`) and notification preferences
 * (`GET /api/alert_defaults`) are authenticated only.
 */
enum class Surface(val anyOf: Set<String>) {
    HOME(emptySet()),
    SETTINGS(emptySet()),
    DESKS(emptySet()),
    NOTIFICATION_PREFERENCES(emptySet()),
    MARKET(setOf(Permission.READ_MARKET_DATA)),
    POSITIONS(setOf(Permission.READ_POSITIONS)),
    ORDERS(setOf(Permission.READ_ORDERS)),
    ALERTS(setOf(Permission.READ_NOTIFICATIONS)),
    ACCOUNTS(setOf(Permission.READ_ACCOUNT_STATE)),
    SIGNALS(setOf(Permission.READ_SIGNALS)),
    HEALTH(setOf(Permission.READ_SYSTEM_STATUS)),
    BACKTESTS(setOf(Permission.READ_BACKTESTS)),
    PROCESSES(setOf(Permission.READ_PROCESSES)),
    AI_REVIEWS(setOf(Permission.READ_AI_REVIEWS)),
    STRATEGIES(setOf(Permission.READ_STRATEGIES)),
    USERS(setOf(Permission.READ_USERS, Permission.MANAGE_USERS)),
    DELEGATES(setOf(Permission.READ_AI_INTEGRATION)),
}

/**
 * The permission each mutating action needs, matching the server route that executes it. An action is offered only
 * when its own permission is effective; a screen's read gate never implies it.
 */
enum class Capability(val permission: String) {
    /** `POST /api/ai-reviews/{id}/decision` (`require_ai_review_decision_access`). */
    AI_REVIEW_DECIDE(Permission.SUBMIT_AI_REVIEW_DECISION),
    /** Signals of a strategy: `GET /api/signals`. */
    STRATEGY_SIGNALS(Permission.READ_SIGNALS),
    /** `POST /api/processes/{name}/start` for a strategy. */
    STRATEGY_START(Permission.START_STRATEGIES),
    /** `POST /api/processes/{name}/stop` for a strategy. */
    STRATEGY_STOP(Permission.STOP_STRATEGIES),
    /** `PATCH /api/processes/{name}/config` and `POST /api/processes` for a strategy. */
    STRATEGY_CONFIGURE(Permission.CONFIGURE_STRATEGIES),
    /** `POST /api/auth/users`. */
    USER_CREATE(Permission.MANAGE_USERS),
    /** `POST /api/auth/users/{id}/update`. */
    USER_UPDATE(Permission.MANAGE_USERS),
    /** `POST /api/auth/users/{id}/deactivate`. */
    USER_DELETE(Permission.MANAGE_USERS),
    /** Start, stop and desired state of a non-strategy process (`POST /api/processes/{name}/start|stop`). */
    PROCESS_CONTROL(Permission.MANAGE_PROCESSES),
    /** `POST /api/orders`. */
    ORDER_CREATE(Permission.CREATE_ORDERS),
    /** `POST /api/orders/{plan}/cancel`. */
    ORDER_CANCEL(Permission.CANCEL_ORDERS),
    /** Bracket and trailing stop on a position: `POST /api/execution-plans`, `POST /api/trailing-stops`. */
    POSITION_PROTECT(Permission.CREATE_ORDERS),
    /** `POST /api/auth/desks/{operator}/members/{username}`. */
    DESK_MANAGE(Permission.MANAGE_DESK_MEMBERSHIPS),
    /** `PATCH /api/alert_defaults`. */
    NOTIFICATION_DEFAULTS_EDIT(Permission.MANAGE_SELF_ACCOUNT),
}

/**
 * The single gate table: every Home card, bar item, More row, route allowed-set and action button asks this.
 * [permissions] are the token-scoped `effective_permissions` of `/api/auth/me`.
 */
data class Capabilities(
    val permissions: Set<String>,
    val activeWalletPublicId: String? = null,
    val delegatePublicId: String? = null,
) {
    /** Whether the token holds any permission of [surface]'s read gate, without its identity conditions. */
    fun grants(surface: Surface): Boolean = surface.anyOf.isEmpty() || surface.anyOf.any { it in permissions }

    fun allows(capability: Capability): Boolean = capability.permission in permissions

    /**
     * Whether [surface] may be shown at all: as a Home card, a bar item or More row, and a route. Backtests also need an
     * active wallet, as on iOS. AI Reviews opens for `read:ai_reviews` (the audit list), or for a delegate that can
     * both list its pending inbox and decide on it.
     */
    fun allows(surface: Surface): Boolean = when (surface) {
        Surface.BACKTESTS -> grants(surface) && activeWalletPublicId != null
        Surface.AI_REVIEWS -> canReadAiReviewAudit || (canReadAiReviewInbox && allows(Capability.AI_REVIEW_DECIDE))
        else -> grants(surface)
    }

    /** The decision audit list: `GET /api/ai-reviews` (`read:ai_reviews`). */
    val canReadAiReviewAudit: Boolean get() = grants(Surface.AI_REVIEWS)

    /** The delegate pending inbox: `GET /api/ai-reviews/pending` (`read:signals`), which exists only for a delegate. */
    val canReadAiReviewInbox: Boolean get() = !delegatePublicId.isNullOrBlank() && Permission.READ_SIGNALS in permissions

    /** Approve or reject on a pending review: the inbox plus `submit:ai_review_decision`. */
    val canDecideAiReview: Boolean get() = canReadAiReviewInbox && allows(Capability.AI_REVIEW_DECIDE)

    /**
     * The surface a live invalidation refreshes: a live event never triggers a fetch its screen could not make.
     * Heartbeats ([LiveRefreshTarget.SYSTEM]) reload Health and the trader status, both under [Surface.HEALTH].
     */
    fun allows(target: LiveRefreshTarget): Boolean = allows(surfaceOf(target))

    companion object {
        fun surfaceOf(target: LiveRefreshTarget): Surface = when (target) {
            LiveRefreshTarget.ORDERS -> Surface.ORDERS
            LiveRefreshTarget.SIGNALS -> Surface.SIGNALS
            LiveRefreshTarget.AI_REVIEWS -> Surface.AI_REVIEWS
            LiveRefreshTarget.PROCESSES -> Surface.PROCESSES
            LiveRefreshTarget.STRATEGIES -> Surface.STRATEGIES
            LiveRefreshTarget.SYSTEM -> Surface.HEALTH
        }

        fun of(user: UserDto?): Capabilities =
            Capabilities(user?.effectivePermissions.orEmpty().toSet(), user?.activeWalletPublicId, user?.delegatePublicId)

        fun of(scope: OrderScope, delegatePublicId: String? = scope.delegatePublicId): Capabilities =
            Capabilities(scope.effectivePermissions, scope.activeWalletPublicId, delegatePublicId)
    }
}
