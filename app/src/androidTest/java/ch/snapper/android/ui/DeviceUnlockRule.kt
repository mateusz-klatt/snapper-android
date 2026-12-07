package ch.snapper.android.ui

import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Ensures the disposable test device is awake and past its keyguard before a Compose rule
 * launches an Activity, using the `snapperTestDevicePin` instrumentation argument when locked.
 */
class DeviceUnlockRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            ensureDeviceUnlocked()
            base.evaluate()
        }
    }

    private fun ensureDeviceUnlocked() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val keyguard = requireNotNull(context.getSystemService(KeyguardManager::class.java))
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        if (power.isInteractive && !keyguard.isKeyguardLocked) return

        val pin = InstrumentationRegistry.getArguments().getString("snapperTestDevicePin")?.also {
            require(it.matches(Regex("[0-9]{4,16}"))) { "Invalid snapperTestDevicePin instrumentation argument" }
        }
        val uiAutomation = instrumentation.uiAutomation
        fun shell(command: String) {
            val descriptor = uiAutomation.executeShellCommand("timeout 10 $command")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }

        val deadlineMs = SystemClock.elapsedRealtime() + 20_000L
        var pinAttempts = 0
        var nextPinAttemptMs = 0L
        while (SystemClock.elapsedRealtime() < deadlineMs) {
            if (power.isInteractive && !keyguard.isKeyguardLocked) return
            if (!power.isInteractive) {
                shell("input keyevent KEYCODE_WAKEUP")
            } else if (keyguard.isKeyguardLocked) {
                val now = SystemClock.elapsedRealtime()
                if (now >= nextPinAttemptMs) {
                    shell("wm dismiss-keyguard")
                    SystemClock.sleep(750L)
                    if (keyguard.isKeyguardLocked && pin != null && pinAttempts < 3) {
                        shell("input text $pin")
                        shell("input keyevent KEYCODE_ENTER")
                        pinAttempts++
                        nextPinAttemptMs = SystemClock.elapsedRealtime() + 3_000L
                    } else {
                        nextPinAttemptMs = SystemClock.elapsedRealtime() + 1_000L
                    }
                    continue
                }
            }
            SystemClock.sleep(250L)
        }
        check(power.isInteractive && !keyguard.isKeyguardLocked) {
            "Test device did not unlock before Compose test (isInteractive=${power.isInteractive}, isKeyguardLocked=${keyguard.isKeyguardLocked})"
        }
    }
}

/**
 * Base class for Compose UI tests so [DeviceUnlockRule] runs outside each test's Compose rule.
 */
abstract class ComposeUiTest {
    @get:Rule(order = -1000)
    val deviceUnlock = DeviceUnlockRule()
}
