package ch.snapper.android.features.push

import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** The wire protocol needs the shared secret once for registration. Subsequent use stays in Keystore. */
internal class AndroidPushPreviewKeys : PushPreviewKeys {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun alias(bindingId: String): String {
        require(UUID.fromString(bindingId).toString() == bindingId)
        return ALIAS_PREFIX + bindingId
    }

    override fun create(bindingId: String): String {
        val store = store()
        val alias = alias(bindingId)
        check(!store.containsAlias(alias))
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val protection = KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            store.setEntry(alias, KeyStore.SecretKeyEntry(SecretKeySpec(key, "AES")), protection)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(key)
        } finally {
            key.fill(0)
        }
    }

    override fun load(bindingId: String): SecretKey? = store().getKey(alias(bindingId), null) as? SecretKey

    override fun retain(bindingIds: Set<String>) {
        val store = store()
        val retained = bindingIds.mapTo(mutableSetOf(), ::alias)
        store.aliases().toList().filter { it.startsWith(ALIAS_PREFIX) && it !in retained }.forEach(store::deleteEntry)
    }

    override fun drop(bindingId: String) {
        store().deleteEntry(alias(bindingId))
    }

    private companion object {
        const val ALIAS_PREFIX = "snapper-notification-preview/"
    }
}
