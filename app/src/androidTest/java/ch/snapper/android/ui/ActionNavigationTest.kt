package ch.snapper.android.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.positionactions.PositionActionKind
import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ActionNavigationTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()

    private fun actions() = AppActions({ _, _ -> }, {}, {}, {}, {}, {}, {}, { _, _, _ -> })

    @Test fun administrativeRoleDoesNotExposeUnauthorizedCommands() {
        val user = UserDto("admin", "admin", "u", effectivePermissions = listOf("read:positions"))
        compose.setContent { SnapperTheme { SnapperApp(AppUiState(user = user, isRestoring = false), actions()) } }
        compose.onNodeWithTag("home.entry.processes").assertDoesNotExist()
        compose.onNodeWithTag("home.entry.ai_reviews").assertDoesNotExist()
    }

    @Test fun deciderDelegateCanOpenPendingReviewsWithoutAuditPermission() {
        val user = UserDto("delegate", "delegate", "u", effectivePermissions = listOf("read:signals", "submit:ai_review_decision"), delegatePublicId = "d")
        var reads = 0
        compose.setContent { SnapperTheme {
            SnapperApp(AppUiState(user = user, isRestoring = false), actions().copy(loadAiReviews = { reads++ }))
        } }
        compose.openHomeEntry("ai_reviews")
        compose.runOnIdle { assertEquals(1, reads) }
    }

    @Test fun reductionWithoutCycleIsAvailableOnlyInMatchingWalletMode() {
        val user = UserDto("trader", "viewer", "u", activeWalletPublicId = "w", effectivePermissions = listOf("read:positions", "read:market_data", "create:orders"))
        val wallet = WalletDto("w", "Paper", isPaper = true)
        val position = PositionDto("p", "BTC-USD", "kraken", BigDecimal("2"), BigDecimal.ZERO,
            walletPublicId = "w", instrumentPublicId = "i", mode = "paper", markStale = true)
        val state = mutableStateOf(AppUiState(user = user, isRestoring = false,
            snapshot = DashboardSnapshot(user, listOf(wallet), listOf(position), emptyList(), emptyList())))
        val selected = mutableListOf<PositionActionKind>()
        var staleMarkLabel = ""
        compose.setContent {
            staleMarkLabel = stringResource(R.string.positions_mark_stale)
            SnapperTheme { SnapperApp(state.value, actions().copy(openPositionAction = { _, kind -> selected += kind })) }
        }
        compose.openTab("positions")
        compose.onNodeWithTag("positions.row.p").performScrollTo()
        compose.onNodeWithTag("position.p.mark-staleness", useUnmergedTree = true).assertTextEquals(staleMarkLabel)
        compose.onNodeWithTag("positions.row.p").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("positions.sheet.reduce").assertExists()
        compose.onNodeWithTag("positions.sheet.bracket").assertDoesNotExist()
        compose.onNodeWithTag("positions.sheet.trailing").assertDoesNotExist()
        compose.onNodeWithTag("positions.sheet.close").performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(listOf(PositionActionKind.CLOSE), selected) }
        compose.runOnIdle { state.value = state.value.copy(snapshot = state.value.snapshot?.copy(wallets = listOf(wallet.copy(isPaper = false)))) }
        compose.onNodeWithTag("positions.row.p").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }
}
