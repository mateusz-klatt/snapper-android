package ch.snapper.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import ch.snapper.android.R
import ch.snapper.android.data.DisplayNumbers
import ch.snapper.android.data.PositionDto

/** The backend quantizes instrument ticks to 12 decimal places for display. */
private const val MAX_PRICE_DECIMALS = 12

@Composable
internal fun PositionMark(position: PositionDto) {
    val precision = position.priceDecimals?.takeIf { it in 0..MAX_PRICE_DECIMALS } ?: 0
    val price = DisplayNumbers.format(position.markPrice, LocalNumberLocale.current, precision)
    Metric(R.string.mark_price, price)
    if (position.hasStaleMark) {
        val asOf = position.markAsOf
        val status = if (asOf == null) {
            stringResource(R.string.positions_mark_stale)
        } else {
            stringResource(R.string.positions_mark_stale_as_of, asOf.displayTimestamp())
        }
        Text(
            status,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("position.${position.publicId}.mark-staleness"),
        )
    }
}

@Composable
internal fun positionPnlColor(position: PositionDto): Color =
    financialColor(position.unrealizedPnl.takeUnless { position.hasStaleMark })
