package ch.snapper.android.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class PendingPhase { SENDING, UNKNOWN }

/**
 * The write-ahead record of one create intent, one per backend and identity. It holds the exact payload that was sent,
 * so a retry replays it byte for byte under the same idempotency key, and the scope it was reviewed in, so a retry is
 * only offered in that scope.
 */
@Serializable
data class PendingOrderRecord(
    val schema: Int = 1,
    val backend: String,
    val identity: String,
    val username: String,
    val delegate: String?,
    val desk: String?,
    val wallet: String,
    val walletLabel: String,
    val permissions: List<String>,
    val idempotencyKey: String,
    val payload: String,
    val payloadSha256: String,
    val phase: PendingPhase,
    val createdAtMillis: Long,
    val attempts: Int = 0,
    val alreadySubmitted: Boolean = false,
) {
    val namespace: String get() = namespace(backend, identity)
    val scope: OrderScope get() = OrderScope(identity, username, wallet, permissions.toSet(), desk, delegate)

    /** The persisted payload, only when it still matches its hash, key and wallet and re-encodes to the same bytes. */
    fun verifiedBody(): CreateOrderPayload? = runCatching {
        if (sha256(payload) != payloadSha256) return null
        val body = json.decodeFromString<CreateOrderPayload>(payload)
        body.takeIf { it.idempotencyKey == idempotencyKey && it.walletPublicId == wallet && json.encodeToString(it) == payload }
    }.getOrNull()

    companion object {
        private val json = Json { encodeDefaults = true }

        fun namespace(backend: String, identity: String): String = "$backend|$identity"

        fun create(backend: String, scope: OrderScope, walletLabel: String, body: CreateOrderPayload, now: Long): PendingOrderRecord {
            val payload = json.encodeToString(body)
            return PendingOrderRecord(
                backend = backend, identity = scope.publicId, username = scope.username, delegate = scope.delegatePublicId,
                desk = scope.primaryOperatorPublicId, wallet = body.walletPublicId, walletLabel = walletLabel,
                permissions = scope.effectivePermissions.sorted(), idempotencyKey = body.idempotencyKey, payload = payload,
                payloadSha256 = sha256(payload), phase = PendingPhase.SENDING, createdAtMillis = now,
            )
        }

        internal fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** A loaded slot: the record, or [unreadable] when a file exists but fails decryption, binding or parsing. */
data class PendingLoad(val record: PendingOrderRecord?, val unreadable: Boolean = false)

/** Durable create intents. [save] must not return before the record is durable; it throws when it cannot be. */
interface PendingOrderStore {
    fun load(namespace: String): PendingLoad
    fun save(record: PendingOrderRecord)
    fun delete(namespace: String)
}

class MemoryPendingOrderStore : PendingOrderStore {
    private val records = mutableMapOf<String, PendingOrderRecord>()
    override fun load(namespace: String): PendingLoad = synchronized(records) { PendingLoad(records[namespace]) }
    override fun save(record: PendingOrderRecord) { synchronized(records) { records[record.namespace] = record } }
    override fun delete(namespace: String) { synchronized(records) { records.remove(namespace) } }
}

/** Authenticated encryption bound to [aad]. Implementations never log plaintext or key material. */
interface PendingCipher {
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray, aad: ByteArray): ByteArray
}

/** AES-256-GCM: the 12-byte IV followed by the ciphertext and tag. */
open class AesGcmPendingCipher(private val key: () -> SecretKey) : PendingCipher {
    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        return cipher.iv + cipher.doFinal(plaintext)
    }

    override fun decrypt(ciphertext: ByteArray, aad: ByteArray): ByteArray {
        require(ciphertext.size > 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, ciphertext.copyOfRange(0, 12)))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext.copyOfRange(12, ciphertext.size))
    }
}

/** An AndroidKeyStore key without user authentication, so a restore never needs a biometric prompt. */
class AndroidKeystorePendingCipher(alias: String = "snapper.orders.pending.v1") : AesGcmPendingCipher({
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
    }.generateKey()
})

/**
 * One encrypted file per namespace in [directory] (no-backup storage in production), named by the namespace's SHA-256,
 * with the namespace as AAD so a file copied to another identity or backend fails to decrypt.
 */
class FilePendingOrderStore(private val directory: File, private val cipher: PendingCipher) : PendingOrderStore {
    private val json = Json { ignoreUnknownKeys = false }

    private fun file(namespace: String) = File(directory, "pending-create-v1-${PendingOrderRecord.sha256(namespace)}.bin")

    override fun load(namespace: String): PendingLoad {
        val file = file(namespace)
        if (!file.exists()) return PendingLoad(null)
        val record = runCatching {
            json.decodeFromString<PendingOrderRecord>(cipher.decrypt(file.readBytes(), namespace.encodeToByteArray()).decodeToString())
        }.getOrNull()?.takeIf { it.namespace == namespace && it.verifiedBody() != null }
        return if (record == null) PendingLoad(null, unreadable = true) else PendingLoad(record)
    }

    override fun save(record: PendingOrderRecord) {
        directory.mkdirs()
        val target = file(record.namespace)
        val temporary = File(directory, "${target.name}.tmp")
        val bytes = cipher.encrypt(json.encodeToString(record).encodeToByteArray(), record.namespace.encodeToByteArray())
        FileOutputStream(temporary).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    override fun delete(namespace: String) {
        val file = file(namespace)
        if (file.exists() && !file.delete()) file.writeBytes(byteArrayOf())
    }
}
