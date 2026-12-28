package ch.snapper.android.data

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Saves rotated cookies with a public key while keeping the private key behind device authentication. */
internal class AndroidSessionEnvelopeEncryption(private val context: Context, private val alias: String) : CookieEncryption {
    private val random = SecureRandom()

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    private fun available(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun publicKey(): PublicKey {
        val storedKey = keyStore().getCertificate(alias)?.publicKey ?: generateKey()
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(storedKey.encoded))
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun generateKey(): PublicKey {
        val parameters = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(RSA_BITS)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(300, KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG)
        if (Build.VERSION.SDK_INT >= 35) parameters.setUnlockedDeviceRequired(true)
        return KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEY_STORE).apply {
            initialize(parameters.build())
        }.generateKeyPair().public
    }

    override fun encrypt(plaintext: ByteArray): ByteArray? {
        if (!available()) return null
        val wrap = Cipher.getInstance(RSA_OAEP).apply {
            init(Cipher.ENCRYPT_MODE, publicKey(), OAEP)
        }
        val dataKey = ByteArray(AES_KEY_BYTES).also(random::nextBytes)
        val nonce = ByteArray(GCM_NONCE_BYTES).also(random::nextBytes)
        return try {
            val wrappedKey = wrap.doFinal(dataKey)
            check(wrappedKey.size == WRAPPED_KEY_BYTES)
            val payload = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonce))
                updateAAD(wrappedKey)
            }
            wrappedKey + nonce + payload.doFinal(plaintext)
        } finally {
            dataKey.fill(0)
        }
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray? {
        if (!available()) return null
        require(ciphertext.size >= PAYLOAD_OFFSET + GCM_TAG_BITS / 8) { "Truncated saved session envelope" }
        val privateKey = keyStore().getKey(alias, null) as? PrivateKey ?: return null
        val wrappedKey = ciphertext.copyOfRange(0, WRAPPED_KEY_BYTES)
        val unwrap = Cipher.getInstance(RSA_OAEP).apply {
            init(Cipher.DECRYPT_MODE, privateKey, OAEP)
        }
        val dataKey = unwrap.doFinal(wrappedKey)
        return try {
            require(dataKey.size == AES_KEY_BYTES) { "Invalid saved session envelope key length" }
            val nonce = GCMParameterSpec(GCM_TAG_BITS, ciphertext, WRAPPED_KEY_BYTES, GCM_NONCE_BYTES)
            val payload = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(dataKey, "AES"), nonce)
                updateAAD(wrappedKey)
            }
            payload.doFinal(ciphertext, PAYLOAD_OFFSET, ciphertext.size - PAYLOAD_OFFSET)
        } finally {
            dataKey.fill(0)
        }
    }

    override fun clear() { keyStore().deleteEntry(alias) }

    private companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val RSA_OAEP = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        const val RSA_BITS = 2048
        const val WRAPPED_KEY_BYTES = RSA_BITS / 8
        const val AES_KEY_BYTES = 32
        const val GCM_NONCE_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val PAYLOAD_OFFSET = WRAPPED_KEY_BYTES + GCM_NONCE_BYTES

        // Android Keystore uses SHA-1 for MGF1 by default. Match it explicitly in the public-key provider.
        val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}
