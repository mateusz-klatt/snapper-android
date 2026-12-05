package ch.snapper.android.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction

/** Taps a bottom-bar item or segment through its semantic click, as accessibility services do. */
internal fun SemanticsNodeInteractionsProvider.tapNav(tag: String) {
    onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
}

private fun SemanticsNodeInteractionsProvider.exists(tag: String): Boolean = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

/** Opens a top-level tab from the bottom bar, or from the root of "More" when the bar overflowed. */
internal fun SemanticsNodeInteractionsProvider.openTab(tab: String) {
    if (exists("nav.$tab")) return tapNav("nav.$tab")
    tapNav("nav.more")
    if (!exists("more.$tab")) tapNav("nav.more")
    onNodeWithTag("more.$tab").performClick()
}

/** Opens a Home drill-down; the AI reviews entry keeps the summary card's tag. */
internal fun SemanticsNodeInteractionsProvider.openHomeEntry(entry: String) {
    openTab("home")
    onNodeWithTag(if (entry == "ai_reviews") "home.aiReviews" else "home.entry.$entry").performScrollTo().performClick()
}
