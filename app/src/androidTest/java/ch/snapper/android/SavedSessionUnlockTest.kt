package ch.snapper.android

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import ch.snapper.android.data.EncryptedCookieStorage
import ch.snapper.android.data.OriginPolicy
import ch.snapper.android.data.SavedSessionLockedException
import ch.snapper.android.ui.DeviceUnlockRule
import ch.snapper.android.ui.pinKeyCodes
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Opens the app on a saved session whose key is locked, and answers the system prompt.
 *
 * The app's key stays usable for 300 seconds after an authentication. These tests replace it with one that locks again
 * after [WINDOW_SECONDS], so a locked session needs no five-minute wait. No server may answer at the default debug
 * address. Without a known test PIN they are skipped and touch nothing the app has saved.
 */
@SdkSuppress(minSdkVersion = 30)
class SavedSessionUnlockTest {
    @get:Rule val deviceUnlock = DeviceUnlockRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val pin = InstrumentationRegistry.getArguments().getString("snapperTestDevicePin")
    private lateinit var storage: EncryptedCookieStorage
    private lateinit var savedFile: File
    private lateinit var savedBytes: ByteArray

    @Before fun saveLockedSession() {
        assumeTrue("Needs a disposable device with a known PIN", pin != null)
        storage = EncryptedCookieStorage(context, OriginPolicy.validate(BuildConfig.DEFAULT_BACKEND_URL, true))
        storage.write(emptyList())
        val otherKeys = aliases()
        val otherFiles = files()
        storage.write(COOKIES)
        replaceKey((aliases() - otherKeys).single())
        storage.write(COOKIES)
        savedFile = (files() - otherFiles).single()
        savedBytes = savedFile.readBytes()
        SystemClock.sleep((WINDOW_SECONDS + 1) * 1_000L)
    }

    @After fun forgetSession() {
        if (::storage.isInitialized) storage.write(emptyList())
    }

    @Test fun theDevicePinUnlocksTheSavedSession() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitPrompt()
            assertTrue(scenario.state().restorePending)
            enterPin(scenario)
            assertEquals(COOKIES, storage.read())
            await("the restore to end") { !scenario.state().isLoading }
            assertTrue("The app did not load the session", scenario.state().restorePending)
        }
    }

    @Test fun cancellingThePromptOpensTheLoginAndKeepsTheSavedSession() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitPrompt()
            pressKey(KeyEvent.KEYCODE_BACK)
            await("the prompt to close") { scenario.state().savedSessionUnlockRequest == null }
            assertLoginWithSavedSession(scenario.state())
        }
    }

    /** Android Keystore guards the session, not the prompt: a success that never happened opens nothing. */
    @Test fun aClaimedSuccessWithoutThePinLeavesTheSessionLocked() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitPrompt()
            assertThrows(SavedSessionLockedException::class.java) { storage.read() }
            scenario.onActivity {
                val model = ViewModelProvider(it)[SnapperViewModel::class.java]
                model.completeSavedSessionUnlock(requireNotNull(model.state.value.savedSessionUnlockRequest), true)
            }
            await("the restore to end") { !scenario.state().isLoading }
            assertLoginWithSavedSession(scenario.state())
            assertThrows(SavedSessionLockedException::class.java) { storage.read() }
        }
    }

    private fun assertLoginWithSavedSession(state: AppUiState) {
        assertNull(state.savedSessionUnlockRequest)
        assertFalse(state.restorePending)
        assertFalse(state.isRestoring)
        assertNull(state.user)
        assertArrayEquals(savedBytes, savedFile.readBytes())
    }

    private fun aliases(): Set<String> =
        KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }.aliases().toList().toSet()

    private fun replaceKey(alias: String) {
        val parameters = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(
                WINDOW_SECONDS, KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG,
            )
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEY_STORE)
            .apply { initialize(parameters) }.generateKeyPair()
    }

    private fun files(): Set<File> = context.noBackupFilesDir.listFiles().orEmpty().toSet()

    private fun ActivityScenario<MainActivity>.state(): AppUiState {
        lateinit var current: AppUiState
        onActivity { current = ViewModelProvider(it)[SnapperViewModel::class.java].state.value }
        return current
    }

    private fun awaitPrompt() = await("the system prompt") {
        instrumentation.uiAutomation.rootInActiveWindow?.packageName == "com.android.systemui"
    }

    /** The prompt can drop keys while it opens, so an unanswered PIN is typed again. */
    private fun enterPin(scenario: ActivityScenario<MainActivity>) {
        val keys = pinKeyCodes(requireNotNull(pin))
        repeat(PIN_ATTEMPTS) {
            keys.forEach(::pressKey)
            pressKey(KeyEvent.KEYCODE_ENTER)
            if (settles(PIN_TIMEOUT_MS) { scenario.state().savedSessionUnlockRequest == null }) return
        }
        error("The system prompt did not accept the test device credential")
    }

    private fun pressKey(keyCode: Int) {
        val downTime = SystemClock.uptimeMillis()
        listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { action ->
            val event = KeyEvent(
                downTime, SystemClock.uptimeMillis(), action, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
            )
            check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "Key injection was rejected" }
        }
    }

    private fun await(what: String, condition: () -> Boolean) =
        check(settles(TIMEOUT_MS, condition)) { "Timed out waiting for $what" }

    private fun settles(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(100L)
        }
        return condition()
    }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val WINDOW_SECONDS = 10
        const val PIN_ATTEMPTS = 3
        const val PIN_TIMEOUT_MS = 5_000L
        const val TIMEOUT_MS = 20_000L
        val COOKIES = listOf("refresh_token=saved-session; expires=Fri, 31 Dec 2100 23:59:59 GMT; path=/; httponly")
    }
}
