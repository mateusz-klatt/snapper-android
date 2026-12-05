package ch.snapper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.OrderScope
import ch.snapper.android.data.PositionDto
import ch.snapper.android.features.positionactions.PositionActionForm
import ch.snapper.android.features.positionactions.PositionActionKind
import ch.snapper.android.features.records.RecordFilters
import ch.snapper.android.positionActionTarget
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/**
 * iOS `PositionsView` "Current" segment: a centred spinner while the first load runs, "Couldn't load positions" with Retry
 * when a load failed with nothing to show, the empty view, or one compact row per position of the selected wallet. Rows
 * already shown stay after a failed refresh. A Refresh button stands in for the iOS pull-to-refresh.
 */
internal fun LazyListScope.positionsScreen(state: AppUiState, actions: AppActions) {
    val selectedWallet = state.user?.activeWalletPublicId
    val records = state.snapshot?.positions.orEmpty().filter { RecordFilters.walletMatches(it.walletPublicId, selectedWallet) }
    val error = state.error
    when {
        records.isEmpty() && state.isLoading -> item(key = "positions.loading") { PositionsLoading() }
        records.isEmpty() && error != null -> item(key = "positions.error") {
            Unavailable("positions.error", R.drawable.ic_warning, R.string.positions_error_loadfailed_title, stringResource(errorMessageRes(error))) {
                Button(onClick = actions.refresh, modifier = Modifier.testTag("error.action")) { Text(stringResource(R.string.retry)) }
            }
        }
        records.isEmpty() -> item(key = "positions.empty") {
            Unavailable("positions.empty", R.drawable.ic_nav_positions, R.string.positions_empty_title, stringResource(R.string.positions_empty_message))
        }
        else -> {
            if (state.isLoading || error != null) item(key = "positions.status") {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { ErrorCard(it, actions.refresh) }
                }
            }
        }
    }
    item(key = "positions.feedback") { PositionActionFeedback(state.positionActions, actions.positionActions, actions.refresh) }
    items(records, key = { it.publicId }) { position ->
        val kinds = positionRowActions(position, state)
        PositionRow(position, kinds, !state.positionActions.submitting) { kind -> actions.openPositionAction(position, kind) }
    }
    if (records.isNotEmpty() || (!state.isLoading && error == null)) item(key = "positions.refresh") {
        OutlinedButton(onClick = actions.refresh, enabled = !state.isLoading, modifier = Modifier.testTag("dashboard.refresh")) {
            Text(stringResource(R.string.refresh))
        }
    }
}

/**
 * The position actions offered for [position], in the iOS action-sheet order: Close, Reduce, Attach SL / TP and Attach
 * trailing stop. Each stays gated as before: market-data access, a position in the selected wallet's mode, and
 * [PositionActionForm.eligible] for the signed-in scope. An empty list leaves the row without a tap target.
 */
internal fun positionRowActions(position: PositionDto, state: AppUiState): List<PositionActionKind> {
    val user = state.user ?: return emptyList()
    if (!user.hasPermission("read:market_data")) return emptyList()
    val wallet = state.snapshot?.wallets?.firstOrNull { it.publicId == user.activeWalletPublicId } ?: return emptyList()
    if (position.mode != if (wallet.isPaper) "paper" else "live") return emptyList()
    val scope = OrderScope.from(user)
    val target = positionActionTarget(position)
    return PositionActionKind.entries.filter { PositionActionForm.eligible(scope, wallet, target, it) }
}

/** iOS `PositionCard.direction(for:)`. */
internal fun positionDirectionRes(quantity: BigDecimal): Int = when (quantity.signum()) {
    1 -> R.string.positions_direction_long
    -1 -> R.string.positions_direction_short
    else -> R.string.positions_direction_flat
}

/** iOS `formattedCurrency(code: "USD", fractionDigits: 2)`, without rounding away any reported digit. */
internal fun positionUsd(value: BigDecimal?, locale: Locale): String {
    val number = value?.stripTrailingZeros() ?: return "—"
    return runCatching {
        NumberFormat.getCurrencyInstance(locale).apply {
            currency = Currency.getInstance("USD")
            minimumFractionDigits = 2
            maximumFractionDigits = number.scale().coerceAtLeast(2)
            roundingMode = RoundingMode.UNNECESSARY
        }.format(number)
    }.getOrDefault("$" + number.setScale(number.scale().coerceAtLeast(2)).toPlainString())
}

