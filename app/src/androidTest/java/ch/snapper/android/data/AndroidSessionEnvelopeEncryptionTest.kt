package ch.snapper.android.data

import android.app.KeyguardManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyFactory
import java.security.KeyStore
import java.util.UUID
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidSessionEnvelopeEncryptionTest {
    @Test fun envelopeWritesBeforeVerificationAndPrivateKeyRequiresRecentAuthentication() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val alias = "snapper.test.session-envelope.${UUID.randomUUID()}"
        val encryption = AndroidSessionEnvelopeEncryption(context, alias)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val plaintext = ByteArray(4096) { it.toByte() }
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !context.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
                assertNull(encryption.encrypt(plaintext))
                assertNull(encryption.decrypt(plaintext))
                assertNull(store.getKey(alias, null))
                return
            }

            val saved = requireNotNull(encryption.encrypt(plaintext))
            assertFalse(saved.contentEquals(requireNotNull(encryption.encrypt(plaintext))))
            val privateKey = store.getKey(alias, null)
            val keyInfo = KeyFactory.getInstance("RSA", "AndroidKeyStore").getKeySpec(privateKey, KeyInfo::class.java)
            assertTrue(keyInfo.isUserAuthenticationRequired)
            assertEquals(300, keyInfo.userAuthenticationValidityDurationSeconds)
            assertEquals(KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG, keyInfo.userAuthenticationType)
            assertThrows(IllegalArgumentException::class.java) { encryption.decrypt(saved.copyOf(12)) }

            val pin = InstrumentationRegistry.getArguments().getString("snapperTestDevicePin")
            if (pin != null) {
                require(pin.matches(Regex("[0-9]{4,16}")))
                val command = instrumentation.uiAutomation.executeShellCommand("timeout 10 locksettings verify --old $pin")
                val output = ParcelFileDescriptor.AutoCloseInputStream(command).bufferedReader().use { it.readText() }
                check(output.contains("verified successfully")) { "Disposable test device credential verification failed" }
            }

            val restored = try {
                encryption.decrypt(saved)
            } catch (locked: UserNotAuthenticatedException) {
                if (pin != null) throw locked
                null
            }
            if (restored != null) {
                assertArrayEquals(plaintext, restored)
                val damaged = saved.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
                assertThrows(AEADBadTagException::class.java) { encryption.decrypt(damaged) }
            } else {
                assertNull(pin)
            }

            encryption.clear()
            assertNull(encryption.decrypt(saved))
            assertNull(store.getKey(alias, null))
        } finally {
            encryption.clear()
        }
    }
}
