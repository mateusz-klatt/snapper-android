package ch.snapper.android.ui

import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Ensures the disposable test device is awake and past its keyguard before a Compose rule
 * launches an Activity, using the `snapperTestDevicePin` instrumentation argument when locked.
 *
 * The PIN is typed as injected key events, never as a shell argument, so it cannot leak into
 * exception text or the uploaded test reports. The first failure to unlock is remembered for the
 * whole instrumentation process, and every later Compose test fails fast instead of waiting again.
 */
class DeviceUnlockRule(private val budget: UnlockBudget = UnlockBudget.process) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            budget.attempt { ensureDeviceUnlocked() }
            base.evaluate()
        }
    }

    private fun ensureDeviceUnlocked() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val keyguard = requireNotNull(context.getSystemService(KeyguardManager::class.java))
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        if (power.isInteractive && !keyguard.isKeyguardLocked) return

        val pinKeys = InstrumentationRegistry.getArguments().getString("snapperTestDevicePin")?.let(::pinKeyCodes)
        val uiAutomation = instrumentation.uiAutomation
        fun shell(command: String) {
            val descriptor = uiAutomation.executeShellCommand("timeout 10 $command")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        fun pressKey(keyCode: Int) {
            val downTime = SystemClock.uptimeMillis()
            listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach { action ->
                val event = KeyEvent(
                    downTime, SystemClock.uptimeMillis(), action, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
                )
                check(uiAutomation.injectInputEvent(event, true)) { "Key injection was rejected" }
            }
        }

        val deadlineMs = SystemClock.elapsedRealtime() + UNLOCK_BUDGET_MS
        var pinAttempts = 0
        var nextPinAttemptMs = 0L
        while (SystemClock.elapsedRealtime() < deadlineMs) {
            if (power.isInteractive && !keyguard.isKeyguardLocked) return
            if (!power.isInteractive) shell("input keyevent KEYCODE_WAKEUP")
            val now = SystemClock.elapsedRealtime()
            if (keyguard.isKeyguardLocked && now >= nextPinAttemptMs) {
                shell("wm dismiss-keyguard")
                SystemClock.sleep(750L)
                if (keyguard.isKeyguardLocked && pinKeys != null && pinAttempts < 3) {
                    pinKeys.forEach { pressKey(it) }
                    pressKey(KeyEvent.KEYCODE_ENTER)
                    pinAttempts++
                    nextPinAttemptMs = SystemClock.elapsedRealtime() + 3_000L
                } else {
                    nextPinAttemptMs = SystemClock.elapsedRealtime() + 1_000L
                }
                continue
            }
            SystemClock.sleep(250L)
        }
        check(power.isInteractive && !keyguard.isKeyguardLocked) {
            "Test device did not unlock before Compose test (isInteractive=${power.isInteractive}, isKeyguardLocked=${keyguard.isKeyguardLocked})"
        }
    }

    private companion object {
        const val UNLOCK_BUDGET_MS = 20_000L
    }
}

/**
 * Maps a numeric device PIN to the key codes that type it, rejecting anything that is not 4 to 16
 * digits. The error message never contains the PIN.
 */
internal fun pinKeyCodes(pin: String): IntArray {
    require(pin.matches(Regex("[0-9]{4,16}"))) { "Invalid test device PIN instrumentation argument" }
    return IntArray(pin.length) { KeyEvent.KEYCODE_0 + (pin[it] - '0') }
}

/**
 * Remembers the first failed unlock so that a device that never unlocks costs one unlock budget
 * per instrumentation process, not one per Compose test.
 *
 * Any [Exception] counts as a failure, including the IOException a blocking shell read can throw.
 * Only a sanitized cause is kept: the exception class and a bounded message with every run of four
 * or more digits redacted. The first failure is rethrown as a new IllegalStateException built from
 * that description, with the original stack frames but no cause, so neither the first nor any later
 * failure message that JUnit reports can carry a PIN.
 */
class UnlockBudget {
    @Volatile private var failure: String? = null

    /** Runs [unlock] unless an earlier unlock failed, in which case it fails fast with that cause. */
    fun attempt(unlock: () -> Unit) {
        failure?.let { cause ->
            throw IllegalStateException("Skipping unlock: an earlier Compose test in this process could not unlock the device ($cause)")
        }
        try {
            unlock()
        } catch (error: Exception) {
            val cause = sanitizedCause(error)
            failure = cause
            throw IllegalStateException("Could not unlock the device ($cause)").apply { stackTrace = error.stackTrace }
        }
    }

    companion object {
        /** The budget shared by every Compose test in this instrumentation process. */
        val process = UnlockBudget()
    }
}

/**
 * Describes [error] by class and message only, with digit runs of four or more redacted, whitespace
 * collapsed and the message capped at 200 characters. The raw exception is never retained.
 */
internal fun sanitizedCause(error: Exception): String {
    val message = error.message.orEmpty()
        .replace(Regex("[0-9]{4,}"), "<redacted>")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(200)
    return if (message.isEmpty()) error.javaClass.name else "${error.javaClass.name}: $message"
}

/**
 * Base class for Compose UI tests so [DeviceUnlockRule] runs outside each test's Compose rule.
 */
abstract class ComposeUiTest {
    @get:Rule(order = -1000)
    val deviceUnlock = DeviceUnlockRule()
}
