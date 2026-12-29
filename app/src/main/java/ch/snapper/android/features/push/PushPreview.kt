package ch.snapper.android.features.push

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
class PushPreview(val title: String, val body: String)

interface PushPreviewKeys {
    fun create(bindingId: String): String?
    fun read(bindingId: String): ByteArray?
    fun drop(bindingId: String)
}

internal object NoPushPreviewKeys : PushPreviewKeys {
    override fun create(bindingId: String): String? = null
    override fun read(bindingId: String): ByteArray? = null
    override fun drop(bindingId: String) = Unit
}

/** v2 authenticates the complete wire identity before exposing either localized string. */
internal object PushPreviewCodec {
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val aadFields = listOf("type", "schema_version", "configuration_id", "binding_id",
        "registration_public_id", "alert_public_id", "expires_at")
    private val base64Url = Regex("[A-Za-z0-9_-]+")

    fun open(data: Map<String, String>, encoded: String, keys: PushPreviewKeys): PushPreview? = runCatching {
        if (encoded.length !in 39..4096 || !base64Url.matches(encoded)) return null
        val sealed = Base64.getUrlDecoder().decode(encoded)
        if (sealed.size <= NONCE_BYTES + TAG_BITS / Byte.SIZE_BITS) return null
        val key = keys.read(data.getValue("binding_id")) ?: return null
        val plain = try {
            if (key.size != 32) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_BYTES))
            val aad = aadFields.joinToString("\n") { data.getValue(it) }.encodeToByteArray()
            cipher.updateAAD(aad)
            cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
        } finally {
            key.fill(0)
        }
        try {
            Json.decodeFromString<PushPreview>(plain.decodeToString(throwOnInvalidSequence = true))
        } finally {
            plain.fill(0)
        }
    }.getOrNull()
}
