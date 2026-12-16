package ch.snapper.android.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.DashboardSnapshot
import ch.snapper.android.data.DisplayCountries
import ch.snapper.android.data.LocaleSelection
import ch.snapper.android.data.UserDto
import ch.snapper.android.data.WalletDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SnapperAppTest : ComposeUiTest() {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun actions(
        login: (String, String) -> Unit = { _, _ -> },
        refresh: () -> Unit = {},
        selectWallet: (String?) -> Unit = {},
        selectLocale: (String) -> Unit = {},
        clearError: () -> Unit = {},
        saveBackend: (String) -> Unit = {},
    ) = AppActions(login, refresh, selectWallet, {}, saveBackend, selectLocale, clearError, { _, _, _ -> })

    @Test
    fun loginAdvancedKeepsUnsavedBackendDraftAcrossCollapse() {
        var saves = 0
        compose.setContent {
            SnapperTheme {
                SnapperApp(AppUiState(backendUrl = "https://snapper.example", isRestoring = false),
                    actions(saveBackend = { saves++ }))
            }
        }
        compose.onNodeWithTag("login.advanced").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.backend").performScrollTo().performTextReplacement("https://draft.example")
        compose.onNodeWithTag("login.advanced").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.backend").assertDoesNotExist()
        compose.onNodeWithTag("login.advanced").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.backend").performScrollTo().assertTextContains("https://draft.example")
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test
    fun loginBackendUrlStaysCollapsedUnderAdvancedUntilExpanded() {
        var saved: String? = null
        compose.setContent {
            SnapperTheme {
                SnapperApp(AppUiState(backendUrl = "https://snapper.example", isRestoring = false),
                    actions(saveBackend = { saved = it }))
            }
        }
        compose.onNodeWithTag("settings.backend").assertDoesNotExist()
        compose.onNodeWithTag("login.advanced").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.backend").performScrollTo().assertTextContains("https://snapper.example")
        compose.onNodeWithTag("settings.backend").performTextReplacement(" https://other.example ")
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.save)).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals("https://other.example", saved) }
        compose.onNodeWithTag("login.advanced").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("settings.backend").assertDoesNotExist()
    }

    @Test
    fun loginMasksPasswordAndSubmitsOnlyAfterBothFieldsAreEntered() {
        var credentials: Pair<String, String>? = null
        compose.setContent {
            SnapperTheme {
                SnapperApp(AppUiState(isRestoring = false), actions(login = { username, password ->
                    credentials = username to password
                }))
            }
        }
        compose.onNodeWithTag("login.signIn").assertIsNotEnabled()
        compose.onNodeWithTag("login.username").performTextInput(" trader ")
        compose.onNodeWithTag("login.signIn").assertIsNotEnabled()
        compose.onNodeWithTag("login.password").performTextInput("test-secret")
        compose.onNodeWithTag("login.password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithTag("login.signIn").assertIsEnabled().performScrollTo().performClick()
        compose.runOnIdle { assertEquals("trader" to "test-secret", credentials) }
    }

    @Test
    fun loginPasswordNodeIsMarkedPasswordAndNeverExposesTheRawText() {
        val typed = "synthetic-Pw-31x"
        compose.setContent {
            SnapperTheme { SnapperApp(AppUiState(isRestoring = false), actions()) }
        }
        compose.onNodeWithTag("login.password").performTextInput(typed)
        listOf(false, true).forEach { unmerged ->
            val config = compose.onNodeWithTag("login.password", useUnmergedTree = unmerged).fetchSemanticsNode().config
            assertTrue(config.contains(SemanticsProperties.Password))
            val editable = config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
            assertEquals("•".repeat(typed.length), editable)
            assertFalse(editable.contains(typed))
            config.getOrNull(SemanticsProperties.Text).orEmpty().forEach { assertFalse(it.text.contains(typed)) }
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().forEach { assertFalse(it.contains(typed)) }
            assertEquals(androidx.compose.ui.autofill.ContentType.Password, config.getOrNull(SemanticsProperties.ContentType))
        }
        assertEquals(
            androidx.compose.ui.autofill.ContentType.Username,
            compose.onNodeWithTag("login.username").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentType),
        )
    }

    @Test
    fun loginErrorDismissalClearsErrorWithoutSubmittingCredentials() {
        val state = mutableStateOf(AppUiState(isRestoring = false, error = UiError.INVALID_CREDENTIALS))
        var loginCalls = 0
        compose.setContent {
            SnapperTheme {
                SnapperApp(state.value, actions(login = { _, _ -> loginCalls++ },
                    clearError = { state.value = state.value.copy(error = null) }))
            }
        }
        compose.onNodeWithTag("error.action").performScrollTo().performClick()
        compose.onNodeWithTag("error.action").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, loginCalls) }
    }

    @Test
    fun dashboardErrorRetriesTheRequest() {
        var refreshCalls = 0
        val user = UserDto(username = "reader", role = "viewer")
        compose.setContent {
            SnapperTheme {
                SnapperApp(AppUiState(user = user, isRestoring = false, error = UiError.NETWORK),
                    actions(refresh = { refreshCalls++ }))
            }
        }
        compose.onNodeWithTag("error.action").performClick()
        compose.runOnIdle { assertEquals(1, refreshCalls) }
    }

    @Test
    fun walletSelectionPassesPublicIdWithoutAllWalletsOption() {
        val user = UserDto(username = "reader", role = "viewer", activeWalletPublicId = "wallet-one")
        val first = WalletDto(publicId = "wallet-one", label = "Practice", isPaper = true)
        val second = WalletDto(publicId = "wallet-two", label = "Live", isPaper = false)
        val snapshot = DashboardSnapshot(user, listOf(first, second), emptyList(), emptyList(), emptyList())
        val selected = mutableListOf<String?>()
        compose.setContent {
            SnapperTheme {
                SnapperApp(AppUiState(user = user, snapshot = snapshot, isRestoring = false),
                    actions(selectWallet = { selected.add(it) }))
            }
        }
        compose.onNodeWithTag("wallet.picker").performClick()
        compose.onNodeWithTag("wallet.all").assertDoesNotExist()
        compose.onNodeWithTag("wallet.wallet-one").assert(isSelected())
        compose.onNodeWithTag("wallet.wallet-two").assert(isNotSelected()).performClick()
        compose.runOnIdle { assertEquals(listOf("wallet-two"), selected) }
    }

    @Test
    fun permissionRevocationRemovesProtectedNavigation() {
        val user = UserDto(username = "reader", role = "viewer", effectivePermissions = listOf("read:positions"))
        val state = mutableStateOf(AppUiState(user = user, isRestoring = false))
        compose.setContent { SnapperTheme { SnapperApp(state.value, actions()) } }
        compose.tapNav("nav.positions")
        compose.onNodeWithTag("nav.orders").assertDoesNotExist()
        compose.onNodeWithTag("nav.alerts").assertDoesNotExist()
        compose.onNodeWithTag("home.entry.market").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(user = user.copy(effectivePermissions = emptyList())) }
        compose.onNodeWithTag("nav.positions").assertDoesNotExist()
        compose.onNodeWithTag("wallet.picker").assertExists()
    }

    @Test
    fun privacyPolicyOpensFromLoginAndAuthenticatedSettings() {
        val state = mutableStateOf(AppUiState(isRestoring = false))
        val opened = mutableListOf<String>()
        val handler = object : UriHandler {
            override fun openUri(uri: String) { opened.add(uri) }
        }
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides handler) {
                SnapperTheme { SnapperApp(state.value, actions()) }
            }
        }
        compose.onNodeWithTag("privacy.policy").performScrollTo().performClick()
        compose.runOnIdle { state.value = state.value.copy(user = UserDto("reader", "viewer")) }
        compose.tapNav("nav.settings")
        compose.onNodeWithTag("privacy.policy").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(List(2) { "https://snapper.ch/android-privacy-policy.html" }, opened)
        }
    }

    @Test
    fun settingsLocaleSwitcherOffersEveryLocaleInTheIosGridAndOneCombinedSelection() {
        val state = mutableStateOf(AppUiState(user = UserDto("reader", "viewer"), isRestoring = false))
        val selected = mutableListOf<String>()
        compose.setContent {
            SnapperTheme {
                SnapperApp(state.value, actions(selectLocale = {
                    selected += it
                    state.value = state.value.copy(language = LocaleSelection.languageOf(it),
                        displayPreferences = state.value.displayPreferences.copy(countryCode = it))
                }))
            }
        }
        compose.openTab("settings")
        compose.onNodeWithTag("locale.switcher.trigger").performScrollTo().performClick()
        compose.onNodeWithTag("locale.option.default").assertIsSelected()
        compose.onNodeWithTag("locale.option.de").assertIsNotSelected()
        LocaleSelection.gridOrder.forEach { compose.onNodeWithTag("locale.option.${it.code}").assertExists() }
        compose.onNodeWithTag("locale.search").performTextInput("Deutschland")
        compose.onNodeWithTag("locale.option.pl").assertDoesNotExist()
        compose.onNodeWithTag("locale.option.de").performClick()
        val germany = requireNotNull(DisplayCountries.find("de"))
        compose.onNodeWithTag("locale.switcher.trigger").assertTextContains(germany.nativeName, substring = true)
        compose.onNodeWithTag("locale.switcher.trigger").performScrollTo().performClick()
        compose.onNodeWithTag("locale.option.de").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("locale.option.default").assertIsNotSelected().performClick()
        compose.runOnIdle {
            assertEquals(listOf("de", ""), selected)
            assertEquals("", state.value.language)
        }
    }
}
