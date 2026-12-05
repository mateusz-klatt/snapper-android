package ch.snapper.android.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class PendingPhase { SENDING, UNKNOWN }

/** The JSON configuration of the order request converter, so encoded request bodies match what Retrofit would send. */
internal val orderWireJson = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** Encodes a create command envelope into the exact request body bytes that are persisted and replayed. */
fun encodeOrderWire(envelope: Envelope<CreateOrderPayload>): String =
    orderWireJson.encodeToString(Envelope.serializer(CreateOrderPayload.serializer()), envelope)

/** The payload inside a persisted request body. */
fun decodeOrderWire(wire: String): CreateOrderPayload =
    orderWireJson.decodeFromString(Envelope.serializer(CreateOrderPayload.serializer()), wire).payload

/**
 * The write-ahead record of one create intent, one per backend and identity. It holds the exact request body bytes
 * that were sent ([wire]), so a retry replays them byte for byte under the same idempotency key, and the scope it was
 * reviewed in, so a retry is only offered in that scope.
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
    val wire: String,
    val wireSha256: String,
    val phase: PendingPhase,
    val createdAtMillis: Long,
    val attempts: Int = 0,
    val alreadySubmitted: Boolean = false,
) {
    val namespace: String get() = namespace(backend, identity)
    val scope: OrderScope get() = OrderScope(identity, username, wallet, permissions.toSet(), desk, delegate)

    /** The payload inside the persisted request body, only when the bytes still match their hash, key and wallet. */
    fun verifiedBody(): CreateOrderPayload? = runCatching {
        if (sha256(wire) != wireSha256) return null
        decodeOrderWire(wire).takeIf { it.idempotencyKey == idempotencyKey && it.walletPublicId == wallet }
    }.getOrNull()

    companion object {
        fun namespace(backend: String, identity: String): String = "$backend|$identity"

        fun create(backend: String, scope: OrderScope, walletLabel: String, body: CreateOrderPayload, wire: String, now: Long): PendingOrderRecord {
            require(decodeOrderWire(wire) == body)
            return PendingOrderRecord(
                backend = backend, identity = scope.publicId, username = scope.username, delegate = scope.delegatePublicId,
                desk = scope.primaryOperatorPublicId, wallet = body.walletPublicId, walletLabel = walletLabel,
                permissions = scope.effectivePermissions.sorted(), idempotencyKey = body.idempotencyKey, wire = wire,
                wireSha256 = sha256(wire), phase = PendingPhase.SENDING, createdAtMillis = now,
            )
        }

        internal fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** A loaded slot: the record, or [unreadable] when a file exists but fails decryption, binding or parsing. */
data class PendingLoad(val record: PendingOrderRecord?, val unreadable: Boolean = false)

/** Raw, unsynchronized slot storage; only [PendingOrderStore] calls it, under its lock. */
interface PendingSlots {
    fun read(namespace: String): PendingLoad
    fun write(record: PendingOrderRecord)
    fun remove(namespace: String)
}

class MemoryPendingSlots : PendingSlots {
    private val records = mutableMapOf<String, PendingOrderRecord>()
    override fun read(namespace: String): PendingLoad = PendingLoad(records[namespace])
    override fun write(record: PendingOrderRecord) { records[record.namespace] = record }
    override fun remove(namespace: String) { records.remove(namespace) }
}

/**
 * The process-wide create intents (one instance per process, held by the application), so every activity and view
 * model sees and races on the same slots. All I/O runs off the UI thread under one lock; [reserveIfEmpty] and the
 * key-checked [replace] and [delete] are atomic, so a second instance cannot overwrite an intent and a stale result
 * cannot settle a different one.
 */
class PendingOrderStore(private val slots: PendingSlots, private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)) {
    private val lock = Mutex()

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { lock.withLock { block() } }

    suspend fun load(namespace: String): PendingLoad = locked { slots.read(namespace) }

    /** Writes [record] only into an empty slot. Returns null when it was reserved, otherwise what occupies the slot. */
    suspend fun reserveIfEmpty(record: PendingOrderRecord): PendingLoad? = locked {
        val current = slots.read(record.namespace)
        if (current.record != null || current.unreadable) current else { slots.write(record); null }
    }

    /** Replaces the slot's record only while it still holds [record]'s idempotency key. */
    suspend fun replace(record: PendingOrderRecord): Boolean = locked {
        (slots.read(record.namespace).record?.idempotencyKey == record.idempotencyKey).also { if (it) slots.write(record) }
    }

    /** Clears the slot only while it holds [key], or, with a null [key], only while it is unreadable. */
    suspend fun delete(namespace: String, key: String?): Boolean = locked {
        val current = slots.read(namespace)
        (if (key == null) current.unreadable else current.record?.idempotencyKey == key).also { if (it) slots.remove(namespace) }
    }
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
class FilePendingSlots(
    private val directory: File,
    private val cipher: PendingCipher,
    private val syncDirectory: (File) -> Unit = { dir -> FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } },
) : PendingSlots {
    private val json = Json { ignoreUnknownKeys = false }

    private fun file(namespace: String) = File(directory, "pending-create-v1-${PendingOrderRecord.sha256(namespace)}.bin")

    override fun read(namespace: String): PendingLoad {
        val file = file(namespace)
        if (!file.exists()) return PendingLoad(null)
        val record = runCatching {
            json.decodeFromString<PendingOrderRecord>(cipher.decrypt(file.readBytes(), namespace.encodeToByteArray()).decodeToString())
        }.getOrNull()?.takeIf { it.namespace == namespace && it.verifiedBody() != null }
        return if (record == null) PendingLoad(null, unreadable = true) else PendingLoad(record)
    }

    /** Write, fsync, atomic rename, then fsync the directory so the rename itself is durable. */
    override fun write(record: PendingOrderRecord) {
        directory.mkdirs()
        val target = file(record.namespace)
        val temporary = File(directory, "${target.name}.tmp")
        val bytes = cipher.encrypt(json.encodeToString(record).encodeToByteArray(), record.namespace.encodeToByteArray())
        FileOutputStream(temporary).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        syncDirectory(directory)
    }

    override fun remove(namespace: String) {
        val file = file(namespace)
        if (file.exists() && !file.delete()) file.writeBytes(byteArrayOf())
        syncDirectory(directory)
    }
}
