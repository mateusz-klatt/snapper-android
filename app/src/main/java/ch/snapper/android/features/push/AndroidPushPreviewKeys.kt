package ch.snapper.android.features.push

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate from session storage. Only Keystore-sealed binding keys enter the no-backup directory. */
internal class AndroidPushPreviewKeys(context: Context) : PushPreviewKeys {
    private val directory = context.noBackupFilesDir

    private fun file(bindingId: String): AtomicFile {
        require(UUID.fromString(bindingId).toString() == bindingId)
        return AtomicFile(File(directory, "push-preview-$bindingId"))
    }

    private fun wrappingKey(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null || !create) return existing
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    @Synchronized override fun create(bindingId: String): String? = runCatching {
        val existing = read(bindingId)
        val key = existing ?: ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        try {
            if (existing == null) {
                write(bindingId, key)
                val durable = requireNotNull(read(bindingId))
                try { check(durable.contentEquals(key)) } finally { durable.fill(0) }
            }
            Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        } finally {
            key.fill(0)
        }
    }.getOrNull()

    private fun write(bindingId: String, key: ByteArray) {
        val file = file(bindingId)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, requireNotNull(wrappingKey(create = true)))
        check(cipher.iv.size == NONCE_BYTES)
        cipher.updateAAD(bindingId.encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv + cipher.doFinal(key))
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    @Synchronized override fun read(bindingId: String): ByteArray? = runCatching {
        val file = file(bindingId)
        val sealed = ByteArray(NONCE_BYTES + KEY_BYTES + TAG_BYTES)
        file.openRead().use { input ->
            java.io.DataInputStream(input).readFully(sealed)
            if (input.read() != -1) return null
        }
        val wrappingKey = wrappingKey(create = false) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, sealed, 0, NONCE_BYTES))
        cipher.updateAAD(bindingId.encodeToByteArray())
        cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
    }.getOrNull()

    @Synchronized override fun drop(bindingId: String) {
        val file = file(bindingId)
        file.delete()
        val path = file.baseFile.path
        check(listOf(path, "$path.new", "$path.bak").none { File(it).exists() })
    }

    private companion object {
        const val KEY_ALIAS = "snapper-notification-preview-storage"
        const val KEY_BYTES = 32
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
    }
}
