package ch.snapper.android.features.aireviews

import ch.snapper.android.features.access.Surface
import ch.snapper.android.data.*
import ch.snapper.android.features.access.Capabilities
import java.math.BigDecimal
import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class AiReviewIdentity(val scope: OrderScope, val delegatePublicId: String?) {
    private val capabilities: Capabilities get() = Capabilities.of(scope, delegatePublicId)
    /** Every AI Reviews read runs under the screen's [Surface.AI_REVIEWS] gate, so a closed screen fetches nothing. */
    private val open: Boolean get() = capabilities.allows(Surface.AI_REVIEWS)
    val canAudit: Boolean get() = open && capabilities.canReadAiReviewAudit
    val canPending: Boolean get() = open && capabilities.canReadAiReviewInbox
    val canDecide: Boolean get() = open && capabilities.canDecideAiReview
}

enum class AiDecisionOutcome { ACCEPTED, PEER_RESOLVED, EXPIRED, MISSING, DENIED, REJECTED, PREPARATION, UNKNOWN }
data class AiDecisionResult(val outcome: AiDecisionOutcome, val message: String? = null, val decision: String? = null)
data class AiDecisionIntent(val reviewId: String, val payload: AiDecisionPayload)
data class AiReviewsState(
    val identity: AiReviewIdentity? = null,
    val audit: List<AiAuditReviewDto> = emptyList(), val pending: List<AiPendingReviewDto> = emptyList(),
    val auditLoading: Boolean = false, val pendingLoading: Boolean = false,
    val auditFailed: Boolean = false, val pendingFailed: Boolean = false,
    val results: Map<String, AiDecisionResult> = emptyMap(), val inFlight: Set<String> = emptySet(),
    val retryable: Set<String> = emptySet(),
    val confirmation: AiDecisionIntent? = null, val now: Instant = Instant.EPOCH,
    val segment: AiReviewsSegment = AiReviewsSegment.PENDING,
    val drafts: Map<String, String> = emptyMap(),
) {
    /** The segments this identity may see, in the iOS `Pending | Decisions` order. */
    val segments: List<AiReviewsSegment> get() = aiReviewSegments(identity)

    /** The chosen segment, or the first allowed one when permissions no longer allow the choice. */
    val activeSegment: AiReviewsSegment? get() = aiReviewActiveSegment(segment, segments)

    fun draft(reviewId: String): String = drafts[reviewId].orEmpty()

    /** Holds a rationale draft per review id, so it outlives the row's composition; an empty draft is dropped. */
    fun withDraft(reviewId: String, text: String): AiReviewsState =
        copy(drafts = if (text.isEmpty()) drafts - reviewId else drafts + (reviewId to text))

    fun canDecide(row: AiPendingReviewDto): Boolean = identity?.canDecide == true &&
        row.status in setOf("pending", "fanout_dispatched") && !aiReviewExpired(row.deadline, now) &&
        row.reviewPublicId !in inFlight && row.reviewPublicId !in results

    fun canConfirm(intent: AiDecisionIntent): Boolean {
        if (identity?.canDecide != true || intent.reviewId in inFlight) return false
        if (results[intent.reviewId]?.outcome == AiDecisionOutcome.UNKNOWN) return intent.reviewId in retryable
        return pending.find { it.reviewPublicId == intent.reviewId }?.let(::canDecide) == true
    }

}

/** The two AI Reviews feeds, in the iOS segment order. */
enum class AiReviewsSegment { PENDING, DECISIONS }

/** Pending needs the delegate inbox; Decisions needs the `read:ai_reviews` audit. Both run under the screen's D9 gate. */
fun aiReviewSegments(identity: AiReviewIdentity?): List<AiReviewsSegment> = buildList {
    if (identity?.canPending == true) add(AiReviewsSegment.PENDING)
    if (identity?.canAudit == true) add(AiReviewsSegment.DECISIONS)
}

fun aiReviewActiveSegment(selected: AiReviewsSegment, allowed: List<AiReviewsSegment>): AiReviewsSegment? =
    selected.takeIf { it in allowed } ?: allowed.firstOrNull()

/** Badge tone of an audit row. Only a recorded verdict earns a financial color; every other status stays neutral. */
enum class AiReviewBadgeTone { APPROVED, REJECTED, NEUTRAL }

fun aiReviewBadgeTone(status: String): AiReviewBadgeTone = when (status.lowercase(Locale.ROOT)) {
    "resolved_approved" -> AiReviewBadgeTone.APPROVED
    "resolved_rejected" -> AiReviewBadgeTone.REJECTED
    else -> AiReviewBadgeTone.NEUTRAL
}

/** The badge's financial direction: an approval reads as rising and a rejection as falling under the user's convention. */
fun aiReviewBadgeDirection(tone: AiReviewBadgeTone, convention: FinancialColorConvention): FinancialDirectionColor =
    financialDirectionColor(when (tone) {
        AiReviewBadgeTone.APPROVED -> BigDecimal.ONE
        AiReviewBadgeTone.REJECTED -> BigDecimal.ONE.negate()
        AiReviewBadgeTone.NEUTRAL -> null
    }, convention)

/** iOS shows public ids by their first 12 characters; the full id stays in the accessibility description. */
const val AI_REVIEW_SHORT_ID_LENGTH = 12

fun shortAiReviewId(id: String): String = id.take(AI_REVIEW_SHORT_ID_LENGTH)

fun aiReviewExpired(deadline: String, now: Instant): Boolean =
    runCatching { Instant.parse(deadline) <= now }.getOrDefault(true)

fun aiReviewVerdict(row: AiAuditReviewDto): String = when (row.status.lowercase(Locale.ROOT)) {
    "resolved_approved" -> "approve"
    "resolved_rejected" -> "reject"
    "timeout" -> "expired"
    "superseded" -> "superseded"
    "pending", "fanout_dispatched" -> "pending"
    else -> row.decision?.takeIf { it == "approve" || it == "reject" } ?: "unknown"
}

fun aiDecisionOutcome(response: AiDecisionResponse, intent: AiDecisionPayload): AiDecisionOutcome {
    if (response.errorCode == "decision_already_recorded") {
        val recorded = runCatching { response.details["decision"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        return if (response.success && recorded == intent.decision) AiDecisionOutcome.ACCEPTED else AiDecisionOutcome.UNKNOWN
    }
    if (response.success && response.errorCode == null) return AiDecisionOutcome.ACCEPTED
    return when (response.errorCode) {
        "review_already_resolved_by_peer" -> AiDecisionOutcome.PEER_RESOLVED
        "review_id_expired" -> AiDecisionOutcome.EXPIRED
        "review_not_found" -> AiDecisionOutcome.MISSING
        "not_authorized", "not_a_delegate", "not_selected_before_fanout" -> AiDecisionOutcome.DENIED
        "invalid_decision", "invalid_rationale" -> AiDecisionOutcome.REJECTED
        else -> AiDecisionOutcome.UNKNOWN
    }
}

data class AiReviewsActions(
    val refresh: () -> Unit = {},
    val prepare: (String, String, String) -> Unit = { _, _, _ -> },
    val confirm: () -> Unit = {},
    val dismiss: () -> Unit = {},
    val retry: (String) -> Unit = {},
    val select: (AiReviewsSegment) -> Unit = {},
    val editRationale: (String, String) -> Unit = { _, _ -> },
)
