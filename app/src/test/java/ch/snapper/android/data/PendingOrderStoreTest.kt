package ch.snapper.android.data

import java.io.File
import java.math.BigDecimal
import javax.crypto.KeyGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
    private fun body(key: String = "secret-key") = CreateOrderPayload("BTC/USD", "i1", "kraken", "paper", "buy", "limit",
        BigDecimal("0.1"), BigDecimal("100"), walletPublicId = "wallet-a", idempotencyKey = key)
    private fun record(key: String = "secret-key") = body(key).let {
        PendingOrderRecord.create("https://a.example", scope, "Practice", it, encodeOrderWire(Envelope(it, type = "create_order_command")), 42L)
    }
    private val record = record()
    private val orders get() = File(folder.root, "orders")
    private val synced = mutableListOf<File>()
    private var failSync: File? = null
    private fun slots(directory: File = orders) = FilePendingSlots({ directory }, AesGcmPendingCipher { key }) { dir ->
        if (dir == failSync) { failSync = null; throw java.io.IOException("fsync failed") }
        if (dir == orders) assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        synced.add(dir)
    }
    private fun files() = orders.listFiles().orEmpty().filter { it.name.endsWith(".bin") }

    @Test fun roundTripIsEncryptedVerifiesTheWireBytesAndSyncsTheDirectoryAfterTheRename() {
        slots().write(record)
        assertEquals(listOf(folder.root, orders), synced)
        val bytes = files().single().readBytes().decodeToString(throwOnInvalidSequence = false)
        assertFalse(bytes.contains("secret-key") || bytes.contains("BTC/USD") || bytes.contains("person-a"))
        val loaded = requireNotNull(slots().read(record.namespace).record)
        assertEquals(record, loaded)
        assertEquals(body(), loaded.verifiedBody())
        assertEquals(scope, loaded.scope)
        slots().remove(record.namespace)
        assertTrue(files().isEmpty())
        assertEquals(PendingLoad(null), slots().read(record.namespace))
    }

    @Test fun theParentIsSyncedOnEveryReservationEvenAfterAFirstFailure() {
        failSync = folder.root
        assertTrue(runCatching { slots().write(record) }.isFailure)
        assertTrue(orders.isDirectory)
        slots().write(record)
        assertEquals(listOf(folder.root, orders), synced)
        slots().write(record)
        assertEquals(listOf(folder.root, orders, folder.root, orders), synced)
    }

    @Test fun claimsArePerNamespaceWhateverTheKey() = runBlocking {
        val store = PendingOrderStore(MemoryPendingSlots(), Dispatchers.IO)
        assertTrue(store.claim(record.namespace))
        assertNull(store.reserveIfEmpty(record))
        assertEquals(PendingLoad(record), store.state.value.slots[record.namespace])
        assertEquals(setOf(record.namespace), store.state.value.inFlight)
        assertFalse(store.claim(record.namespace))
        assertTrue(store.claim(PendingOrderRecord.namespace("https://a.example", "person-b")))
        store.release(record.namespace)
        assertTrue(store.claim(record.namespace))
        store.release(record.namespace)
        store.release(PendingOrderRecord.namespace("https://a.example", "person-b"))
        store.remember(record.idempotencyKey, PendingOutcome.CREATED)
        assertTrue(store.delete(record.namespace, record.idempotencyKey))
        assertEquals(PendingSnapshot(mapOf(record.namespace to PendingLoad(null))), store.state.value)
    }

    @Test fun reserveIsAtomicAndAStaleKeyNeverSettlesAnotherRecord() = runBlocking {
        val store = PendingOrderStore(slots(), Dispatchers.IO)
        val other = record("other-key")
        assertNull(store.reserveIfEmpty(record))
        assertEquals(PendingLoad(record), store.reserveIfEmpty(other))
        assertFalse(store.replace(other.copy(phase = PendingPhase.UNKNOWN)))
        assertFalse(store.delete(record.namespace, other.idempotencyKey))
        assertFalse(store.delete(record.namespace, null))
        assertEquals(record, store.load(record.namespace).record)
        assertTrue(store.replace(record.copy(phase = PendingPhase.UNKNOWN, attempts = 1)))
        assertEquals(1, store.load(record.namespace).record?.attempts)
        assertTrue(store.delete(record.namespace, record.idempotencyKey))
        assertNull(store.reserveIfEmpty(other))
    }

    @Test fun otherIdentitiesAndBackendsSeeNothingAndACopiedFileFailsItsBinding() {
        slots().write(record)
        val otherIdentity = PendingOrderRecord.namespace("https://a.example", "person-b")
        val otherBackend = PendingOrderRecord.namespace("https://b.example", "person-a")
        assertEquals(PendingLoad(null), slots().read(otherIdentity))
        assertEquals(PendingLoad(null), slots().read(otherBackend))
        files().single().copyTo(File(orders, "pending-create-v1-${PendingOrderRecord.sha256(otherIdentity)}.bin"))
        assertTrue(slots().read(otherIdentity).unreadable)
        assertTrue(slots().read(record.namespace).record != null)
    }

    @Test fun tamperedCiphertextOrWireHashIsUnreadable() {
        slots().write(record.copy(wireSha256 = "0".repeat(64)))
        assertTrue(slots().read(record.namespace).unreadable)
        slots().write(record)
        val file = files().single()
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() })
        assertTrue(slots().read(record.namespace).unreadable)
        assertNull(slots().read(record.namespace).record)
    }

    @Test fun editedWireBytesOrAForeignKeyFailVerification() {
        assertNull(record.copy(wire = record.wire.replace("0.1", "0.2")).verifiedBody())
        assertNull(record.copy(idempotencyKey = "other").verifiedBody())
        assertEquals(body(), record.verifiedBody())
    }
}
