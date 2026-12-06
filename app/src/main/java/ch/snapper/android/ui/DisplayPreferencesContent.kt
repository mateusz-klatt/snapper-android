package ch.snapper.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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

/**
 * The formatting region under the locale grid (Android keeps it; iOS has none): "Same as language" follows the locale,
 * "Default" uses the device's region, and a country overrides number, date and currency formats only.
 */
@Composable
internal fun FormattingRegionPreference(language: String, countryCode: String, onSelect: (String?) -> Unit) {
    var expanded by remember(language, countryCode) { mutableStateOf(false) }
    val follows = LocaleSelection.follows(language, countryCode)
    val name = when {
        follows -> stringResource(R.string.display_country_follows)
        else -> DisplayCountries.find(countryCode)?.nativeName ?: stringResource(R.string.system_default)
    }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.testTag("display.country")) {
            Text("${stringResource(R.string.display_country)}: $name")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            DropdownMenuItem(text = { Text(stringResource(R.string.display_country_follows)) },
                onClick = { expanded = false; onSelect(null) },
                modifier = Modifier.testTag("display.country.follows").semantics { selected = follows })
            DropdownMenuItem(text = { Text(stringResource(R.string.system_default)) },
                onClick = { expanded = false; onSelect("") },
                modifier = Modifier.testTag("display.country.default").semantics { selected = !follows && countryCode.isEmpty() })
            DisplayCountries.all.forEach { country ->
                DropdownMenuItem(text = { Text("${country.flagEmoji} ${country.nativeName}") },
                    onClick = { expanded = false; onSelect(country.code) },
                    modifier = Modifier.testTag("display.country.${country.code}")
                        .semantics { selected = !follows && countryCode == country.code })
            }
        }
    }
}

private fun financialPreferenceLabel(preference: FinancialColorPreference): Int = when (preference) {
    FinancialColorPreference.AUTO -> R.string.display_financial_auto
    FinancialColorPreference.RISING_GREEN -> R.string.display_financial_green
    FinancialColorPreference.RISING_RED -> R.string.display_financial_red
}
