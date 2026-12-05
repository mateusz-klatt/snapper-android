package ch.snapper.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import ch.snapper.android.R
import ch.snapper.android.data.*
import java.util.Locale

/** The financial-color choice and, for Auto, the effective convention caption, as the iOS inline picker. */
@Composable
fun FinancialColorContent(
    preferences: DisplayPreferences,
    onFinancialColor: (FinancialColorPreference) -> Unit,
    deviceLocale: Locale = Locale.getDefault(),
) {
    Column(Modifier.testTag("displayPreferences")) {
        FinancialColorPreference.entries.forEach { preference ->
            FilterChip(selected = preferences.financialColor == preference,
                onClick = { onFinancialColor(preference) },
                label = { Text(stringResource(financialPreferenceLabel(preference))) },
                modifier = Modifier.testTag("display.financial.${preference.wireValue}"))
        }
        if (preferences.financialColor == FinancialColorPreference.AUTO) {
            val label = if (preferences.convention(deviceLocale) == FinancialColorConvention.RISING_RED)
                R.string.display_financial_red_short else R.string.display_financial_green_short
            Text(stringResource(R.string.display_financial_current, stringResource(label)), Modifier.testTag("display.financial.effective"))
        }
    }
}

private fun financialPreferenceLabel(preference: FinancialColorPreference): Int = when (preference) {
    FinancialColorPreference.AUTO -> R.string.display_financial_auto
    FinancialColorPreference.RISING_GREEN -> R.string.display_financial_green
    FinancialColorPreference.RISING_RED -> R.string.display_financial_red
}
