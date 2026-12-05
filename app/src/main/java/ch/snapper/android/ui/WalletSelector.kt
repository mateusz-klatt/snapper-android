package ch.snapper.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.WalletDto
import ch.snapper.android.features.wallet.WalletSelectorLabel
import ch.snapper.android.features.wallet.WalletSelectorState

@Composable
internal fun WalletSelector(state: AppUiState, actions: AppActions) {
    var expanded by remember { mutableStateOf(false) }
    val ui = WalletSelectorState.derive(state)
    val labelText = when (val label = ui.label) {
        is WalletSelectorLabel.Selected -> label.wallet.label
        WalletSelectorLabel.Loading -> stringResource(R.string.wallet_picker_loading)
        WalletSelectorLabel.Unavailable -> stringResource(R.string.device_rules_no_wallets)
        WalletSelectorLabel.SelectWallet -> stringResource(R.string.wallet_picker_select_wallet)
    }
    val paperSelected = (ui.label as? WalletSelectorLabel.Selected)?.wallet?.isPaper == true
    val spokenLabel = (ui.label as? WalletSelectorLabel.Selected)?.wallet?.let { walletDisplayName(it) } ?: labelText
    val changeWalletLabel = stringResource(R.string.wallet_picker_select_wallet)
    Box(Modifier.padding(end = 8.dp)) {
        FilledTonalButton(
            onClick = { expanded = true },
            enabled = !state.orders.isSubmitting,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier
                .defaultMinSize(minWidth = 1.dp, minHeight = 36.dp)
                // Bounds the whole control so the name's flexible weight below has a finite width to share.
                .widthIn(max = 240.dp)
                // Keep the click action and add a spoken label so assistive tech announces the purpose.
                .semantics { onClick(label = changeWalletLabel, action = null) }
                .testTag("wallet.picker"),
        ) {
            Row(
                // Announce the full localized name, including the paper marker rendered separately below.
                modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(spokenLabel) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    painter = painterResource(if (ui.shouldShowLoadError) R.drawable.ic_warning else R.drawable.ic_wallet),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = labelText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (paperSelected) {
                    // Laid out at intrinsic width before the flexible name, so only the name ever shrinks.
                    Text(
                        text = stringResource(R.string.paper),
                        maxLines = 1,
                        softWrap = false,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_down),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        DropdownMenu(expanded = expanded && !state.orders.isSubmitting, onDismissRequest = { expanded = false }) {
            when {
                ui.shouldShowLoadError -> {
                    DropdownMenuItem(
                        enabled = false,
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(stringResource(R.string.wallet_error_load_failed))
                                state.error?.let {
                                    Text(
                                        text = stringResource(errorMessageRes(it)),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        },
                        onClick = {},
                    )
                    DropdownMenuItem(
                        modifier = Modifier.testTag("wallet.retry"),
                        text = { Text(stringResource(R.string.retry)) },
                        onClick = { expanded = false; actions.refresh() },
                    )
                }
                ui.wallets.isEmpty() -> {
                    val emptyLabel = if (state.isLoading) R.string.wallet_picker_loading else R.string.device_rules_no_wallets
                    DropdownMenuItem(
                        enabled = false,
                        text = { Text(stringResource(emptyLabel)) },
                        onClick = {},
                    )
                }
                else -> {
                    ui.wallets.forEach { wallet ->
                        val isSelected = wallet.publicId == ui.selectedWalletId
                        DropdownMenuItem(
                            modifier = Modifier
                                .testTag("wallet.${wallet.publicId}")
                                .semantics { selected = isSelected },
                            text = { Text(walletDisplayName(wallet)) },
                            trailingIcon = if (isSelected) {
                                {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_check),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            } else null,
                            onClick = {
                                expanded = false
                                actions.selectWallet(wallet.publicId)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun walletDisplayName(wallet: WalletDto): String =
    if (wallet.isPaper) stringResource(R.string.wallet_picker_paper_label, wallet.label) else wallet.label
