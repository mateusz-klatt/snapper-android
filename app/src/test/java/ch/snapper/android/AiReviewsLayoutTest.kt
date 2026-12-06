package ch.snapper.android

import androidx.compose.ui.graphics.Color
import ch.snapper.android.data.*
import ch.snapper.android.ui.FinancialGreen
import ch.snapper.android.ui.LossRed
import ch.snapper.android.ui.aiReviewBadgeColor
import ch.snapper.android.features.aireviews.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiReviewsLayoutTest {
    private fun identity(vararg permissions: String, delegate: String? = "delegate") =
        AiReviewIdentity(OrderScope("user", "name", null, permissions.toSet()), delegate)

    private fun auditRow(status: String, decision: String?) = AiAuditReviewDto("review", "strategy", "user", "desk", "wallet",
        "instrument", "delegate", null, status, decision, null, null, 1, "2026-10-16T11:58:00Z", null, "2026-10-16T12:05:00Z")

    @Test fun segmentsFollowTheD9GateInIosOrder() {
        val pending = AiReviewsSegment.PENDING
        val decisions = AiReviewsSegment.DECISIONS
        assertEquals(listOf(pending, decisions), aiReviewSegments(identity("read:ai_reviews", "read:signals")))
        assertEquals(listOf(pending, decisions), aiReviewSegments(identity("read:ai_reviews", "read:signals", "submit:ai_review_decision")))
        assertEquals(listOf(pending), aiReviewSegments(identity("read:signals", "submit:ai_review_decision")))
        assertEquals(listOf(decisions), aiReviewSegments(identity("read:ai_reviews")))
        assertEquals(listOf(decisions), aiReviewSegments(identity("read:ai_reviews", "read:signals", delegate = null)))
        assertEquals(listOf(decisions), aiReviewSegments(identity("read:ai_reviews", "read:signals", delegate = " ")))
        assertEquals(emptyList<AiReviewsSegment>(), aiReviewSegments(identity("read:signals")))
        assertEquals(emptyList<AiReviewsSegment>(), aiReviewSegments(null))
    }

    @Test fun selectedSegmentFallsBackToAnAllowedOne() {
        val both = listOf(AiReviewsSegment.PENDING, AiReviewsSegment.DECISIONS)
        assertEquals(AiReviewsSegment.DECISIONS, aiReviewActiveSegment(AiReviewsSegment.DECISIONS, both))
        assertEquals(AiReviewsSegment.DECISIONS, aiReviewActiveSegment(AiReviewsSegment.PENDING, listOf(AiReviewsSegment.DECISIONS)))
        assertEquals(AiReviewsSegment.PENDING, aiReviewActiveSegment(AiReviewsSegment.DECISIONS, listOf(AiReviewsSegment.PENDING)))
        assertNull(aiReviewActiveSegment(AiReviewsSegment.PENDING, emptyList()))
        val chosen = AiReviewsState(identity = identity("read:ai_reviews", "read:signals"), segment = AiReviewsSegment.DECISIONS)
        assertEquals(AiReviewsSegment.DECISIONS, chosen.activeSegment)
        val revoked = chosen.copy(identity = identity("read:signals", "submit:ai_review_decision"))
        assertEquals(AiReviewsSegment.PENDING, revoked.activeSegment)
        assertEquals(AiReviewsSegment.DECISIONS, revoked.copy(identity = chosen.identity).activeSegment)
    }

    @Test fun draftsAreKeyedPerReviewAndEmptyTextDropsTheDraft() {
        val state = AiReviewsState().withDraft("a", "first").withDraft("b", "second").withDraft("a", "edited")
        assertEquals(mapOf("a" to "edited", "b" to "second"), state.drafts)
        assertEquals("", state.draft("missing"))
        assertEquals(mapOf("b" to "second"), state.withDraft("a", "").drafts)
    }

    @Test fun badgeColorFollowsTheFinancialConventionAndNeverInfersAnApproval() {
        val neutral = Color(0xFF777777)
        fun color(status: String, convention: FinancialColorConvention) = aiReviewBadgeColor(aiReviewBadgeTone(status), convention, neutral)
        assertEquals(FinancialGreen, color("resolved_approved", FinancialColorConvention.RISING_GREEN))
        assertEquals(LossRed, color("resolved_rejected", FinancialColorConvention.RISING_GREEN))
        assertEquals(LossRed, color("resolved_approved", FinancialColorConvention.RISING_RED))
        assertEquals(FinancialGreen, color("resolved_rejected", FinancialColorConvention.RISING_RED))
        assertEquals(FinancialDirectionColor.GREEN, aiReviewBadgeDirection(AiReviewBadgeTone.APPROVED, FinancialColorConvention.RISING_GREEN))
        assertEquals(FinancialDirectionColor.RED, aiReviewBadgeDirection(AiReviewBadgeTone.REJECTED, FinancialColorConvention.RISING_GREEN))
        for (convention in FinancialColorConvention.entries) {
            listOf("pending", "fanout_dispatched", "timeout", "superseded", "future-state").forEach { status ->
                assertEquals("$status under $convention", neutral, color(status, convention))
            }
            assertEquals(FinancialDirectionColor.NEUTRAL, aiReviewBadgeDirection(AiReviewBadgeTone.NEUTRAL, convention))
        }
        val unknownApproved = auditRow("future-state", decision = "approve")
        assertEquals("approve", aiReviewVerdict(unknownApproved))
        assertEquals(neutral, color(unknownApproved.status, FinancialColorConvention.RISING_GREEN))
        assertEquals(neutral, color(unknownApproved.status, FinancialColorConvention.RISING_RED))
    }

    @Test fun badgeColorsOnlyRecordedVerdictsAndIdsUseTheIosShortForm() {
        assertEquals(AiReviewBadgeTone.APPROVED, aiReviewBadgeTone("RESOLVED_APPROVED"))
        assertEquals(AiReviewBadgeTone.REJECTED, aiReviewBadgeTone("resolved_rejected"))
        listOf("pending", "fanout_dispatched", "timeout", "superseded", "future-state").forEach {
            assertEquals(AiReviewBadgeTone.NEUTRAL, aiReviewBadgeTone(it))
        }
        assertEquals("0f4c1d2e-9a7", shortAiReviewId("0f4c1d2e-9a7b-4c3d-8e2f-112233445566"))
        assertEquals("short", shortAiReviewId("short"))
        assertEquals(12, AI_REVIEW_SHORT_ID_LENGTH)
    }
}
