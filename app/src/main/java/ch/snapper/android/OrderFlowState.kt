package ch.snapper.android

import ch.snapper.android.data.CreateOrderPayload
import ch.snapper.android.data.InstrumentDto
import ch.snapper.android.data.OrderRejectedException
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.OrderScopeChangedException
import ch.snapper.android.data.PendingOutcome
import java.time.Instant

enum class OrderOutcome { CREATED, CANCEL_REQUESTED }

enum class OrderIssue {
    INVALID_FORM, CATALOG, NETWORK, REJECTED, FORBIDDEN, SESSION_CHANGED,
    UNKNOWN_INSTRUMENT, OBSERVATION_ONLY, CAPS_VIOLATION,

    /** The intent could not be persisted, so nothing was sent. */
    SAVE_FAILED,

    /** The offered order changed or is no longer cancellable, so nothing was sent. */
    STALE_CANCEL,

    /** The backend refused the cancel (not found, already terminal, changed concurrently). */
    CANCEL_FAILED,
}

/**
 * A persisted create whose outcome is not known. [canRetry] holds only in the exact scope it was reviewed in and with a
 * verified payload. [alreadySubmitted] means the backend reported the key as used: the order exists, so it is never
 * retried, only acknowledged. [body] is null when the record could not be read. [busy] means some activity is sending
 * or claiming it right now, so it offers no action. [knownOutcome] is a server outcome whose local record could not
 * be settled: the slot stays gated until "Clear local record" succeeds.
 */
data class UnresolvedCreate(
    val body: CreateOrderPayload?,
    val walletLabel: String,
    val submittedAt: Instant?,
    val canRetry: Boolean,
    val alreadySubmitted: Boolean = false,
    val busy: Boolean = false,
    val knownOutcome: PendingOutcome? = null,
)

enum class CreateResult { CREATED, ALREADY_SUBMITTED, REJECTED, UNKNOWN }

/**
 * Maps a create attempt to its result. Only a 2xx creates; a 409 (bare, or `idempotency_key_reused`) means the key was
 * already used. On a [retry] any other failure stays unknown, because an earlier attempt may have been accepted (the
 * backend checks caps before the insert). On a first attempt only a definite refusal is a rejection; anything that may
 * follow the send (timeouts, 5xx, I/O, parsing, session loss including a 401 on the POST) is unknown.
 */
internal fun classifyCreate(error: Exception?, retry: Boolean): CreateResult = when {
    error == null -> CreateResult.CREATED
    error is OrderRejectedException && error.statusCode == 409 &&
        (error.errorCode == null || error.errorCode == "idempotency_key_reused") -> CreateResult.ALREADY_SUBMITTED
    retry || (error is OrderRejectedException && error.statusCode == 401) -> CreateResult.UNKNOWN
    error is OrderRejectedException || error is IllegalArgumentException || error is OrderScopeChangedException -> CreateResult.REJECTED
    else -> CreateResult.UNKNOWN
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

/** A reviewed intent. [token] identifies this review; Confirm dispatches only with the token of the review it shows. */
data class OrderReview(val body: CreateOrderPayload, val walletLabel: String, val scope: OrderScope, val token: Long = 0)

data class OrderFlowState(
    val draft: OrderDraft? = null,
    val exchanges: List<String> = emptyList(),
    val instruments: List<InstrumentDto> = emptyList(),
    val loadingCatalog: Boolean = false,
    val review: OrderReview? = null,
    val cancel: PendingCancel? = null,
    val unknownCancels: List<UnknownCancel> = emptyList(),
    /**
     * Cancels the backend accepted whose effect no published snapshot has shown yet. Their targets stay non-cancellable,
     * whatever happens to the success notice, until a fresh snapshot of the same backend, scope and generation is
     * published, so a failed or pending reload can never let the cached row POST the same plan again.
     */
    val requestedCancels: List<OrderCancelKey> = emptyList(),
    val isSubmitting: Boolean = false,
    val outcome: OrderOutcome? = null,
    val issue: OrderIssue? = null,
    val snapshotRefreshFailed: Boolean = false,
    val isDismissed: Boolean = false,
    val unresolved: UnresolvedCreate? = null,
) {
    val canReview: Boolean get() = !loadingCatalog && !isSubmitting && review == null && unresolved == null &&
        draft?.let { form ->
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
    val confirm: (Long) -> Unit = {},
    val retry: () -> Unit = {},
    val requestCancel: (OrderCancelKey) -> Unit = {},
    val dismissCancel: () -> Unit = {},
    val confirmCancel: (Long) -> Unit = {},
    val acknowledgeCancel: (OrderCancelKey) -> Unit = {},
    val dismissCancelCleared: () -> Unit = {},
    val clearResult: () -> Unit = {},
    val checkStatus: () -> Unit = {},
    val retryCatalog: () -> Unit = {},
    val acknowledgeUnknown: () -> Unit = {},
)
