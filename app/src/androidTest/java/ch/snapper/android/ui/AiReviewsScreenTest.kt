package ch.snapper.android.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import ch.snapper.android.data.*
import ch.snapper.android.features.aireviews.*
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AiReviewsScreenTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val row = AiPendingReviewDto("review", "delegate", "wallet", 1, "pending", "2026-10-16T12:01:00Z", "2026-10-16T12:00:00Z", "BTC-USD")
    private fun state(permissions: Set<String>) = AiReviewsState(
        identity = AiReviewIdentity(OrderScope("user", "name", null, permissions), "delegate"),
        pending = listOf(row), now = Instant.parse("2026-10-16T12:00:00Z"),
    )

    private fun AiReviewsActions.local(state: MutableState<AiReviewsState>) = copy(
        editRationale = { id, text -> state.value = state.value.withDraft(id, text) },
    )

    @Test fun approveRequiresConfirmationAndDeadlineDisablesConfirmation() {
        val state = mutableStateOf(state(setOf("read:signals", "submit:ai_review_decision")))
        var submissions = 0
        val actions = AiReviewsActions(
            prepare = { id, decision, rationale -> state.value = state.value.copy(confirmation = AiDecisionIntent(id, AiDecisionPayload(decision, rationale))) },
            confirm = { submissions++ },
        ).local(state)
        compose.setContent { AiReviewsContent(state.value, actions) }
        compose.onNodeWithTag("ai.rationale.review").performScrollTo().performTextInput("risk rationale")
        compose.onNodeWithTag("ai.approve.review").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(0, submissions)
            assertEquals("risk rationale", state.value.confirmation?.payload?.rationale)
        }
        compose.onNodeWithTag("ai.confirm").assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(now = Instant.parse(row.deadline)) }
        compose.onNodeWithTag("ai.confirm").assertIsNotEnabled()
    }

    @Test fun frozenUnknownRetryCanBeConfirmedAfterPendingRowDisappears() {
        val intent = AiDecisionIntent("review", AiDecisionPayload("approve", "original rationale"))
        val screen = state(setOf("read:signals", "submit:ai_review_decision")).copy(
            pending = emptyList(), confirmation = intent, retryable = setOf("review"),
            results = mapOf("review" to AiDecisionResult(AiDecisionOutcome.UNKNOWN)),
        )
        var confirmed = 0
        compose.setContent { AiReviewsContent(screen, AiReviewsActions(confirm = { confirmed++ })) }
        compose.onNodeWithText("original rationale").assertExists()
        compose.onNodeWithTag("ai.confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, confirmed) }
    }

    @Test fun earlyReviewConfirmationAppearsWhileLaterRowsRemainUncomposed() {
        val state = mutableStateOf(state(setOf("read:signals", "submit:ai_review_decision")).copy(
            pending = (0 until 30).map { row.copy(reviewPublicId = "review-$it") },
        ))
        val actions = AiReviewsActions(prepare = { id, decision, rationale ->
            state.value = state.value.copy(confirmation = AiDecisionIntent(id, AiDecisionPayload(decision, rationale)))
        }).local(state)
        lateinit var focus: FocusManager
        compose.setContent {
            focus = LocalFocusManager.current
            AiReviewsContent(state.value, actions)
        }
        compose.onNodeWithTag("ai.rationale.review-0").performScrollTo().performTextInput("kept while scrolled away")
        compose.runOnIdle { focus.clearFocus() }
        compose.onNodeWithTag("ai.reviews.list").performScrollToNode(hasTestTag("ai.approve.review-29"))
        compose.onNodeWithTag("ai.rationale.review-0").assertDoesNotExist()
        compose.onNodeWithTag("ai.reviews.list").performScrollToNode(hasTestTag("ai.rationale.review-0"))
        compose.onNodeWithTag("ai.rationale.review-0").assertTextContains("kept while scrolled away")
        compose.onNodeWithTag("ai.approve.review-0").performScrollTo().performClick()
        compose.onNodeWithTag("ai.approve.review-29").assertDoesNotExist()
        compose.onNodeWithTag("ai.confirm").assertIsEnabled()
        compose.runOnIdle {
            assertEquals("review-0", state.value.confirmation?.reviewId)
            assertEquals("kept while scrolled away", state.value.confirmation?.payload?.rationale)
        }
    }

    @Test fun readOnlyDelegateHasNoMutationControlsAndUnknownRetryRequiresFreshStatus() {
        val state = mutableStateOf(state(setOf("read:ai_reviews", "read:signals")))
        compose.setContent { AiReviewsContent(state.value, AiReviewsActions()) }
        compose.onNodeWithText("BTC-USD").assertExists()
        compose.onNodeWithTag("ai.approve.review").assertDoesNotExist()
        compose.onNodeWithTag("ai.reject.review").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(results = mapOf("review" to AiDecisionResult(AiDecisionOutcome.UNKNOWN))) }
        compose.onNodeWithTag("ai.retry.review").performScrollTo().assertIsNotEnabled()
    }
    @Composable
    private fun AiReviewsContent(state: AiReviewsState, actions: AiReviewsActions) {
        MaterialTheme {
            LazyColumn(Modifier.testTag("ai.reviews.list")) { aiReviewsScreen(state, actions) }
            AiReviewConfirmation(state, actions)
        }
    }

}
