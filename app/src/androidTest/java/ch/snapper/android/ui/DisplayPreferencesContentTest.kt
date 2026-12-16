package ch.snapper.android.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import ch.snapper.android.data.DisplayPreferences
import ch.snapper.android.data.FinancialColorPreference
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DisplayPreferencesContentTest : ComposeUiTest() {
    @get:Rule val compose = createComposeRule()

    @Test fun explicitConventionOverridesAutomaticAndCurrentSubtitleOnlyAppearsForAuto() {
        val state = mutableStateOf(DisplayPreferences(countryCode = "jp"))
        var changes = 0
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                FinancialColorContent(state.value, {
                    changes++; state.value = state.value.copy(financialColor = it)
                }, Locale.US)
            }
        }
        compose.onNodeWithTag("display.financial.auto").assertIsSelected()
        compose.onNodeWithTag("display.financial.effective").assertExists()
        compose.onNodeWithTag("display.financial.rising-green").performScrollTo().performClick()
        compose.onNodeWithTag("display.financial.rising-green").assertIsSelected()
        compose.onNodeWithTag("display.financial.effective").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(1, changes)
            assertEquals(FinancialColorPreference.RISING_GREEN, state.value.financialColor)
            assertEquals("jp", state.value.countryCode)
        }
    }
}
