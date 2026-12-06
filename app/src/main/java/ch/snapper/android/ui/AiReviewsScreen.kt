package ch.snapper.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.data.AiAuditReviewDto
import ch.snapper.android.data.AiPendingReviewDto
import ch.snapper.android.data.FinancialColorConvention
import ch.snapper.android.features.aireviews.*
import java.util.Locale

/** iOS-parity layout: a `Pending | Decisions` segmented control when both feeds are allowed, else the one allowed list. */
internal fun LazyListScope.aiReviewsScreen(state: AiReviewsState, actions: AiReviewsActions) {
    item { TextButton(onClick = actions.refresh) { Text(stringResource(R.string.refresh)) } }
    if (state.segments.size > 1) item { AiReviewsSegments(state, actions.select) }
    when (state.activeSegment) {
        AiReviewsSegment.PENDING -> {
            pendingReviews(state, actions)
            items(state.results.entries.toList(), key = { "result.${it.key}" }) { (id, result) ->
                DecisionResult(id, result, state, actions)
            }
        }
        AiReviewsSegment.DECISIONS -> auditReviews(state)
        null -> Unit
    }
}

@Composable
private fun AiReviewsSegments(state: AiReviewsState, onSelect: (AiReviewsSegment) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("ai.segments")) {
        state.segments.forEachIndexed { index, segment ->
            SegmentedButton(
                selected = state.activeSegment == segment,
                onClick = { onSelect(segment) },
                shape = SegmentedButtonDefaults.itemShape(index, state.segments.size),
                icon = {},
                label = { Text(stringResource(segmentLabel(segment)), maxLines = 1) },
                modifier = Modifier.testTag("ai.segment.${segment.name.lowercase(Locale.ROOT)}"),
            )
        }
    }
}

private fun segmentLabel(segment: AiReviewsSegment): Int = when (segment) {
    AiReviewsSegment.PENDING -> R.string.ai_reviews_pending_title
    AiReviewsSegment.DECISIONS -> R.string.ai_reviews_decisions_title
}

private fun LazyListScope.pendingReviews(state: AiReviewsState, actions: AiReviewsActions) {
    item {
        Text(stringResource(R.string.ai_reviews_pending_title), style = MaterialTheme.typography.titleLarge)
        FeedStatus(state.pendingLoading, state.pendingFailed, state.pending.isEmpty())
    }
    items(state.pending, key = { "pending.${it.reviewPublicId}" }) { row -> PendingReview(row, state, actions) }
}

private fun LazyListScope.auditReviews(state: AiReviewsState) {
    item {
        Text(stringResource(R.string.ai_reviews_decisions_title), style = MaterialTheme.typography.titleLarge)
        FeedStatus(state.auditLoading, state.auditFailed, state.audit.isEmpty())
    }
    items(state.audit, key = { "audit.${it.reviewPublicId}" }) { row -> AuditReview(row) }
}

@Composable
private fun FeedStatus(loading: Boolean, failed: Boolean, empty: Boolean) {
    if (loading) LinearProgressIndicator()
    if (failed) Text(stringResource(R.string.ai_reviews_load_failed))
    if (empty && !loading && !failed) Text(stringResource(R.string.empty))
}

/** A public id shown by its short iOS form; the full id is the accessibility description. */
@Composable
private fun ShortId(id: String, tag: String? = null) {
    Text(shortAiReviewId(id), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { contentDescription = id }.then(tag?.let { Modifier.testTag(it) } ?: Modifier))
}

@Composable
private fun PendingReview(row: AiPendingReviewDto, state: AiReviewsState, actions: AiReviewsActions) {
    RecordCard(row.instrument ?: "—") {
        ShortId(row.reviewPublicId, "ai.id.${row.reviewPublicId}")
        Metric(R.string.status, pendingReviewStatusLabel(row.status))
        Metric(R.string.ai_reviews_deadline, row.deadline.displayTimestamp())
        if (aiReviewExpired(row.deadline, state.now)) Text(stringResource(R.string.ai_reviews_expired))
        if (state.identity?.canDecide == true) DecisionControls(row, state, actions)
    }
}

/** The rationale is the controller's per-review draft, so it survives the row scrolling away and back. */
@Composable
private fun DecisionControls(row: AiPendingReviewDto, state: AiReviewsState, actions: AiReviewsActions) {
    val rationale = state.draft(row.reviewPublicId)
    val enabled = state.canDecide(row)
    OutlinedTextField(value = rationale, onValueChange = { actions.editRationale(row.reviewPublicId, it) }, enabled = enabled,
        label = { Text(stringResource(R.string.ai_reviews_rationale)) }, modifier = Modifier.testTag("ai.rationale.${row.reviewPublicId}"))
    val validLength = rationale.codePointCount(0, rationale.length) <= 4096
    if (!validLength) Text(stringResource(R.string.ai_reviews_rationale_long, 4096))
    Row {
        listOf("approve", "reject").forEach { decision ->
            OutlinedButton(onClick = { actions.prepare(row.reviewPublicId, decision, rationale) }, enabled = enabled && validLength,
                modifier = Modifier.testTag("ai.$decision.${row.reviewPublicId}")) {
                Text(stringResource(decisionLabel(decision)))
            }
        }
    }
}

