package ch.snapper.android

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import ch.snapper.android.data.*
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DisplaySettingsTest {
    @Test fun financialColorAndCombinedLocalePreserveEachOtherAndTheBackend() = runTest {
        val memory = Memory()
        val settings = DataStoreSettings(memory)
        settings.setBackendUrl("https://snapper.example")
        settings.setLocale("jp")
        settings.updateDisplayPreferences { it.copy(financialColor = FinancialColorPreference.RISING_GREEN) }
        val restored = DataStoreSettings(memory).preferences.first()
        assertEquals("https://snapper.example", restored.backendUrl)
        assertEquals("ja", restored.language)
        assertEquals(DisplayPreferences("jp", FinancialColorPreference.RISING_GREEN), restored.displayPreferences)
        settings.updateDisplayPreferences { it.copy(countryCode = "pl") }
        assertEquals(DisplayPreferences("pl", FinancialColorPreference.RISING_GREEN), settings.preferences.first().displayPreferences)
        assertEquals("ja", settings.preferences.first().language)
        settings.setLocale("fr")
        assertEquals(DisplayPreferences("fr", FinancialColorPreference.RISING_GREEN), settings.preferences.first().displayPreferences)
    }

    @Test fun malformedPersistedValuesFallBackIndependentlyWithoutLosingOtherSettings() = runTest {
        val memory = Memory()
        memory.data.value = mutablePreferencesOf(stringPreferencesKey("display_country") to "PL",
            stringPreferencesKey("financial_color") to "risingRed", stringPreferencesKey("language") to "pl",
            stringPreferencesKey("backend_origin") to "https://snapper.example")
        val settings = DataStoreSettings(memory)
        val restored = settings.preferences.first()
        assertEquals(DisplayPreferences(""), restored.displayPreferences)
        assertEquals("US", restored.displayPreferences.formattingLocale(Locale.US).country)
        assertEquals("pl", restored.language)
        assertEquals("https://snapper.example", restored.backendUrl)
        settings.setLocale("hk")
        assertEquals(DisplayPreferences("hk"), settings.preferences.first().displayPreferences)
    }

    private class Memory : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(mutablePreferencesOf())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }
}
