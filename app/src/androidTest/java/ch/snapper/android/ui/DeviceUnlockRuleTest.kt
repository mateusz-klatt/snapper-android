package ch.snapper.android.ui

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceUnlockRuleTest {
    @Test fun pinKeyCodesTypesEveryDigitAsItsKeyCode() {
        val expected = intArrayOf(
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4,
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_9,
        )
        assertArrayEquals(expected, pinKeyCodes("0123456789"))
    }

    @Test fun pinKeyCodesRejectsInvalidPinsWithoutEchoingThem() {
        listOf("", "123", "12345678901234567", "12a456", "12 456").forEach { pin ->
            val error = assertThrows(IllegalArgumentException::class.java) { pinKeyCodes(pin) }
            if (pin.isNotEmpty()) assertFalse(pin, error.message.orEmpty().contains(pin))
        }
    }

    @Test fun unlockBudgetFailsFastAfterTheFirstFailure() {
        val budget = UnlockBudget()
        var attempts = 0
        budget.attempt { attempts++ }
        val first = assertThrows(IllegalStateException::class.java) {
            budget.attempt {
                attempts++
                error("did not unlock")
            }
        }
        assertEquals("did not unlock", first.message)
        val later = assertThrows(IllegalStateException::class.java) { budget.attempt { attempts++ } }
        assertTrue(later.message.orEmpty().contains("did not unlock"))
        assertEquals(2, attempts)
    }
}
