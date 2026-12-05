package ch.snapper.android.features.market

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.R

/** Exchange menu, instrument picker button and segmented timeframe picker, mirroring iOS `MarketSelectorBar`. */
@Composable
fun MarketSelectorBar(state: MarketCatalogState, actions: MarketCatalogActions) {
    var exchangeMenu by remember { mutableStateOf(false) }
    var instrumentPicker by remember(state.exchange) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                OutlinedButton(onClick = { exchangeMenu = true }, enabled = !state.isLoading && state.exchanges.isNotEmpty(),
                    modifier = Modifier.testTag("market.exchange")) {
                    Text(state.exchange.uppercase().ifBlank { stringResource(R.string.exchange) } + " ▾", maxLines = 1)
                }
                DropdownMenu(expanded = exchangeMenu, onDismissRequest = { exchangeMenu = false }) {
                    state.exchanges.forEach { exchange ->
                        DropdownMenuItem(text = { Text(exchange.uppercase()) }, onClick = { exchangeMenu = false; actions.selectExchange(exchange) })
                    }
                }
            }
            OutlinedButton(onClick = { instrumentPicker = true }, enabled = !state.isLoading && state.instruments.isNotEmpty(),
                modifier = Modifier.weight(1f).testTag("market.instrument")) {
                Text(state.instrument.ifBlank { stringResource(R.string.market_instrument_pick) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            marketTimeframes.forEachIndexed { index, timeframe ->
                SegmentedButton(
                    selected = state.timeframe == timeframe,
                    onClick = { actions.selectTimeframe(timeframe) },
                    shape = SegmentedButtonDefaults.itemShape(index, marketTimeframes.size),
                    icon = {},
                    label = { Text(timeframe.uppercase(), maxLines = 1) },
                    modifier = Modifier.testTag("market.timeframe.$timeframe"),
                )
            }
        }
        if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.error != null) {
            Text(stringResource(R.string.market_catalog_error), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = actions.retry) { Text(stringResource(R.string.market_catalog_retry)) }
        }
    }
    if (instrumentPicker) {
        InstrumentPickerSheet(state, actions, onDismiss = { instrumentPicker = false })
    }
}

/** Searchable bottom sheet mirroring iOS `InstrumentPickerSheet`; the query is cleared when the sheet opens and when it leaves composition. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InstrumentPickerSheet(state: MarketCatalogState, actions: MarketCatalogActions, onDismiss: () -> Unit) {
    val currentActions by rememberUpdatedState(actions)
    DisposableEffect(Unit) {
        currentActions.search("")
        onDispose { currentActions.search("") }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("market.picker")) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.market_picker_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("market.picker.close")) {
                    Text(stringResource(R.string.market_picker_close))
                }
            }
            OutlinedTextField(value = state.query, onValueChange = actions.search, singleLine = true,
                label = { Text(stringResource(R.string.market_search)) },
                modifier = Modifier.fillMaxWidth().testTag("market.search"))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (state.visibleInstruments.isEmpty()) item { Text(stringResource(R.string.market_no_matches), Modifier.padding(vertical = 12.dp)) }
                items(state.visibleInstruments, key = { it.instrumentPublicId }) { instrument ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            actions.selectInstrument(instrument.symbol)
                            onDismiss()
                        }.padding(vertical = 12.dp).testTag("market.picker.row.${instrument.symbol}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(instrument.symbol, style = MaterialTheme.typography.bodyLarge)
                            instrument.instrumentKind?.let {
                                Text(instrumentKindLabel(it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (!instrument.canTrade) {
                            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text(stringResource(R.string.market_view_only), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun instrumentKindLabel(value: String): String = instrumentKindLabelRes(value)?.let { stringResource(it) } ?: value

internal fun instrumentKindLabelRes(value: String): Int? = when (value) {
    "spot" -> R.string.market_instrument_kind_spot
    "perpetual" -> R.string.market_instrument_kind_perpetual
    "future" -> R.string.market_instrument_kind_future
    "etf" -> R.string.market_instrument_kind_etf
    "option" -> R.string.market_instrument_kind_option
    else -> null
}
