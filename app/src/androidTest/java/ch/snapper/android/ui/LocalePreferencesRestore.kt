package ch.snapper.android.ui

import ch.snapper.android.ClientPreferences
import ch.snapper.android.DataStoreSettings
import ch.snapper.android.data.LocaleSelection

/** Puts back a captured locale and formatting region, including a region that overrides the locale. */
internal suspend fun DataStoreSettings.restoreLocale(original: ClientPreferences) {
    setLocale(LocaleSelection.localeOf(original.language))
    updateDisplayPreferences { it.copy(countryCode = original.displayPreferences.countryCode) }
}
