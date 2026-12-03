package ch.snapper.android.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.DataStoreSettings
import ch.snapper.android.MainActivity
import ch.snapper.android.R
import ch.snapper.android.applicationLanguages
import ch.snapper.android.data.SupportedLanguages
import ch.snapper.android.features.accountlanguage.AccountLanguageResolver
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class LanguagePickerIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private var originalLanguage = ""

    @Before fun isolateLanguage() {
        originalLanguage = runBlocking { DataStoreSettings(context).preferences.first().language }
        runBlocking { DataStoreSettings(context).setLanguage("") }
        compose.activityRule.scenario.recreate()
    }

    @After fun restoreLanguage() {
        runBlocking { DataStoreSettings(context).setLanguage(originalLanguage) }
    }

    @Test fun fullCatalogIsReachableWithoutHardcodedChipsAndSelectionsSurviveRecreation() {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("language.menu").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.onNodeWithText("Polski").assertDoesNotExist()
        compose.onNodeWithTag("language.menu").assertTextContains(localizedContext("").getString(R.string.system_default), substring = true)

        compose.onNodeWithTag("language.menu").performScrollTo().performClick()
        compose.onNodeWithTag("language.option.default").assertExists().assertIsSelected()
        compose.onNodeWithTag("language.option.de").assertIsNotSelected()
        SupportedLanguages.options.forEach { option ->
            compose.onNodeWithTag("language.option.${option.tag}").assertExists()
        }
        val lastOption = SupportedLanguages.options.last()
        compose.onNodeWithTag("language.option.${lastOption.tag}").performScrollTo().performClick()
        compose.waitUntil(10_000) { runBlocking { DataStoreSettings(context).preferences.first().language == lastOption.tag } }
        assertLocalizedUsername(lastOption.tag)
        compose.onNodeWithTag("language.menu").assertTextContains(lastOption.nativeName, substring = true)

        choose("de")
        assertLocalizedUsername("de")
        compose.onNodeWithTag("language.menu").assertTextContains(requireNotNull(SupportedLanguages.find("de")).nativeName, substring = true)
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.onNodeWithText("Polski").assertDoesNotExist()

        choose("fr")
        assertLocalizedUsername("fr")
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("fr")
        assertLanguage("fr")

        choose("zh-Hant")
        assertLocalizedUsername("zh-Hant")
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("zh-Hant")
        assertLanguage("zh-Hant")

        compose.onNodeWithTag("language.menu").performScrollTo().performClick()
        compose.onNodeWithTag("language.option.default").performScrollTo().performClick()
        compose.waitUntil(10_000) { runBlocking { DataStoreSettings(context).preferences.first().language.isEmpty() } }
        val systemDefault = localizedContext("").getString(R.string.system_default)
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("language.menu") and hasText(systemDefault, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("language.menu").assertTextContains(systemDefault, substring = true)
    }

    @Test fun arabicUsesReviewedResourcesAndMirrorsLayoutWithoutChipShortcuts() {
        choose("ar")
        assertLocalizedUsername("ar")
        compose.onNodeWithText("English").assertDoesNotExist()
        compose.onNodeWithText("Polski").assertDoesNotExist()
        compose.onNodeWithTag("language.menu").assertTextContains(requireNotNull(SupportedLanguages.find("ar")).nativeName, substring = true)
        assertEquals(LayoutDirection.Rtl, compose.onNodeWithTag("login.username").fetchSemanticsNode().layoutInfo.layoutDirection)
        assertEquals(LayoutDirection.Rtl, compose.onNodeWithTag("language.menu").fetchSemanticsNode().layoutInfo.layoutDirection)
        compose.activityRule.scenario.recreate()
        assertLocalizedUsername("ar")
        assertLanguage("ar")
        choose("en")
        assertLocalizedUsername("en")
        assertEquals(LayoutDirection.Ltr, compose.onNodeWithTag("login.username").fetchSemanticsNode().layoutInfo.layoutDirection)
    }

    private fun choose(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("language.menu").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("language.menu").performScrollTo().performClick()
        compose.onNodeWithTag("language.search").performTextInput(tag)
        compose.onNodeWithTag("language.option.$tag").performScrollTo().performClick()
        compose.waitUntil(10_000) { runBlocking { DataStoreSettings(context).preferences.first().language == tag } }
    }

    private fun localizedContext(languageChoice: String): Context {
        val resolved = AccountLanguageResolver.resolve(languageChoice, applicationLanguages(context)) ?: "en"
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(resolved)) }
        return context.createConfigurationContext(config)
    }

    private fun assertLocalizedUsername(tag: String) {
        val label = localizedContext(tag).getString(R.string.username)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("login.username").assertExists()
    }

    private fun assertLanguage(tag: String) {
        assertEquals(tag, runBlocking { DataStoreSettings(context).preferences.first().language })
    }
}