@Composable
private fun AuditReview(row: AiAuditReviewDto) {
    RecordCard(shortAiReviewId(row.instrumentPublicId), row.instrumentPublicId) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            DecisionBadge(row)
            row.resolvedAt?.let { resolved ->
                Text(stringResource(R.string.ai_reviews_decided), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(resolved.displayTimestamp(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("ai.decided.${row.reviewPublicId}"))
            }
        }
        ShortId(row.reviewPublicId)
        row.rationale?.let { Metric(R.string.ai_reviews_rationale, it) }
        Metric(R.string.ai_reviews_deadline, row.deadline.displayTimestamp())
        ShortId(row.strategyPublicId)
        ShortId(row.respondingDelegatePublicId ?: row.selectedDelegatePublicId)
    }
}

/** A localized status capsule; color marks only a recorded verdict, every other status is told apart by its label. */
@Composable
private fun DecisionBadge(row: AiAuditReviewDto) {
    val color = aiReviewBadgeColor(aiReviewBadgeTone(row.status), LocalFinancialColorConvention.current, MaterialTheme.colorScheme.onSurfaceVariant)
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.15f), contentColor = color) {
        Text(pendingReviewStatusLabel(row.status), style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp).testTag("ai.badge.${row.reviewPublicId}"))
    }
}

/** Pure badge color: the tone's financial direction under [convention]; a neutral tone takes [neutral]. */
internal fun aiReviewBadgeColor(tone: AiReviewBadgeTone, convention: FinancialColorConvention, neutral: Color): Color =
    financialDirectionPaletteColor(aiReviewBadgeDirection(tone, convention), neutral)

@Composable
private fun DecisionResult(id: String, result: AiDecisionResult, state: AiReviewsState, actions: AiReviewsActions) {
    RecordCard(shortAiReviewId(id), id) {
        Text(stringResource(outcomeLabel(result.outcome)), modifier = Modifier.testTag("ai.result.$id"))
        if (result.outcome == AiDecisionOutcome.ACCEPTED) result.decision?.let { Text(stringResource(decisionStatusLabel(it))) }
        result.message?.takeIf { it.isNotBlank() }?.let { Text(it) }
        if (result.outcome == AiDecisionOutcome.UNKNOWN) {
            TextButton(onClick = actions.refresh) { Text(stringResource(R.string.ai_reviews_check_status)) }
            OutlinedButton(onClick = { actions.retry(id) }, enabled = id in state.retryable && id !in state.inFlight,
                modifier = Modifier.testTag("ai.retry.$id")) { Text(stringResource(R.string.ai_reviews_retry)) }
        }
    }
}

@Composable
internal fun AiReviewConfirmation(state: AiReviewsState, actions: AiReviewsActions) {
    val intent = state.confirmation ?: return
    val enabled = state.canConfirm(intent)
    AlertDialog(onDismissRequest = actions.dismiss,
        title = { Text(stringResource(R.string.ai_reviews_confirm)) },
        text = { Column {
            ShortId(intent.reviewId)
            Text(stringResource(decisionLabel(intent.payload.decision)))
            Text(intent.payload.rationale ?: "—")
            if (intent.payload.decision == "reject") Text(stringResource(R.string.ai_reviews_reject_message))
        } },
        confirmButton = { TextButton(onClick = actions.confirm, enabled = enabled, modifier = Modifier.testTag("ai.confirm")) {
            Text(stringResource(decisionLabel(intent.payload.decision)))
        } },
        dismissButton = { TextButton(onClick = actions.dismiss) { Text(stringResource(R.string.ai_reviews_cancel)) } })
}

private fun decisionLabel(decision: String): Int = when (decision) {
    "approve" -> R.string.ai_reviews_approve
    "reject" -> R.string.ai_reviews_reject
    "pending" -> R.string.ai_reviews_pending
    "expired" -> R.string.ai_reviews_expired
    "superseded" -> R.string.ai_reviews_superseded
    else -> R.string.ai_reviews_unknown
}

internal fun decisionStatusLabel(decision: String): Int = when (decision) {
    "approve" -> R.string.ai_reviews_status_approved
    "reject" -> R.string.ai_reviews_status_rejected
    else -> decisionLabel(decision)
}

private fun outcomeLabel(outcome: AiDecisionOutcome): Int = when (outcome) {
    AiDecisionOutcome.ACCEPTED -> R.string.ai_reviews_accepted
    AiDecisionOutcome.PEER_RESOLVED -> R.string.ai_reviews_peer_resolved
    AiDecisionOutcome.EXPIRED -> R.string.ai_reviews_expired_message
    AiDecisionOutcome.MISSING -> R.string.ai_reviews_missing
    AiDecisionOutcome.DENIED -> R.string.ai_reviews_denied
    AiDecisionOutcome.REJECTED -> R.string.ai_reviews_rejected
    AiDecisionOutcome.PREPARATION -> R.string.error_service
    AiDecisionOutcome.UNKNOWN -> R.string.ai_reviews_unknown
}

@Composable
private fun pendingReviewStatusLabel(raw: String): String = pendingReviewStatusLabelRes(raw)?.let { stringResource(it) } ?: raw

internal fun pendingReviewStatusLabelRes(raw: String): Int? = when (raw.lowercase(Locale.ROOT)) {
    "pending" -> R.string.ai_reviews_pending
    "fanout_dispatched" -> R.string.ai_reviews_status_fanout_dispatched
    "resolved_approved" -> R.string.ai_reviews_status_approved
    "resolved_rejected" -> R.string.ai_reviews_status_rejected
    "timeout" -> R.string.ai_reviews_status_timeout
    "superseded" -> R.string.ai_reviews_superseded
    else -> null
}
