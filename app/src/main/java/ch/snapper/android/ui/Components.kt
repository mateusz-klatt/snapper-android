package ch.snapper.android.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.UiError
import java.math.BigDecimal
import java.util.Locale
import ch.snapper.android.data.DisplayNumbers

internal val LocalNumberLocale = staticCompositionLocalOf { Locale.ROOT }

@Composable
internal fun BigDecimal?.display(): String = DisplayNumbers.format(this, LocalNumberLocale.current)

@Composable
internal fun Metric(label: Int, value: String, color: Color = LocalContentColor.current) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun FinancialMetric(label: Int, value: BigDecimal?) = Metric(label, value.display(), financialColor(value))

@Composable
internal fun RecordCard(title: String, titleDescription: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = titleDescription?.let { full -> Modifier.semantics { contentDescription = full } } ?: Modifier)
            content()
        }
    }
}

/**
 * A drill-down card, as the iOS `*EntryCard` views (`ProcessesView.swift` `ProcessesEntryCard`): a 44dp tinted icon
 * tile, a title over a secondary subtitle, an optional [badge] and a trailing chevron.
 */
@Composable
internal fun EntryCard(
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes subtitle: Int,
    tag: String,
    tint: Color = MaterialTheme.colorScheme.primary,
    badge: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            badge?.invoke()
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ErrorCard(error: UiError, retry: () -> Unit, actionLabel: Int = R.string.retry) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(errorMessageRes(error)))
            TextButton(onClick = retry, modifier = Modifier.testTag("error.action")) { Text(stringResource(actionLabel)) }
        }
    }
}

internal fun errorMessageRes(error: UiError): Int = when (error) {
    UiError.INVALID_ORIGIN -> R.string.error_origin
    UiError.INVALID_CREDENTIALS -> R.string.error_credentials
    UiError.SESSION_EXPIRED -> R.string.error_session
    UiError.NETWORK -> R.string.error_network
    UiError.SERVICE -> R.string.error_service
    UiError.UNKNOWN -> R.string.error_unknown
}
