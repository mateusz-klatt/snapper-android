package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.R
import ch.snapper.android.data.*
import ch.snapper.android.features.aireviews.*
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AiReviewsAuditOutcomeTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val now = Instant.parse("2026-10-16T12:00:00Z")
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun identity(vararg permissions: String) = AiReviewIdentity(OrderScope("user", "reader", "wallet", permissions.toSet()), "delegate")
    private fun pending(id: String) = AiPendingReviewDto(id, "delegate", "wallet", 1, "pending",
        "2026-10-16T12:05:00Z", "2026-10-16T11:59:00Z", "instrument-$id")
    private fun deciding(vararg ids: String) = AiReviewsState(
        identity = identity("read:signals", "submit:ai_review_decision"), pending = ids.map(::pending), now = now)
    private fun audit(id: String = "audit-review") = AiAuditReviewDto(id, "strategy-visible", "user", "desk", "wallet",
        "instrument-audit", "selected-delegate", "responding-delegate", "resolved_rejected", "reject", "risk limit exceeded",
        "delegate", 1, "2026-10-16T11:58:00Z", "2026-10-16T11:59:00Z", "2026-10-16T12:05:00Z")
    private fun scroll(tag: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("ai.test.list").performScrollToNode(hasTestTag(tag))
        return compose.onNodeWithTag(tag)
    }
    /** A public id renders in its 12-character iOS form, with the full id as the accessibility description. */
    private fun scrollId(full: String) {
        compose.onNodeWithTag("ai.test.list").performScrollToNode(hasContentDescription(full))
        compose.onNodeWithContentDescription(full).assertIsDisplayed().assertTextEquals(full.take(12))
    }
    private fun AiReviewsActions.local(state: MutableState<AiReviewsState>) = copy(
        select = { state.value = state.value.copy(segment = it) },
        editRationale = { id, text -> state.value = state.value.withDraft(id, text) },
    )
    private fun scrollText(value: String) {
        compose.onNodeWithTag("ai.test.list").performScrollToNode(hasText(value))
        compose.onNodeWithText(value).assertIsDisplayed()
    }

    @Test fun auditOnlyReaderSeesRationaleRespondingDelegateAndNoDecisionControlsThenRevocationHidesAudit() {
        val approved = audit("approved-review").copy(status = "resolved_approved", decision = "approve", rationale = "within limits", instrumentPublicId = "instrument-approved",
            strategyPublicId = "strategy-approved", respondingDelegatePublicId = "responding-approved")
        val state = mutableStateOf(AiReviewsState(identity = identity("read:ai_reviews"), audit = listOf(audit(), approved)))
        var prepared = 0
        compose.setContent { Content(state.value, AiReviewsActions(prepare = { _, _, _ -> prepared++ })) }
        compose.onNodeWithTag("ai.segments").assertDoesNotExist()
        compose.onNodeWithTag("ai.badge.audit-review").assertTextEquals(text(R.string.ai_reviews_status_rejected))
        compose.onNodeWithTag("ai.decided.audit-review")
            .assertTextEquals(DisplayDates.format("2026-10-16T11:59:00Z", Locale.ROOT, ZoneId.systemDefault()))
        scrollText("risk limit exceeded")
        scrollId("instrument-audit")
        scrollId("audit-review")
        scrollId("responding-delegate")
        scrollId("strategy-visible")
        scroll("ai.badge.approved-review").assertTextEquals(text(R.string.ai_reviews_status_approved))
        compose.onNodeWithTag("ai.approve.audit-review").assertDoesNotExist()
        compose.onNodeWithTag("ai.reject.audit-review").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(identity = identity()) }
        compose.onNodeWithContentDescription("instrument-audit").assertDoesNotExist()
        compose.onNodeWithContentDescription("responding-delegate").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, prepared) }
    }

    @Test fun failedPendingRefreshRetainsAuditAndReadOnlyRefreshCannotSubmit() {
        val row = audit().copy(respondingDelegatePublicId = null, rationale = null, resolvedAt = null,
            status = "timeout", decision = null)
        val state = mutableStateOf(AiReviewsState(identity = identity("read:ai_reviews", "read:signals"), audit = listOf(row),
            pendingFailed = true, auditFailed = true))
        var refreshes = 0
        compose.setContent { Content(state.value, AiReviewsActions(refresh = { refreshes++ }).local(state)) }
        compose.onNodeWithTag("ai.segment.pending").assertIsSelected()
        compose.onNodeWithText(text(R.string.ai_reviews_load_failed)).assertIsDisplayed()
        compose.onNodeWithContentDescription("selected-delegate").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.refresh)).performClick()
        compose.onNodeWithTag("ai.segment.decisions").performClick().assertIsSelected()
        compose.onNodeWithTag("ai.segment.pending").assertIsNotSelected()
        scrollId("selected-delegate")
        scrollText(text(R.string.ai_reviews_status_timeout))
        compose.onNodeWithTag("ai.badge.audit-review").assertTextEquals(text(R.string.ai_reviews_status_timeout))
        compose.onNodeWithTag("ai.decided.audit-review").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(identity = identity("read:signals", "submit:ai_review_decision")) }
        compose.onNodeWithTag("ai.segments").assertDoesNotExist()
        compose.onNodeWithContentDescription("selected-delegate").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.ai_reviews_load_failed)).assertIsDisplayed()
        compose.onNodeWithTag("ai.confirm").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun auditPreservesDispatchTimeoutAndUnknownStatusWithoutInferringApproval() {
        val state = mutableStateOf(AiReviewsState(identity = identity("read:ai_reviews"),
            audit = listOf(audit().copy(status = "pending", decision = null))))
        compose.setContent { Content(state.value, AiReviewsActions()) }
        scrollText(text(R.string.ai_reviews_pending))
        compose.runOnIdle { state.value = state.value.copy(audit = listOf(audit().copy(status = "fanout_dispatched", decision = null))) }
        scrollText(text(R.string.ai_reviews_status_fanout_dispatched))
        compose.onNodeWithText(text(R.string.ai_reviews_pending)).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(audit = listOf(audit().copy(status = "timeout", decision = null))) }
        scrollText(text(R.string.ai_reviews_status_timeout))
        compose.onNodeWithText(text(R.string.ai_reviews_expired)).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(audit = listOf(audit().copy(status = "future-review-state", decision = "approve"))) }
        scrollText("future-review-state")
        compose.onNodeWithText(text(R.string.ai_reviews_status_approved)).assertDoesNotExist()
    }

    @Test fun acceptedDecisionRemainsVisibleWhenRefreshFailsAndCannotBeSubmittedAgain() {
        val state = mutableStateOf(deciding("accepted").copy(results = mapOf(
            "accepted" to AiDecisionResult(AiDecisionOutcome.ACCEPTED, decision = "approve"))))
        var refreshes = 0
        val actions = AiReviewsActions(refresh = {
            refreshes++
            state.value = state.value.copy(pendingFailed = true, auditFailed = true)
        })
        compose.setContent { Content(state.value, actions) }
        scroll("ai.approve.accepted").assertIsNotEnabled()
        scroll("ai.result.accepted").assertTextEquals(text(R.string.ai_reviews_accepted))
        compose.onNodeWithTag("ai.test.list").performScrollToIndex(0)
        compose.onNodeWithText(text(R.string.refresh)).performClick()
        scroll("ai.result.accepted").assertTextEquals(text(R.string.ai_reviews_accepted))
        compose.onNodeWithTag("ai.retry.accepted").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun terminalPeerExpiryAndMissingOutcomesExplainWhyOldPendingRowsCannotBeDecided() {
        val outcomes = linkedMapOf("peer" to AiDecisionOutcome.PEER_RESOLVED,
            "expired" to AiDecisionOutcome.EXPIRED, "missing" to AiDecisionOutcome.MISSING)
        val state = deciding(*outcomes.keys.toTypedArray()).copy(results = outcomes.mapValues { AiDecisionResult(it.value) })
        var submitted = 0
        compose.setContent { Content(state, AiReviewsActions(prepare = { _, _, _ -> submitted++ }, retry = { submitted++ })) }
        outcomes.keys.forEach { id ->
            scroll("ai.approve.$id").assertIsNotEnabled()
            scroll("ai.reject.$id").assertIsNotEnabled()
        }
        val messages = mapOf("peer" to R.string.ai_reviews_peer_resolved, "expired" to R.string.ai_reviews_expired_message,
            "missing" to R.string.ai_reviews_missing)
        messages.forEach { (id, message) ->
            scroll("ai.result.$id").assertTextEquals(text(message))
            compose.onNodeWithTag("ai.retry.$id").assertDoesNotExist()
        }
        compose.runOnIdle { assertEquals(0, submitted) }
    }

    @Test fun knownDenialRejectionAndPreparationRequireFreshStateBeforeCorrectedDecision() {
        val outcomes = linkedMapOf("denied" to AiDecisionOutcome.DENIED, "rejected" to AiDecisionOutcome.REJECTED,
            "preparation" to AiDecisionOutcome.PREPARATION)
        val state = mutableStateOf(deciding(*outcomes.keys.toTypedArray()).copy(results = outcomes.mapValues { AiDecisionResult(it.value) }))
        var prepared: AiDecisionIntent? = null
        var confirmed = 0
        var refreshes = 0
        val actions = AiReviewsActions(refresh = {
            refreshes++
            state.value = state.value.copy(results = emptyMap())
        }, prepare = { id, decision, rationale ->
            prepared = AiDecisionIntent(id, AiDecisionPayload(decision, rationale))
            state.value = state.value.copy(confirmation = prepared)
        }, confirm = { confirmed++ }).local(state)
        compose.setContent { Content(state.value, actions) }
        outcomes.keys.forEach { id -> scroll("ai.reject.$id").assertIsNotEnabled() }
        val messages = mapOf("denied" to R.string.ai_reviews_denied, "rejected" to R.string.ai_reviews_rejected,
            "preparation" to R.string.error_service)
        messages.forEach { (id, message) ->
            scroll("ai.result.$id").assertTextEquals(text(message))
            compose.onNodeWithTag("ai.retry.$id").assertDoesNotExist()
        }
        compose.onNodeWithTag("ai.test.list").performScrollToIndex(0)
        compose.onNodeWithText(text(R.string.refresh)).performClick()
        scroll("ai.rationale.rejected").performTextInput("corrected rationale")
        scroll("ai.reject.rejected").performClick()
        compose.onNodeWithTag("ai.confirm").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(AiDecisionIntent("rejected", AiDecisionPayload("reject", "corrected rationale")), prepared)
            assertEquals(1, confirmed)
            assertEquals(1, refreshes)
        }
    }

    @Test fun unknownRetryWaitsForStatusAndExplicitConfirmationKeepsFrozenIntent() {
        val frozen = AiDecisionIntent("uncertain", AiDecisionPayload("reject", "original risk rationale"))
        val state = mutableStateOf(deciding().copy(results = mapOf("uncertain" to AiDecisionResult(AiDecisionOutcome.UNKNOWN))))
        var checks = 0
        var retries = 0
        var sends = 0
        val actions = AiReviewsActions(refresh = {
            checks++
            state.value = state.value.copy(retryable = setOf("uncertain"))
        }, retry = { id ->
            assertEquals(frozen.reviewId, id)
            retries++
            state.value = state.value.copy(confirmation = frozen)
        }, confirm = {
            sends++
            state.value = state.value.copy(inFlight = setOf("uncertain"))
        })
        compose.setContent { Content(state.value, actions) }
        scroll("ai.retry.uncertain").assertIsNotEnabled()
        scrollText(text(R.string.ai_reviews_check_status))
        compose.onNodeWithText(text(R.string.ai_reviews_check_status)).performClick()
        scroll("ai.retry.uncertain").assertIsEnabled().performClick()
        compose.onNodeWithText("original risk rationale").assertExists()
        compose.runOnIdle { assertEquals(0, sends) }
        compose.onNodeWithTag("ai.confirm").performClick().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, checks); assertEquals(1, retries); assertEquals(1, sends) }
    }

    @Composable
    private fun Content(state: AiReviewsState, actions: AiReviewsActions) {
        MaterialTheme {
            LazyColumn(Modifier.testTag("ai.test.list")) { aiReviewsScreen(state, actions) }
            AiReviewConfirmation(state, actions)
        }
    }
}
