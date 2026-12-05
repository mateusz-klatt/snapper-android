package ch.snapper.android.data

import java.io.File
import java.math.BigDecimal
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PendingOrderStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val scope = OrderScope("person-a", "alice", "wallet-a", setOf("create:orders", "read:market_data"), "desk", "delegate")
    private val body = CreateOrderPayload("BTC/USD", "i1", "kraken", "paper", "buy", "limit", BigDecimal("0.1"), BigDecimal("100"),
        walletPublicId = "wallet-a", idempotencyKey = "secret-key")
    private val record = PendingOrderRecord.create("https://a.example", scope, "Practice", body, 42L)
    private fun store(directory: File = folder.root) = FilePendingOrderStore(directory, AesGcmPendingCipher { key })
    private fun files() = folder.root.listFiles().orEmpty().filter { it.name.endsWith(".bin") }

    @Test fun roundTripIsEncryptedAndVerifiesThePayload() {
        store().save(record)
        val bytes = files().single().readBytes().decodeToString(throwOnInvalidSequence = false)
        assertFalse(bytes.contains("secret-key") || bytes.contains("BTC/USD") || bytes.contains("person-a"))
        val loaded = requireNotNull(store().load(record.namespace).record)
        assertEquals(record, loaded)
        assertEquals(body, loaded.verifiedBody())
        assertEquals(scope, loaded.scope)
        store().save(loaded.copy(phase = PendingPhase.UNKNOWN, attempts = 1))
        assertEquals(1, files().size)
        assertEquals(PendingPhase.UNKNOWN, store().load(record.namespace).record?.phase)
        store().delete(record.namespace)
        assertTrue(files().isEmpty())
        assertEquals(PendingLoad(null), store().load(record.namespace))
    }

    @Test fun otherIdentitiesAndBackendsSeeNothingAndACopiedFileFailsItsBinding() {
        store().save(record)
        val otherIdentity = PendingOrderRecord.namespace("https://a.example", "person-b")
        val otherBackend = PendingOrderRecord.namespace("https://b.example", "person-a")
        assertEquals(PendingLoad(null), store().load(otherIdentity))
        assertEquals(PendingLoad(null), store().load(otherBackend))
        val source = files().single()
        val target = File(folder.root, "pending-create-v1-${PendingOrderRecord.sha256(otherIdentity)}.bin")
        source.copyTo(target)
        assertTrue(store().load(otherIdentity).unreadable)
        assertTrue(store().load(record.namespace).record != null)
    }

    @Test fun tamperedCiphertextOrPayloadHashIsUnreadable() {
        store().save(record.copy(payloadSha256 = "0".repeat(64)))
        assertTrue(store().load(record.namespace).unreadable)
        store().save(record)
        val file = files().single()
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })
        assertTrue(store().load(record.namespace).unreadable)
        assertNull(store().load(record.namespace).record)
    }

    @Test fun anEditedPayloadOrForeignKeyFailsVerification() {
        val edited = record.copy(payload = record.payload.replace("0.1", "0.2"))
        assertNull(edited.verifiedBody())
        assertNull(record.copy(idempotencyKey = "other").verifiedBody())
        assertEquals(body, record.verifiedBody())
    }
}
