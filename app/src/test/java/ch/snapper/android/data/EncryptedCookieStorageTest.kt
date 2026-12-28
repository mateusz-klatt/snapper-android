package ch.snapper.android.data

import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EncryptedCookieStorageTest {
    @get:Rule val directory = TemporaryFolder()

    private class TestEncryption : CookieEncryption {
        private var key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        var available = true
        var locked = false
        var failWrite = false
        var cleared = false
        override fun encrypt(plaintext: ByteArray): ByteArray? {
            if (!available) return null
            if (failWrite) throw GeneralSecurityException("Encryption is unavailable")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(plaintext)
        }
        override fun decrypt(ciphertext: ByteArray): ByteArray? {
            if (!available) return null
            if (locked) throw SavedSessionLockedException()
            require(ciphertext.size > 12)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext.copyOfRange(0, 12)))
            return cipher.doFinal(ciphertext.copyOfRange(12, ciphertext.size))
        }
        override fun clear() {
            cleared = true
            key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        }
    }

    @Test fun encryptedSessionRestoresAndLogoutMakesCapturedCiphertextUnusable() {
        val file = File(directory.root, "session.bin")
        val encryption = TestEncryption()
        val storage = EncryptedCookieStorage(file, encryption)
        val cookies = listOf("refresh_token=private-secret; Path=/; Max-Age=3600")
        storage.write(cookies)
        val captured = file.readBytes()
        assertFalse(captured.decodeToString().contains("private-secret"))
        assertEquals(cookies, EncryptedCookieStorage(file, encryption).read())
        storage.write(emptyList())
        assertTrue(encryption.cleared)
        assertFalse(file.exists())
        file.writeBytes(captured)
        assertTrue(storage.read().isEmpty())
        assertFalse(file.exists())
    }

    @Test fun rotationPersistsWhileLockedAndUnlockRestoresTheNewestSession() {
        val file = File(directory.root, "session.bin")
        val encryption = TestEncryption()
        val storage = EncryptedCookieStorage(file, encryption)
        storage.write(listOf("refresh_token=old"))
        encryption.locked = true
        storage.write(listOf("refresh_token=new"))
        val saved = file.readBytes().toList()
        assertThrows(SavedSessionLockedException::class.java) { storage.read() }
        assertFalse(encryption.cleared)
        assertEquals(saved, file.readBytes().toList())
        encryption.locked = false
        assertEquals(listOf("refresh_token=new"), storage.read())
    }

    @Test fun legacySessionSurvivesALockedReadAndFailedReplacement() {
        val legacyFile = File(directory.root, "v2.bin")
        val legacyEncryption = TestEncryption()
        val legacy = EncryptedCookieStorage(legacyFile, legacyEncryption)
        val encryption = TestEncryption()
        val file = File(directory.root, "v3.bin")
        val storage = EncryptedCookieStorage(file, encryption, legacy)
        legacy.write(listOf("refresh_token=old"))

        legacyEncryption.locked = true
        assertThrows(SavedSessionLockedException::class.java) { storage.read() }
        legacyEncryption.locked = false
        assertEquals(listOf("refresh_token=old"), storage.read())
        encryption.failWrite = true
        assertThrows(IOException::class.java) { storage.write(listOf("refresh_token=new")) }
        assertFalse(file.exists())
        assertEquals(listOf("refresh_token=old"), storage.read())

        encryption.failWrite = false
        storage.write(listOf("refresh_token=new"))
        assertEquals(listOf("refresh_token=new"), storage.read())
        assertTrue(legacyEncryption.cleared)
        assertFalse(legacyFile.exists())
    }

    @Test fun logoutRevokesV2EvenBeforeMigrating() {
        val legacyFile = File(directory.root, "v2.bin")
        val legacyEncryption = TestEncryption()
        val legacy = EncryptedCookieStorage(legacyFile, legacyEncryption)
        val storage = EncryptedCookieStorage(File(directory.root, "v3.bin"), TestEncryption(), legacy)
        legacy.write(listOf("refresh_token=old"))
        legacyEncryption.locked = true

        storage.write(emptyList())

        assertTrue(legacyEncryption.cleared)
        assertFalse(legacyFile.exists())
    }

    @Test fun unavailableAuthenticationDoesNotCreatePersistentCredentials() {
        val file = File(directory.root, "session.bin")
        val encryption = TestEncryption().apply { available = false }
        val storage = EncryptedCookieStorage(file, encryption)
        storage.write(listOf("refresh_token=secret"))
        assertTrue(storage.read().isEmpty())
        assertFalse(file.exists())
        assertTrue(encryption.cleared)
    }

    @Test fun corruptSessionIsErasedAndCanBeReplaced() {
        val file = File(directory.root, "session.bin")
        val encryption = TestEncryption()
        val storage = EncryptedCookieStorage(file, encryption)
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(storage.read().isEmpty())
        assertFalse(file.exists())
        storage.write(listOf("refresh_token=new"))
        assertEquals(listOf("refresh_token=new"), storage.read())
    }

    @Test fun failedFileRemovalStillRevokesTheEncryptionKeyFirst() {
        val file = directory.newFolder("nonempty")
        File(file, "child").writeText("obstruction")
        val encryption = TestEncryption()
        val captured = encryption.encrypt("private-cookie".encodeToByteArray())!!
        val storage = EncryptedCookieStorage(file, encryption)
        assertThrows(IOException::class.java) { storage.write(emptyList()) }
        assertTrue(encryption.cleared)
        assertThrows(GeneralSecurityException::class.java) { encryption.decrypt(captured) }
    }
}
