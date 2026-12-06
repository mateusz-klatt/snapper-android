package ch.snapper.android

import androidx.lifecycle.ViewModelStore
import ch.snapper.android.data.*
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocaleViewModelTest {
    @Test fun oneSelectionSetsLanguageAndRegionAndInvalidCodesAreIgnored() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val settings = Settings()
            val model = SnapperViewModel(settings, { error("No backend should be created") }, "", false)
            models.put("locale", model)
            advanceUntilIdle()
            for ((code, language) in listOf("fr" to "fr", "ae" to "ar", "hk" to "zh-Hant", "" to "")) {
                model.selectLocale(code); advanceUntilIdle()
                assertEquals(language, model.state.value.language)
                assertEquals(code, model.state.value.displayPreferences.countryCode)
            }
            val writes = settings.writes
            listOf("en", "zh-Hant", "PL").forEach { model.selectLocale(it) }
            advanceUntilIdle()
            assertEquals(writes, settings.writes)
            assertEquals("", model.state.value.language)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    @Test fun queuedLocaleAndFinancialColorChangesPreserveEachOther() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val settings = Settings()
            val model = SnapperViewModel(settings, { error("No session expected") }, "", false)
            models.put("display", model)
            advanceUntilIdle()
            assertEquals(DisplayPreferences("pl"), model.state.value.displayPreferences)
            val gate = CompletableDeferred<Unit>()
            settings.gate = gate
            model.selectLocale("jp")
            runCurrent()
            model.selectFinancialColor(FinancialColorPreference.RISING_GREEN)
            runCurrent()
            assertEquals(DisplayPreferences("pl"), model.state.value.displayPreferences)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(DisplayPreferences("jp", FinancialColorPreference.RISING_GREEN), model.state.value.displayPreferences)
            assertEquals("ja", model.state.value.language)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    @Test fun localeChosenWhileAFinancialColorWriteIsInFlightIsNeverSplit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val settings = Settings()
            val model = SnapperViewModel(settings, { error("No session expected") }, "", false)
            models.put("display", model)
            advanceUntilIdle()
            val colorGate = CompletableDeferred<Unit>()
            val localeGate = CompletableDeferred<Unit>()
            settings.colorGate = colorGate
            settings.localeGate = localeGate
            model.selectFinancialColor(FinancialColorPreference.RISING_GREEN)
            runCurrent()
            assertEquals(DisplayPreferences("pl", FinancialColorPreference.RISING_GREEN), settings.preferences.value.displayPreferences)
            model.selectLocale("jp")
            runCurrent()
            localeGate.complete(Unit)
            runCurrent()
            assertEquals("pl", settings.preferences.value.displayPreferences.countryCode)
            colorGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(DisplayPreferences("jp", FinancialColorPreference.RISING_GREEN), model.state.value.displayPreferences)
            assertEquals("ja", model.state.value.language)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    @Test fun formattingRegionOverrideChangesFormattingButNotLanguageUntilTheLocaleChanges() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val settings = Settings()
            val model = SnapperViewModel(settings, { error("No session expected") }, "", false)
            models.put("region", model)
            advanceUntilIdle()
            model.selectLocale("us"); advanceUntilIdle()
            model.selectFormattingRegion("pl"); advanceUntilIdle()
            assertEquals("en", model.state.value.language)
            assertEquals("pl", model.state.value.displayPreferences.countryCode)
            assertEquals(Locale.forLanguageTag("pl-PL"), model.state.value.displayPreferences.formattingLocale(Locale.US).stripExtensions())
            assertFalse(LocaleSelection.follows(model.state.value.language, model.state.value.displayPreferences.countryCode))
            model.selectFormattingRegion("XX"); advanceUntilIdle()
            assertEquals("pl", model.state.value.displayPreferences.countryCode)
            model.selectLocale("de"); advanceUntilIdle()
            assertEquals("de", model.state.value.language)
            assertEquals("de", model.state.value.displayPreferences.countryCode)
            model.selectFormattingRegion(""); advanceUntilIdle()
            assertEquals("", model.state.value.displayPreferences.countryCode)
            assertEquals("de", model.state.value.language)
            model.selectFormattingRegion(null); advanceUntilIdle()
            assertEquals("de", model.state.value.displayPreferences.countryCode)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    @Test fun failedPersistenceDoesNotPublishAnUncommittedLocale() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val models = ViewModelStore()
        try {
            val settings = Settings().apply { fail = true }
            val model = SnapperViewModel(settings, { error("No session expected") }, "", false)
            models.put("display", model)
            advanceUntilIdle()
            model.selectLocale("jp")
            advanceUntilIdle()
            assertEquals(DisplayPreferences("pl"), model.state.value.displayPreferences)
            assertEquals("pl", model.state.value.language)
            assertEquals(UiError.SERVICE, model.state.value.error)
            settings.fail = false
            model.selectLocale("")
            advanceUntilIdle()
            assertEquals(DisplayPreferences(), model.state.value.displayPreferences)
            assertEquals("", model.state.value.language)
        } finally { models.clear(); Dispatchers.resetMain() }
    }

    private class Settings : SettingsStore {
        override val preferences = MutableStateFlow(ClientPreferences(null).withLocale("pl"))
        var gate: CompletableDeferred<Unit>? = null
        var colorGate: CompletableDeferred<Unit>? = null
        var localeGate: CompletableDeferred<Unit>? = null
        var writes = 0
        var fail = false
        override suspend fun setBackendUrl(origin: String) { error("Unexpected backend change") }
        override suspend fun setLocale(code: String) {
            gate?.await()
            localeGate?.await()
            if (fail) throw IOException("Unavailable")
            writes++
            preferences.value = preferences.value.withLocale(code)
        }
        override suspend fun updateDisplayPreferences(transform: (DisplayPreferences) -> DisplayPreferences): DisplayPreferences {
            gate?.await()
            if (fail) throw IOException("Unavailable")
            val updated = transform(preferences.value.displayPreferences)
            preferences.value = preferences.value.copy(displayPreferences = updated)
            colorGate?.await()
            return updated
        }
    }
}
