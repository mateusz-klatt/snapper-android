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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
 * What every view model sees of the store: the slots read so far, the namespaces that are [inFlight] (a Send, Retry,
 * Acknowledge or Clear is running for that backend and identity in some activity), and, per namespace, the
 * [recoveries] of attempts whose local record could not be settled (e.g. created but not deleted, or a 409 whose slot
 * read empty or unreadable).
 */
data class PendingSnapshot(
    val slots: Map<String, PendingLoad> = emptyMap(),
    val inFlight: Set<String> = emptySet(),
    val recoveries: Map<String, PendingRecovery> = emptyMap(),
)

/**
 * The outcome of an attempt whose local record could not be settled. [UNKNOWN] is a send whose outcome is not known
 * and whose record could not be kept: it still blocks new creates, since the order may exist.
 */
enum class PendingOutcome { CREATED, REJECTED, ALREADY_SUBMITTED, UNKNOWN }

/**
 * A settle that failed for the attempt with [key]: bound to its namespace, so it gates new creates there whatever the
 * slot now reads (empty, unreadable or another record), until Acknowledge or "Clear local record" clears it.
 */
data class PendingRecovery(val key: String, val outcome: PendingOutcome)

/**
 * The process-wide create intents (one instance per process, held by the application), so every activity and view
 * model sees and races on the same slots, live through [state]. All I/O runs off the UI thread under one lock;
 * [reserveIfEmpty] and the key-checked [replace] and [delete] are atomic, so a second instance cannot overwrite an
 * intent and a stale result cannot settle a different one. Every Send, Retry, Acknowledge and Clear first [claim]s its
 * namespace (backend and identity), whatever the record's readability, so within a namespace they exclude each other
 * across activities; after process death nothing is in flight.
 */
class PendingOrderStore(private val slots: PendingSlots, private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)) {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(PendingSnapshot())
    val state: StateFlow<PendingSnapshot> = mutableState.asStateFlow()

    private suspend fun <T> locked(block: () -> T): T = withContext(io) { lock.withLock { block() } }

    private fun publish(namespace: String, load: PendingLoad) = mutableState.update { it.copy(slots = it.slots + (namespace to load)) }

    /** Reads the slot from disk and publishes it; a read that fails outright counts as unreadable. */
    suspend fun load(namespace: String): PendingLoad = locked {
        runCatching { slots.read(namespace) }.getOrElse { PendingLoad(null, unreadable = true) }.also { publish(namespace, it) }
    }

    /**
     * Writes [record] only into an empty slot; the caller holds the namespace's [claim]. Returns null when it was
     * reserved, otherwise what occupies the slot.
     */
    suspend fun reserveIfEmpty(record: PendingOrderRecord): PendingLoad? = locked {
        val current = slots.read(record.namespace)
        if (current.record != null || current.unreadable) current.also { publish(record.namespace, it) } else {
            slots.write(record)
            publish(record.namespace, PendingLoad(record))
            null
        }
    }

    /** Marks [namespace] in flight. False while any Send, Retry, Acknowledge or Clear holds it, in any activity. */
    fun claim(namespace: String): Boolean {
        var claimed = false
        mutableState.update { state ->
            claimed = namespace !in state.inFlight
            if (claimed) state.copy(inFlight = state.inFlight + namespace) else state
        }
        return claimed
    }

    /** Ends a claim; called from the `finally` of the coroutine that took it. */
    fun release(namespace: String) = mutableState.update { it.copy(inFlight = it.inFlight - namespace) }

    /**
     * Records, for [namespace], the outcome of the attempt with [key] whose local record could not be settled, so every
     * instance shows it and gates new creates there until it is cleared.
     */
    fun remember(namespace: String, key: String, outcome: PendingOutcome) =
        mutableState.update { it.copy(recoveries = it.recoveries + (namespace to PendingRecovery(key, outcome))) }

    /** Drops [namespace]'s recovery entry while it is for [key] (null: whatever entry), when Acknowledge or Clear succeeds. */
    private fun forgetRecovery(namespace: String, key: String?) = mutableState.update { state ->
        val entry = state.recoveries[namespace]
        if (entry != null && (key == null || entry.key == key)) state.copy(recoveries = state.recoveries - namespace) else state
    }

    /** Clears [namespace]'s recovery entry for [key] when the slot no longer holds anything to delete. */
    suspend fun forget(namespace: String, key: String): Boolean = locked {
        val current = slots.read(namespace)
        publish(namespace, current)
        val entry = mutableState.value.recoveries[namespace]
        (current.record == null && !current.unreadable && entry?.key == key).also { if (it) forgetRecovery(namespace, key) }
    }

    /**
     * Replaces the slot's record only while it still holds [record]'s idempotency key. A record the backend already
     * reported as submitted (409) keeps [PendingOrderRecord.alreadySubmitted]: it is never downgraded back to a
     * retryable one, so the caller re-reading the slot sees the merged record. A refusal publishes the slot as read, so
     * every view sees what actually occupies it.
     */
    suspend fun replace(record: PendingOrderRecord): Boolean = locked {
        val current = slots.read(record.namespace)
        (current.record?.idempotencyKey == record.idempotencyKey).also {
            if (it) {
                val merged = if (current.record?.alreadySubmitted == true) record.copy(alreadySubmitted = true) else record
                slots.write(merged)
                publish(record.namespace, PendingLoad(merged))
                forgetRecovery(record.namespace, record.idempotencyKey)
            } else {
                publish(record.namespace, current)
            }
        }
    }

    /**
     * Clears the slot only while it holds [key], or, with a null [key], only while it is unreadable. A refusal publishes
     * the slot as read, so every view sees what actually occupies it.
     */
    suspend fun delete(namespace: String, key: String?): Boolean = locked {
        val current = slots.read(namespace)
        (if (key == null) current.unreadable else current.record?.idempotencyKey == key).also {
            if (it) {
                slots.remove(namespace)
                publish(namespace, PendingLoad(null))
                forgetRecovery(namespace, key)
            } else {
                publish(namespace, current)
            }
        }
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
    directory: () -> File,
    private val cipher: PendingCipher,
    private val syncDirectory: (File) -> Unit = { dir -> FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } },
) : PendingSlots {
    private val json = Json { ignoreUnknownKeys = false }

    /** Resolved on first use, which is always on the store's IO dispatcher. */
    private val directory by lazy(directory)

    private fun file(namespace: String) = File(directory, "pending-create-v1-${PendingOrderRecord.sha256(namespace)}.bin")

    override fun read(namespace: String): PendingLoad {
        val file = file(namespace)
        if (!file.exists()) return PendingLoad(null)
        val record = runCatching {
            json.decodeFromString<PendingOrderRecord>(cipher.decrypt(file.readBytes(), namespace.encodeToByteArray()).decodeToString())
        }.getOrNull()?.takeIf { it.namespace == namespace && it.verifiedBody() != null }
        return if (record == null) PendingLoad(null, unreadable = true) else PendingLoad(record)
    }

    /**
     * Write, fsync, atomic rename, then fsync the directory so the rename itself is durable. The parent is fsynced on
     * every write, so the directory's own entry is durable even when an earlier sync after creating it failed.
     */
    override fun write(record: PendingOrderRecord) {
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) { "Could not create the pending order directory" }
        directory.parentFile?.let(syncDirectory)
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
