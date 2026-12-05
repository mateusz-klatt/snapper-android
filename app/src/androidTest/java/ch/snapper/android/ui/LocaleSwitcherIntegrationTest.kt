package ch.snapper.android.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.ClientPreferences
import ch.snapper.android.DataStoreSettings
import ch.snapper.android.MainActivity
import ch.snapper.android.R
import ch.snapper.android.applicationLanguages
import ch.snapper.android.data.DisplayCountries
import ch.snapper.android.features.accountlanguage.AccountLanguageResolver
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The combined chooser through the real activity: one choice sets the catalog, the region and the layout direction. */
class LocaleSwitcherIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private var originalLocale = ""

    @Before fun isolateLocale() {
        originalLocale = runBlocking { DataStoreSettings(context).preferences.first().displayPreferences.countryCode }
        runBlocking { DataStoreSettings(context).setLocale("") }
        compose.activityRule.scenario.recreate()
    }

    @After fun restoreLocale() {
        runBlocking { DataStoreSettings(context).setLocale(originalLocale) }
    }

    @Test fun oneChoiceSetsLanguageRegionAndDirectionAndSurvivesRecreation() {
        val systemDefault = localizedContext("").getString(R.string.system_default)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("locale.switcher.trigger").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("locale.switcher.trigger").assertTextContains(systemDefault, substring = true)

        choose("de", "de")
        compose.onNodeWithTag("locale.switcher.trigger").assertTextContains(requireNotNull(DisplayCountries.find("de")).nativeName, substring = true)
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("de")
        assertEquals("de", stored().displayPreferences.countryCode)

        choose("ae", "ar")
        assertEquals(LayoutDirection.Rtl, compose.onNodeWithTag("login.username").fetchSemanticsNode().layoutInfo.layoutDirection)
        assertEquals(LayoutDirection.Rtl, compose.onNodeWithTag("locale.switcher.trigger").fetchSemanticsNode().layoutInfo.layoutDirection)

        compose.onNodeWithTag("locale.switcher.trigger").performScrollTo().performClick()
        compose.onNodeWithTag("locale.option.default").assertIsNotSelected().performClick()
        compose.waitUntil(10_000) { stored().let { it.language.isEmpty() && it.displayPreferences.countryCode.isEmpty() } }
        assertLocalizedUsername("")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("locale.switcher.trigger") and hasText(systemDefault, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun stored(): ClientPreferences = runBlocking { DataStoreSettings(context).preferences.first() }

    private fun choose(code: String, language: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("locale.switcher.trigger").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("locale.switcher.trigger").performScrollTo().performClick()
        compose.onNodeWithTag("locale.search").performTextInput(code)
        compose.onNodeWithTag("locale.option.$code").performClick()
        compose.waitUntil(10_000) { stored().let { it.language == language && it.displayPreferences.countryCode == code } }
        assertLocalizedUsername(language)
    }

    private fun localizedContext(languageChoice: String): Context {
        val resolved = AccountLanguageResolver.resolve(languageChoice, applicationLanguages(context)) ?: "en"
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(resolved)) }
        return context.createConfigurationContext(config)
    }

    private fun assertLocalizedUsername(language: String) {
        val label = localizedContext(language).getString(R.string.username)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("login.username").assertExists()
    }
}
