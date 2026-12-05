package ch.snapper.android

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import ch.snapper.android.data.DisplayPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LocaleSettingsTest {
    @Test fun combinedLocalePersistsLanguageAndRegionTogetherAndRejectsUnknownCodes() = runTest {
        val store = MemoryPreferences()
        val settings = DataStoreSettings(store) { "en" }
        for ((code, language) in listOf("fr" to "fr", "ae" to "ar", "cn" to "zh-Hans", "hk" to "zh-Hant", "rs" to "sr-Latn", "" to "")) {
            settings.setLocale(code)
            listOf(settings, DataStoreSettings(store) { "en" }).forEach {
                val restored = it.preferences.first()
                assertEquals(language, restored.language)
                assertEquals(code, restored.displayPreferences.countryCode)
            }
            assertEquals(code, store.values.value[stringPreferencesKey("locale")])
            assertEquals(language, store.values.value[stringPreferencesKey("language")])
            assertEquals(code, store.values.value[stringPreferencesKey("display_country")])
        }
        settings.setLocale("fr")
        assertTrue(runCatching { settings.setLocale("en") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("fr", settings.preferences.first().language)
    }

    @Test fun legacyLanguageAndCountryMigrateOnceToTheCombinedLocale() = runTest {
        val legacy = mutablePreferencesOf(stringPreferencesKey("language") to "en", stringPreferencesKey("display_country") to "jp",
            stringPreferencesKey("backend_origin") to "https://snapper.example")
        assertEquals(ClientPreferences("https://snapper.example", "en", DisplayPreferences("us")),
            DataStoreSettings(MemoryPreferences(legacy)) { "ja" }.preferences.first())

        var device = "ja"
        val migration = LegacyLocaleMigration { device }
        val countryOnly = mutablePreferencesOf(stringPreferencesKey("display_country") to "jp")
        assertTrue(migration.shouldMigrate(countryOnly))
        val migrated = migration.migrate(countryOnly)
        assertEquals("jp", migrated[stringPreferencesKey("locale")])
        assertEquals("ja", migrated[stringPreferencesKey("language")])
        assertFalse(migration.shouldMigrate(migrated))
        device = "en"
        val settled = DataStoreSettings(MemoryPreferences(migrated)) { device }.preferences.first()
        assertEquals("ja", settled.language)
        assertEquals("jp", settled.displayPreferences.countryCode)

        val fresh = migration.migrate(mutablePreferencesOf())
        assertEquals("", fresh[stringPreferencesKey("locale")])
        assertEquals("", fresh[stringPreferencesKey("language")])
        migration.cleanUp()
    }

    @Test fun unsupportedPersistedLocaleFallsBackToSystemWithoutLosingBackend() = runTest {
        val store = MemoryPreferences(mutablePreferencesOf(stringPreferencesKey("locale") to "en",
            stringPreferencesKey("language") to "pl", stringPreferencesKey("backend_origin") to "https://snapper.example"))
        val restored = DataStoreSettings(store) { "pl" }.preferences.first()
        assertEquals("", restored.language)
        assertEquals("", restored.displayPreferences.countryCode)
        assertEquals("https://snapper.example", restored.backendUrl)
    }

    private class MemoryPreferences(initial: Preferences = mutablePreferencesOf()) : DataStore<Preferences> {
        val values = MutableStateFlow(initial)
        override val data: Flow<Preferences> = values
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(values.value).also { values.value = it }
    }
}
