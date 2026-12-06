package ch.snapper.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ch.snapper.android.R
import ch.snapper.android.data.DisplayCountries
import ch.snapper.android.data.DisplayCountry
import ch.snapper.android.data.LocaleSelection
import java.util.Locale

/**
 * The single locale chooser, following iOS `LocaleSwitcher`: a chip with the selected country's flag, its native name
 * and a chevron opens the 15-row by 3-column flag-and-name grid. Choosing a cell commits that one combined locale
 * (language and region) and closes the chooser; back or Escape closes it without a change. Android also keeps the
 * "System default" option and the search field it had before.
 */
@Composable
internal fun LocaleSwitcher(code: String, onSelect: (String) -> Unit) {
    var presented by rememberSaveable { mutableStateOf(false) }
    val current = DisplayCountries.find(code)
    val trigger = stringResource(R.string.locale_switcher_trigger)
    val name = current?.nativeName ?: stringResource(R.string.system_default)
    Surface(onClick = { presented = true }, shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.testTag("locale.switcher.trigger").semantics {
            role = Role.Button
            contentDescription = trigger
            stateDescription = name
        }) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            current?.let { Text(it.flagEmoji, style = MaterialTheme.typography.titleMedium) }
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false))
            Text("▾", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (presented) {
        LocaleSwitcherDialog(current, onDismiss = { presented = false }, onSelect = { presented = false; onSelect(it) })
    }
}

@Composable
private fun LocaleSwitcherDialog(current: DisplayCountry?, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val display: Locale = LocalConfiguration.current.locales[0]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .widthIn(max = 420.dp).heightIn(max = 560.dp).testTag("locale.options")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text(stringResource(R.string.language)) }, modifier = Modifier.fillMaxWidth().testTag("locale.search"))
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LocaleCell(null, stringResource(R.string.system_default), current == null, Modifier.fillMaxWidth()) { onSelect("") }
                    LocaleSelection.filter(query, display).chunked(3).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { country ->
                                val selected = country.code == current?.code
                                LocaleCell(country, localeCellLabel(country, current, display), selected, Modifier.weight(1f)) {
                                    onSelect(country.code)
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

/** iOS `LocaleSwitcherLabels`: announce the cell's catalog language, in the active language, never its country. */
@Composable
private fun localeCellLabel(country: DisplayCountry, current: DisplayCountry?, display: Locale): String {
    val language = Locale.forLanguageTag(country.catalogLanguage).getDisplayName(display).ifBlank { country.catalogLanguage }
    return if (country.code == current?.code) stringResource(R.string.locale_switcher_current, language)
    else stringResource(R.string.locale_switcher_flag, language)
}

@Composable
private fun LocaleCell(country: DisplayCountry?, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    val background = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.Transparent
    Row(modifier.heightIn(min = 48.dp).background(background, shape)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) { this.selected = selected; if (country != null) contentDescription = label }
        .padding(horizontal = 8.dp, vertical = 8.dp)
        .testTag("locale.option.${country?.code ?: "default"}"),
        verticalAlignment = Alignment.CenterVertically) {
        if (country != null) {
            Text(country.flagEmoji, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(6.dp))
        }
        Text(country?.nativeName ?: label, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
