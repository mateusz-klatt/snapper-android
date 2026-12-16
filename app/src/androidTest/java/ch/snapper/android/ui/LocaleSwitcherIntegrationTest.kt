package ch.snapper.android.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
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
class LocaleSwitcherIntegrationTest : ComposeUiTest() {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private var original = ch.snapper.android.ClientPreferences(null)

    @Before fun isolateLocale() {
        original = runBlocking { DataStoreSettings(context).preferences.first() }
        runBlocking { DataStoreSettings(context).setLocale("") }
        compose.activityRule.scenario.recreate()
    }

    @After fun restoreLocale() {
        runBlocking { DataStoreSettings(context).restoreLocale(original) }
    }

    @Test fun oneChoiceSetsLanguageRegionAndDirectionAndSurvivesRecreation() {
        val systemDefault = localizedContext("").getString(R.string.system_default)
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("locale.switcher.trigger").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("locale.switcher.trigger").assertTextContains(systemDefault, substring = true)
        assertTriggerAnnounces(systemDefault)

        choose("de", "de")
        val germany = requireNotNull(DisplayCountries.find("de")).nativeName
        compose.onNodeWithTag("locale.switcher.trigger").assertTextContains(germany, substring = true)
        assertTriggerAnnounces(germany)
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("de")
        assertEquals("de", stored().displayPreferences.countryCode)

        choose("hk", "zh-Hant")
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("zh-Hant")
        assertEquals("zh-Hant", stored().language)

        choose("ae", "ar")
        assertDirection(LayoutDirection.Rtl)
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("ar")
        assertDirection(LayoutDirection.Rtl)

        choose("us", "en")
        assertDirection(LayoutDirection.Ltr)

        compose.onNodeWithTag("locale.switcher.trigger").performScrollTo().performClick()
        compose.onNodeWithTag("locale.option.default").assertIsNotSelected().performClick()
        compose.waitUntil(10_000) { stored().let { it.language.isEmpty() && it.displayPreferences.countryCode.isEmpty() } }
        assertLocalizedUsername("")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("locale.switcher.trigger") and hasText(systemDefault, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertTriggerAnnounces(name: String) {
        compose.onNodeWithTag("locale.switcher.trigger")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, name))
    }

    private fun assertDirection(direction: LayoutDirection) {
        listOf("login.username", "locale.switcher.trigger").forEach {
            assertEquals(direction, compose.onNodeWithTag(it).fetchSemanticsNode().layoutInfo.layoutDirection)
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
