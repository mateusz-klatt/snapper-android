package ch.snapper.android

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import ch.snapper.android.data.DisplayPreferences
import ch.snapper.android.data.LocaleSelection
import java.util.Locale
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
        assertEquals(ClientPreferences("https://snapper.example", "en", DisplayPreferences("jp")),
            DataStoreSettings(MemoryPreferences(legacy)) { "ja" }.preferences.first())
        val mismatched = LegacyLocaleMigration { "ja" }.migrate(legacy)
        assertEquals("us", mismatched[stringPreferencesKey("locale")])
        assertEquals("en", mismatched[stringPreferencesKey("language")])
        assertEquals("jp", mismatched[stringPreferencesKey("display_country")])
        val languageOnly = LegacyLocaleMigration { "en" }.migrate(mutablePreferencesOf(stringPreferencesKey("language") to "pl"))
        assertEquals("pl", languageOnly[stringPreferencesKey("locale")])
        assertEquals("", languageOnly[stringPreferencesKey("display_country")])
        val deviceRegion = LegacyLocaleMigration { "en" }.migrate(mutablePreferencesOf(stringPreferencesKey("language") to "pl",
            stringPreferencesKey("display_country") to ""))
        assertEquals("", DataStoreSettings(MemoryPreferences(deviceRegion)) { "en" }.preferences.first().displayPreferences.countryCode)
        assertEquals("pl", deviceRegion[stringPreferencesKey("locale")])
        val countryKept = LegacyLocaleMigration { "en" }.migrate(mutablePreferencesOf(stringPreferencesKey("display_country") to "jp"))
        assertEquals("", countryKept[stringPreferencesKey("locale")])
        assertEquals("jp", countryKept[stringPreferencesKey("display_country")])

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

    @Test fun missingOrInvalidLegacyCountryKeepsDeviceFormattingThroughTheMigration() = runTest {
        val missing = mutablePreferencesOf(stringPreferencesKey("language") to "pl")
        val invalid = mutablePreferencesOf(stringPreferencesKey("language") to "pl", stringPreferencesKey("display_country") to "PL")
        for (legacy in listOf(missing, invalid)) {
            val unmigrated = DataStoreSettings(MemoryPreferences(legacy)) { "en" }.preferences.first()
            assertEquals("pl", unmigrated.language)
            assertEquals("", unmigrated.displayPreferences.countryCode)
            assertEquals("US", unmigrated.displayPreferences.formattingLocale(Locale.US).country)
            val migrated = LegacyLocaleMigration { "en" }.migrate(legacy)
            assertEquals("pl", migrated[stringPreferencesKey("locale")])
            assertEquals("", migrated[stringPreferencesKey("display_country")])
            val restored = DataStoreSettings(MemoryPreferences(migrated)) { "en" }.preferences.first()
            assertEquals("pl", restored.language)
            assertEquals("", restored.displayPreferences.countryCode)
            assertEquals("US", restored.displayPreferences.formattingLocale(Locale.US).country)
        }
        val migratedWithoutCountry = mutablePreferencesOf(stringPreferencesKey("locale") to "pl", stringPreferencesKey("language") to "pl")
        assertEquals("", DataStoreSettings(MemoryPreferences(migratedWithoutCountry)) { "en" }.preferences.first().displayPreferences.countryCode)
        val fresh = DataStoreSettings(MemoryPreferences()) { "en" }
        fresh.setLocale("pl")
        assertEquals("pl", fresh.preferences.first().displayPreferences.countryCode)
    }

    @Test fun formattingRegionOverrideSurvivesRestartAndLocaleChangeResetsItToFollow() = runTest {
        val store = MemoryPreferences()
        val settings = DataStoreSettings(store) { "en" }
        settings.setLocale("us")
        settings.updateDisplayPreferences { it.copy(countryCode = "pl") }
        val restarted = DataStoreSettings(store) { "en" }.preferences.first()
        assertEquals("en", restarted.language)
        assertEquals("pl", restarted.displayPreferences.countryCode)
        assertEquals("us", store.values.value[stringPreferencesKey("locale")])
        assertEquals("pl", store.values.value[stringPreferencesKey("display_country")])
        assertFalse(LegacyLocaleMigration { "en" }.shouldMigrate(store.values.value))
        settings.updateDisplayPreferences { it.copy(countryCode = "") }
        assertEquals("", DataStoreSettings(store) { "en" }.preferences.first().displayPreferences.countryCode)
        settings.setLocale("de")
        val reset = DataStoreSettings(store) { "en" }.preferences.first()
        assertEquals("de", reset.language)
        assertEquals("de", reset.displayPreferences.countryCode)
        assertTrue(LocaleSelection.follows(reset.language, reset.displayPreferences.countryCode))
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
