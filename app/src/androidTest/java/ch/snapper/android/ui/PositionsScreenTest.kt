package ch.snapper.android.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.positionactions.PositionActionDraft
import ch.snapper.android.features.positionactions.PositionActionIssue
import ch.snapper.android.features.positionactions.PositionActionKind
import ch.snapper.android.features.positionactions.PositionActionState
import ch.snapper.android.positionActionTarget
import java.math.BigDecimal
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PositionsScreenTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()
    private val trader = listOf("read:positions", "read:market_data", "create:orders")
    private val wallet = WalletDto("w", "Paper", isPaper = true)
    private val position = PositionDto("p", "BTC-USD", "kraken", BigDecimal("-2"), BigDecimal.ZERO, averagePrice = BigDecimal("100"),
        unrealizedPnl = BigDecimal("-12.5"), markPrice = BigDecimal("106.25"), walletPublicId = "w", instrumentPublicId = "i",
        mode = "paper", positionCyclePublicId = "cycle", markStale = true, priceDecimals = 2)
    private val state = mutableStateOf(AppUiState())
    private val opened = mutableListOf<PositionActionKind>()
    private val handed = mutableListOf<PositionDto>()
    private var refreshes = 0

    private fun text(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)
    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let {
        Rect(it.positionInRoot.x, it.positionInRoot.y, it.positionInRoot.x + it.size.width, it.positionInRoot.y + it.size.height)
    }
    private fun tap(tag: String) = compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

    private fun show(permissions: List<String> = trader, positions: List<PositionDto> = listOf(position), isLoading: Boolean = false, error: UiError? = null) {
        val user = UserDto("trader", "viewer", "u", activeWalletPublicId = "w", effectivePermissions = permissions)
        state.value = AppUiState(user = user, isRestoring = false, isLoading = isLoading, error = error,
            snapshot = DashboardSnapshot(user, listOf(wallet), positions, emptyList(), emptyList()))
        val actions = AppActions({ _, _ -> }, { refreshes++ }, {}, {}, {}, {}, {}, { _, _, _ -> }).copy(openPositionAction = { row, kind ->
            opened += kind
            handed += row
            state.value = state.value.copy(positionActions = PositionActionState(target = positionActionTarget(row), wallet = wallet,
                draft = PositionActionDraft(kind)))
        })
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions) } }
        compose.openTab("positions")
    }

    @Test fun rowShowsTheIosFieldsInTheIosLayout() {
        show()
        val row = "positions.row.p"
        compose.onNodeWithTag(row).performScrollTo()
        compose.onNodeWithTag("$row.instrument", useUnmergedTree = true).assertTextEquals("BTC-USD")
        compose.onNodeWithTag("$row.direction", useUnmergedTree = true).assertTextEquals(text(R.string.positions_direction_short) + " · -2")
        compose.onNodeWithTag("$row.pnl", useUnmergedTree = true).assertTextEquals(positionUsd(BigDecimal("-12.5"), Locale.ROOT))
        compose.onNodeWithTag("$row.avg", useUnmergedTree = true).assertTextEquals(text(R.string.positions_row_avgprice, "100"))
        compose.onNodeWithTag("position.p.mark-staleness", useUnmergedTree = true).assertTextEquals(text(R.string.positions_mark_stale))
        val instrument = bounds("$row.instrument")
        val direction = bounds("$row.direction")
        val pnl = bounds("$row.pnl")
        val avg = bounds("$row.avg")
        val mark = bounds("$row.mark")
        assertTrue(direction.top >= instrument.bottom)
        assertTrue(pnl.left >= instrument.right && pnl.left >= direction.right)
        assertTrue(avg.top >= pnl.bottom && mark.top >= avg.bottom)
        compose.onNodeWithText(text(R.string.snapshot_limit)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.positions_accessibility_label_closebutton)).assertDoesNotExist()
    }

    @Test fun tapOpensTheSheetWithTheGatedActionsInIosOrder() {
        show()
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("positions.sheet.title").assertTextEquals(text(R.string.positions_row_actions_instrumentexchange, "BTC-USD", "kraken"))
        compose.onNodeWithTag("positions.sheet.message").assertTextEquals(text(R.string.positions_direction_short) + " -2 @ 100")
        val order = listOf("close", "reduce", "bracket", "trailing", "cancel").map { bounds("positions.sheet.$it").top }
        assertEquals(order.sorted(), order)
        assertTrue(order.zipWithNext().all { (a, b) -> a < b })
        tap("positions.sheet.cancel")
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test fun choosingAnActionOpensTheExistingReviewDialog() {
        show()
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        tap("positions.sheet.reduce")
        compose.runOnIdle { assertEquals(listOf(PositionActionKind.REDUCE), opened) }
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.onNodeWithTag("position.confirm").assertExists()
        compose.onNodeWithText(text(R.string.positions_reduce_sizelabel)).assertExists()
    }

    @Test fun aNewCycleUnderTheSameIdClosesTheSheetAndAReTapTargetsTheNewCycle() {
        show()
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("positions.sheet.close").assertExists()
        compose.runOnIdle { state.value = state.value.copy(snapshot = state.value.snapshot?.copy(positions = listOf(position.copy(positionCyclePublicId = "cycle-2")))) }
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.onNodeWithTag("position.confirm").assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
        compose.runOnIdle { state.value = state.value.copy(snapshot = state.value.snapshot?.copy(positions = listOf(position))) }
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(snapshot = state.value.snapshot?.copy(positions = listOf(position.copy(positionCyclePublicId = "cycle-2")))) }
        compose.onNodeWithTag("positions.row.p").performSemanticsAction(SemanticsActions.OnClick)
        tap("positions.sheet.close")
        compose.runOnIdle { assertEquals(listOf("cycle-2"), handed.map { it.positionCyclePublicId }) }
    }

    @Test fun liveValueUpdatesKeepTheSheetOpen() {
        show()
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { state.value = state.value.copy(snapshot = state.value.snapshot?.copy(positions = listOf(position.copy(unrealizedPnl = BigDecimal("3"))))) }
        compose.onNodeWithTag("positions.sheet.close").assertExists()
    }

    @Test fun aWalletSwitchWhileTheSheetIsOpenClosesIt() {
        show()
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("positions.sheet.reduce").assertExists()
        compose.runOnIdle {
            val switched = state.value.user?.copy(activeWalletPublicId = "w2")
            state.value = state.value.copy(user = switched, snapshot = state.value.snapshot?.copy(wallets = listOf(wallet, WalletDto("w2", "Other", isPaper = true))))
        }
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = state.value.user?.copy(activeWalletPublicId = "w")) }
        compose.onNodeWithTag("positions.sheet").assertDoesNotExist()
        compose.runOnIdle { assertTrue(opened.isEmpty()) }
    }

    @Test fun aStaleHandoffShowsTheFeedback() {
        show()
        compose.runOnIdle { state.value = state.value.copy(positionActions = PositionActionState(dismissed = true, issue = PositionActionIssue.STALE)) }
        compose.onNodeWithTag("position.stale").assertTextEquals(text(R.string.error_unknown))
    }

    @Test fun withoutTradePermissionTheRowHasNoTapTarget() {
        show(permissions = trader - "create:orders")
        compose.onNodeWithTag("positions.row.p").performScrollTo().assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.runOnIdle { state.value = state.value.copy(user = state.value.user?.copy(effectivePermissions = trader - "read:market_data")) }
        compose.onNodeWithTag("positions.row.p").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        compose.runOnIdle { state.value = state.value.copy(user = state.value.user?.copy(effectivePermissions = trader)) }
        compose.onNodeWithTag("positions.row.p").assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
    }

    @Test fun planActionsNeedACycleAndActionsWaitForASubmission() {
        show(positions = listOf(position.copy(positionCyclePublicId = null)))
        compose.onNodeWithTag("positions.row.p").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("positions.sheet.close").assertExists()
        compose.onNodeWithTag("positions.sheet.reduce").assertExists()
        compose.onNodeWithTag("positions.sheet.bracket").assertDoesNotExist()
        compose.onNodeWithTag("positions.sheet.trailing").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(positionActions = PositionActionState(submitting = true, dismissed = true)) }
        compose.onNodeWithTag("positions.sheet.close").assertIsNotEnabled()
        compose.onNodeWithTag("positions.sheet.reduce").assertIsNotEnabled()
    }

    @Test fun emptyLoadingAndErrorStatesMatchIos() {
        show(positions = emptyList())
        compose.onNodeWithText(text(R.string.positions_empty_title)).assertExists()
        compose.onNodeWithText(text(R.string.positions_empty_message)).assertExists()
        compose.runOnIdle { state.value = state.value.copy(isLoading = true) }
        compose.onNodeWithTag("positions.loading").assertExists()
        compose.onNodeWithText(text(R.string.positions_loading)).assertExists()
        compose.onNodeWithTag("positions.empty").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(isLoading = false, error = UiError.NETWORK) }
        compose.onNodeWithText(text(R.string.positions_error_loadfailed_title)).assertExists()
        compose.onNodeWithText(text(R.string.error_network)).assertExists()
        compose.onNodeWithTag("dashboard.refresh").assertDoesNotExist()
        tap("error.action")
        compose.runOnIdle { assertEquals(1, refreshes) }
    }

    @Test fun rowsStayAfterAFailedRefresh() {
        show(error = UiError.NETWORK)
        compose.onNodeWithTag("positions.row.p").performScrollTo()
        compose.onNodeWithTag("positions.error").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.error_network)).assertExists()
    }
}
