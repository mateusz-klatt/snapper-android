package ch.snapper.android

import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.OrderScope

enum class OrderOutcome { CREATED, CANCEL_REQUESTED, UNKNOWN }

enum class OrderIssue {
    INVALID_FORM, CATALOG, NETWORK, REJECTED, FORBIDDEN, SESSION_CHANGED,
    UNKNOWN_INSTRUMENT, OBSERVATION_ONLY, CAPS_VIOLATION,

    /** The order offered for cancellation changed, left the wallet scope or is no longer cancellable: nothing was sent. */
    STALE_CANCEL,

    /** A scope change cleared a create or cancel whose outcome was unknown; it may have been accepted. Acknowledged by the user. */
    UNKNOWN_CLEARED,
}

data class OrderDraft(
    val exchange: String = "",
    val instrumentPublicId: String = "",
    val side: String = "buy",
    val orderType: String = "limit",
    val quantity: String = "",
    val price: String = "",
    val stopPrice: String = "",
    val leverage: String = "",
    val reduceOnly: Boolean = false,
)

data class OrderReview(val body: CreateOrderPayload, val walletLabel: String, val scope: OrderScope)

data class OrderFlowState(
    val draft: OrderDraft? = null,
    val exchanges: List<String> = emptyList(),
    val instruments: List<InstrumentDto> = emptyList(),
    val loadingCatalog: Boolean = false,
    val review: OrderReview? = null,
    val pendingCancel: OrderDto? = null,
    val cancelScope: OrderScope? = null,
    /** Identifies the pending cancel dialog; Confirm must carry it, and it is spent by the first Confirm. */
    val cancelToken: Long? = null,
    val isSubmitting: Boolean = false,
    val outcome: OrderOutcome? = null,
    val issue: OrderIssue? = null,
    val snapshotRefreshFailed: Boolean = false,
    val isDismissed: Boolean = false,
) {
    val canReview: Boolean get() = !loadingCatalog && !isSubmitting && review == null &&
        outcome != OrderOutcome.UNKNOWN && draft?.let { form ->
            OrderForm.isValid(form, instruments.firstOrNull { it.instrumentPublicId == form.instrumentPublicId })
        } == true
}

data class OrderActions(
    val open: () -> Unit = {},
    val dismiss: () -> Unit = {},
    val updateDraft: (OrderDraft) -> Unit = {},
    val selectExchange: (String) -> Unit = {},
    val review: () -> Unit = {},
    val back: () -> Unit = {},
    val confirm: () -> Unit = {},
    val retry: () -> Unit = {},
    val requestCancel: (OrderCancelKey) -> Unit = {},
    val dismissCancel: () -> Unit = {},
    val confirmCancel: (Long) -> Unit = {},
    val clearResult: () -> Unit = {},
    val checkStatus: () -> Unit = {},
    val retryCatalog: () -> Unit = {},
    val acknowledgeUnknown: () -> Unit = {},
)

private val terminalOrderStatuses = setOf("filled", "cancelled", "canceled", "rejected", "expired", "closed")

/**
 * Whether the user may drop an unknown outcome after a warning: always for a cancel (no idempotency key to keep), and
 * for a create only when its wallet is no longer in the snapshot, so it can never be retried from the right wallet.
 */
fun unknownAcknowledgeable(flow: OrderFlowState, snapshot: DashboardSnapshot?): Boolean {
    if (flow.outcome != OrderOutcome.UNKNOWN || flow.isSubmitting) return false
    val review = flow.review ?: return true
    return snapshot != null && snapshot.wallets.none { it.publicId == review.body.walletPublicId }
}

/**
 * Resolves an unknown cancel from a fresh [snapshot]: when its order is gone or terminal, nothing is left to cancel or
 * double-cancel, so the flow clears and swiping works again. Anything else is returned unchanged.
 */
fun resolveUnknownCancel(flow: OrderFlowState, snapshot: DashboardSnapshot): OrderFlowState {
    val cancel = flow.pendingCancel
    if (flow.outcome != OrderOutcome.UNKNOWN || flow.isSubmitting || flow.review != null || cancel == null) return flow
    val current = snapshot.orders.firstOrNull { it.publicId == cancel.publicId }
    return if (current == null || current.status.lowercase() in terminalOrderStatuses) OrderFlowState() else flow
}