@Composable
private fun PositionsLoading() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp).testTag("positions.loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.positions_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * iOS `PositionCard`: the instrument over "Long · qty" in the direction colour on the left; the unrealized P&L in USD
 * (monospaced, in the financial colour), "Avg price" and, for a stale mark, the mark price with a Stale capsule on the
 * right. A row with eligible [kinds] opens the iOS action sheet on tap.
 */
@Composable
internal fun PositionRow(position: PositionDto, kinds: List<PositionActionKind>, enabled: Boolean, onAction: (PositionActionKind) -> Unit) {
    var sheet by remember(position.publicId) { mutableStateOf(false) }
    val id = position.publicId
    val tap = if (kinds.isEmpty()) Modifier.semantics(mergeDescendants = true) {} else Modifier.clickable { sheet = true }
    val quantity = position.quantity.display()
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().then(tap).testTag("positions.row.$id").padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(position.instrument, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("positions.row.$id.instrument"))
                Text("${stringResource(positionDirectionRes(position.quantity))} · $quantity", style = MaterialTheme.typography.bodySmall,
                    color = financialColor(position.quantity), modifier = Modifier.testTag("positions.row.$id.direction"))
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(positionUsd(position.unrealizedPnl, LocalNumberLocale.current), style = MaterialTheme.typography.bodyLarge,
                    fontFamily = FontFamily.Monospace, color = positionPnlColor(position), modifier = Modifier.testTag("positions.row.$id.pnl"))
                Text(stringResource(R.string.positions_row_avgprice, position.averagePrice.display()), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("positions.row.$id.avg"))
                if (position.hasStaleMark) StaleMarkLine(position)
            }
        }
    }
    if (sheet) PositionActionSheet(position, kinds, enabled, { sheet = false }) { kind -> sheet = false; onAction(kind) }
}

/** iOS `StalePositionMark`: "Mark price X" with a Stale capsule that reads out the mark time. */
@Composable
private fun StaleMarkLine(position: PositionDto) {
    val price = markPriceText(position)
    val asOf = position.markAsOf
    val status = if (asOf == null) stringResource(R.string.positions_mark_stale) else stringResource(R.string.positions_mark_stale_as_of, asOf.displayTimestamp())
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("positions.row.${position.publicId}.mark")) {
        Text(stringResource(R.string.mark_price), style = MaterialTheme.typography.bodySmall, color = muted)
        Text(price, style = MaterialTheme.typography.bodySmall, color = muted)
        Text(stringResource(R.string.positions_mark_stale), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.background(muted.copy(alpha = 0.15f), CircleShape).padding(horizontal = 5.dp, vertical = 2.dp)
                .semantics { contentDescription = status }.testTag("position.${position.publicId}.mark-staleness"))
    }
}

/**
 * The iOS row `confirmationDialog`: "<instrument> on <exchange>", "Long qty @ avg", the eligible [kinds] in order, then
 * Cancel. Choosing an action closes the sheet and opens the existing position-action dialog with its review step.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PositionActionSheet(
    position: PositionDto,
    kinds: List<PositionActionKind>,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSelect: (PositionActionKind) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("positions.sheet")) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            Text(stringResource(R.string.positions_row_actions_instrumentexchange, position.instrument, position.exchange),
                style = MaterialTheme.typography.titleSmall, color = muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("positions.sheet.title"))
            Text("${stringResource(positionDirectionRes(position.quantity))} ${position.quantity.display()} @ ${position.averagePrice.display()}",
                style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp).testTag("positions.sheet.message"))
            kinds.forEach { kind ->
                HorizontalDivider()
                SheetAction(kind, enabled) { onSelect(kind) }
            }
            HorizontalDivider()
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().testTag("positions.sheet.cancel")) {
                Text(stringResource(R.string.positions_reduce_cancel), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SheetAction(kind: PositionActionKind, enabled: Boolean, onClick: () -> Unit) {
    val (label, description) = when (kind) {
        PositionActionKind.CLOSE -> R.string.positions_row_actions_close to R.string.positions_accessibility_label_closebutton
        PositionActionKind.REDUCE -> R.string.positions_row_actions_reduce to R.string.positions_accessibility_label_reducebutton
        PositionActionKind.BRACKET -> R.string.trading_bracket_attach to null
        PositionActionKind.TRAILING -> R.string.trading_trailingstop_attach to null
    }
    val spoken = description?.let { stringResource(it) }
    val color = if (kind == PositionActionKind.CLOSE) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    TextButton(onClick = onClick, enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = color),
        modifier = Modifier.fillMaxWidth().testTag("positions.sheet.${kind.name.lowercase(Locale.ROOT)}")
            .then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken })) {
        Text(stringResource(label))
    }
}
