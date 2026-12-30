package ch.snapper.android.features.push

import ch.snapper.android.data.PushRegistration
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PushDeliveryTest {
    private val bindingId = "00000000-0000-4000-8000-000000000005"
    private fun accepted() = AcceptedPushBinding(identity.backend, identity.scopeDigest(), configuration,
        PushRegistration(REG_ID, "user", INSTALL_ID, bindingId, CONFIG_ID, "fcm_fid", "android", "test.app", "active"), "fid")
    private fun payload() = mapOf("type" to "snapper_alert_hint", "schema_version" to "1", "configuration_id" to CONFIG_ID,
        "binding_id" to bindingId, "registration_public_id" to REG_ID, "alert_public_id" to ALERT_ID,
        "expires_at" to Instant.ofEpochMilli(2000).toString())
    private fun previewPayload() = payload() + mapOf(
        "schema_version" to "2",
        // Generated with Python AESGCM using key 0..31, nonce 0..11 and the wire identity above.
        "preview" to "AAECAwQFBgcICQoLPCCicrGJpzm3Y83n1IodA-qzp06CHj4QUR2K8nwHZZAtMsyTy7gwolb0DS475UkCzmtAyA-EgafGR49H2a5g6tf5ae1Iu6KO",
    )

    private class PreviewKeys(
        private val bindingId: String,
        private val available: Boolean = true,
        private val key: SecretKey = fixtureKey,
    ) : PushPreviewKeys {
        var dropped = false
        override fun create(bindingId: String): String? = error("Delivery must not provision keys")
        override fun load(bindingId: String): SecretKey? = key.takeIf { available && !dropped && bindingId == this.bindingId }
        override fun retain(bindingIds: Set<String>) { if (bindingId !in bindingIds) drop(bindingId) }
        override fun drop(bindingId: String) { if (bindingId == this.bindingId) dropped = true }
    }

    private fun seal(wire: Map<String, String>, plaintext: ByteArray): String {
        val nonce = ByteArray(12) { it.toByte() }
        val aad = listOf("type", "schema_version", "configuration_id", "binding_id", "registration_public_id", "alert_public_id", "expires_at")
            .joinToString("\n", transform = wire::getValue)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, fixtureKey, GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad.encodeToByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + cipher.doFinal(plaintext))
    }

    private companion object {
        val fixtureKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    }

    private class PreviewNotices : PushNotice {
        val generic = mutableListOf<PushHint>()
        val privatePreviews = mutableListOf<Pair<PushHint, PushPreview>>()
        var cancelled = 0
        override fun allowed() = true
        override fun show(hint: PushHint) { generic += hint }
        override fun showPreview(hint: PushHint, preview: PushPreview) { privatePreviews += hint to preview }
        override fun cancelAll() { cancelled++ }
    }

    @Test fun coldProcessDecryptsPythonPreviewAndKeepsTheTapHintOpaque() {
        val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = true) }
        val notices = PreviewNotices()
        val delivery = PushDelivery(store, notices, previewKeys = PreviewKeys(bindingId)) { 1000 }
        delivery.receive(previewPayload(), "123")
        delivery.receive(previewPayload(), "123")
        val (hint, preview) = notices.privatePreviews.single()
        assertEquals(PushHint.parse(payload(), 1000), hint)
        assertEquals("Zlecenie zrealizowane", preview.title)
        assertEquals("Próba: 2 EUR", preview.body)
        assertTrue(notices.generic.isEmpty())
    }

    @Test fun badAuthenticationUnsupportedSizeMissingKeyAndNoOptInKeepGenericDelivery() {
        val payload = previewPayload()
        data class Case(
            val wire: Map<String, String>, val subscribed: Boolean = true, val key: Boolean = true,
            val secret: SecretKey = fixtureKey,
        )
        val sealed = Base64.getUrlDecoder().decode(payload.getValue("preview"))
        fun withPreview(bytes: ByteArray) = payload + ("preview" to Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        val modified = sealed.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
        val cases = listOf(
            Case(payload + ("alert_public_id" to "00000000-0000-4000-8000-000000000006")),
            Case(payload + ("expires_at" to "1970-01-01T00:00:02.000Z")),
            Case(payload + ("preview" to "z".repeat(4097))),
            Case(payload + ("preview" to "")),
            Case(payload + ("preview" to payload.getValue("preview") + "=")),
            Case(payload - "preview"),
            Case(payload + ("schema_version" to "3") + ("future_field" to "ignored")),
            Case(payload + ("unrecognized" to "ignored")),
            Case(withPreview(modified)),
            Case(withPreview(sealed.dropLast(1).toByteArray())),
            Case(payload + ("preview" to seal(payload, """{"title_loc_key":"unknown","body_loc_key":"unknown"}""".encodeToByteArray()))),
            Case(payload + ("preview" to seal(payload, byteArrayOf(0xc0.toByte())))),
            Case(payload, key = false),
            Case(payload, secret = SecretKeySpec(ByteArray(32), "AES")),
            Case(payload, subscribed = false),
        )
        cases.forEach { case ->
            val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = case.subscribed) }
            val notices = PreviewNotices()
            val delivery = PushDelivery(store, notices, previewKeys = PreviewKeys(bindingId, case.key, case.secret)) { 1000 }
            delivery.receive(case.wire, "123")
            assertEquals(case.wire["alert_public_id"], notices.generic.single().alertId)
            assertTrue(notices.privatePreviews.isEmpty())
            assertNotNull(delivery.binding())
        }
    }

    @Test fun optOutDropsTheKeyAndCancelsPreviouslyVisibleContent() {
        val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = true) }
        val keys = PreviewKeys(bindingId)
        val notices = PreviewNotices()
        val delivery = PushDelivery(store, notices, previewKeys = keys) { 1000 }
        delivery.dropPreviewKey(ALERT_ID)
        assertEquals(0, notices.cancelled)
        delivery.dropPreviewKey(bindingId)
        assertTrue(keys.dropped)
        assertEquals(1, notices.cancelled)
        delivery.receive(previewPayload(), "123")
        assertEquals(ALERT_ID, notices.generic.single().alertId)
        assertTrue(notices.privatePreviews.isEmpty())
    }

    @Test fun coldProcessHonorsOptOutEvenWhenKeyDeletionFailed() {
        val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = true) }
        val keys = object : PushPreviewKeys by PreviewKeys(bindingId) {
            override fun drop(bindingId: String) = error("Storage unavailable")
            override fun retain(bindingIds: Set<String>) = error("Storage unavailable")
        }
        val notices = PreviewNotices()
        val guard = MemoryPushDeliveryGuard()
        val delivery = PushDelivery(store, notices, guard, keys) { 1000 }
        delivery.dropPreviewKey(bindingId)
        PushDelivery(store, notices, guard, keys) { 1000 }.receive(previewPayload(), "123")
        assertTrue(requireNotNull(store.accepted).previewSuppressed)
        assertFalse(guard.blocked())
        assertEquals(ALERT_ID, notices.generic.single().alertId)
        assertEquals(1, notices.cancelled)
        assertTrue(notices.privatePreviews.isEmpty())
    }

    @Test fun keystoreAndPreviewRenderingFailuresStillShowTheGenericHint() {
        val keys = object : PushPreviewKeys by PreviewKeys(bindingId) {
            override fun load(bindingId: String): SecretKey? = error("Unavailable key")
        }
        val notices = PreviewNotices()
        val brokenRenderer = object : PushNotice by notices {
            override fun showPreview(hint: PushHint, preview: PushPreview) = error("Unable to render preview")
        }
        listOf(keys to notices, PreviewKeys(bindingId) to brokenRenderer).forEach { (keyStore, notice) ->
            val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = true) }
            val delivery = PushDelivery(store, notice, previewKeys = keyStore) { 1000 }
            delivery.receive(previewPayload(), "123")
            assertNotNull(delivery.binding())
            assertEquals(PushHint.parse(payload(), 1000), notices.generic.last())
        }
        assertEquals(2, notices.generic.size)
        assertTrue(notices.privatePreviews.isEmpty())
    }

    @Test fun aNewInstallRejectsOldPushesAndRetiresKeysEvenIfAliasesSurvived() {
        val keys = PreviewKeys(bindingId)
        val notice = PreviewNotices()
        val delivery = PushDelivery(MemoryPushStore(), notice, previewKeys = keys) { 1000 }
        delivery.receive(previewPayload(), "123")
        assertTrue(keys.dropped)
        assertTrue(notice.generic.isEmpty())
        assertTrue(notice.privatePreviews.isEmpty())
    }

    @Test fun aHintThatExpiresDuringKeyAccessDoesNotPostPrivateOrGenericText() {
        val store = MemoryPushStore().apply { accepted = accepted().copy(previewSubscribed = true) }
        var clock = 1000L
        val keys = object : PushPreviewKeys by PreviewKeys(bindingId) {
            override fun load(bindingId: String): SecretKey {
                clock = 2000L
                return fixtureKey
            }
        }
        val notices = PreviewNotices()
        PushDelivery(store, notices, previewKeys = keys) { clock }.receive(previewPayload(), "123")
        assertTrue(notices.privatePreviews.isEmpty())
        assertTrue(notices.generic.isEmpty())
    }

    @Test fun storageAndNotificationFaultsDoNotEscapeServiceAndBlockFurtherDelivery() {
        listOf("read", "write", "notification").forEach { fault ->
            val durable = MemoryPushStore()
            val store = object : PushStore by durable {
                override fun seen(key: String): Boolean {
                    if (fault == "read") throw java.io.IOException("Read failed")
                    return durable.seen(key)
                }
                override fun remember(key: String) {
                    if (fault == "write") throw java.io.IOException("Write failed")
                    durable.remember(key)
                }
            }
            val notices = FakeNotice()
            val notice = object : PushNotice by notices {
                override fun show(hint: PushHint) {
                    if (fault == "notification") throw SecurityException("Permission changed")
                    notices.show(hint)
                }
            }
            val guard = MemoryPushDeliveryGuard()
            val delivery = PushDelivery(store, notice, guard) { 1000 }
            delivery.accept(accepted())
            delivery.receive(payload(), "123")
            assertNull(delivery.binding())
            assertTrue(guard.blocked())
            assertTrue(notices.shown.isEmpty())
            delivery.receive(payload(), "123")
            assertTrue(notices.shown.isEmpty())
        }
    }

    @Test fun deduplicationIsDurableBeforeNotificationPresentation() {
        val store = MemoryPushStore()
        val notices = FakeNotice()
        val notice = object : PushNotice by notices {
            override fun show(hint: PushHint) {
                assertTrue(store.seen("${hint.registrationId}:${hint.alertId}"))
                notices.show(hint)
            }
        }
        val delivery = PushDelivery(store, notice) { 1000 }
        delivery.accept(accepted())
        delivery.receive(payload(), "123")
        PushDelivery(store, notice) { 1000 }.receive(payload(), "123")
        assertEquals(1, notices.shown.size)
    }

    @Test fun notificationPayloadIsRejectedBeforeSdkDispatchIncludingLegacyAliases() {
        assertFalse(PushPayloadPolicy.permits(setOf("gcm.n.e", "body")))
        assertFalse(PushPayloadPolicy.permits(setOf("gcm.notification.e")))
        assertFalse(PushPayloadPolicy.permits(setOf("gcm.n.image")))
        assertTrue(PushPayloadPolicy.permits(payload().keys + "from"))
    }
    @Test fun coldServiceUsesOnlyDurableBindingAndDeduplicatesWithoutAnySessionDependency() {
        val store = MemoryPushStore(); store.accepted = accepted(); val notice = FakeNotice()
        val firstProcess = PushDelivery(store, notice) { 1000 }
        firstProcess.receive(payload(), "123")
        val nextProcess = PushDelivery(store, notice) { 1000 }
        nextProcess.receive(payload(), "123")
        assertEquals(1, notice.shown.size)
        assertEquals(ALERT_ID, notice.shown.single().alertId)
    }
    @Test fun logoutRevocationRemovesConsentAndPreventsOldAndPendingDelivery() {
        val store = MemoryPushStore(); val notice = FakeNotice(); val delivery = PushDelivery(store, notice) { 1000 }
        delivery.accept(accepted()); delivery.receive(payload(), "123"); assertEquals(1, notice.shown.size)
        delivery.invalidate(); delivery.receive(payload(), "123")
        assertNull(store.accepted); assertTrue(notice.shown.isEmpty())
    }
    @Test fun malformedExpiredWrongProjectAndExtraContentAreRejected() {
        val store = MemoryPushStore(); val notice = FakeNotice(); val delivery = PushDelivery(store, notice) { 1000 }
        delivery.accept(accepted())
        val rejected = listOf(payload() + ("expires_at" to "bad"),
            payload() + ("expires_at" to Instant.ofEpochMilli(1000).toString()),
            payload() + ("expires_at" to Instant.ofEpochMilli(90_000_000).toString()), payload() + ("alert_public_id" to "not-an-id"),
            payload() + ("body" to "Never render this private content"), payload() - "type", payload() + ("binding_id" to ALERT_ID))
        rejected.forEach { delivery.receive(it, "123") }
        delivery.receive(payload(), "other-project"); assertTrue(notice.shown.isEmpty())
        notice.permission = false; delivery.receive(payload(), "123"); assertTrue(notice.shown.isEmpty())
    }
    @Test fun unexpectedLegacyProtocolFailsClosedAndRetainsScopedCleanupWithoutTokenStorage() {
        val store = MemoryPushStore(); val notice = FakeNotice(); val delivery = PushDelivery(store, notice) { 1000 }
        delivery.accept(accepted()); delivery.receive(payload(), "123")
        delivery.unexpectedProtocol()
        assertNull(store.accepted); assertTrue(notice.shown.isEmpty())
        assertEquals(listOf(accepted()), delivery.pendingCleanup())
        delivery.cleaned(accepted()); assertTrue(delivery.pendingCleanup().isEmpty())
    }
    @Test fun failedPersistentClearCannotRestoreAcceptanceOnColdRestart() {
        val durable = MemoryPushStore().apply { accepted = accepted() }
        val broken = object : PushStore by durable {
            override var accepted: AcceptedPushBinding?
                get() = durable.accepted
                set(value) { throw java.io.IOException("Storage unavailable") }
        }
        val guard = MemoryPushDeliveryGuard()
        val notice = FakeNotice()
        val original = PushDelivery(broken, notice, guard) { 1000 }
        original.receive(payload(), "123")
        original.invalidate()
        assertNull(original.binding())
        assertNotNull(durable.accepted)
        assertTrue(guard.blocked())
        val cold = PushDelivery(broken, notice, guard) { 1000 }
        assertNull(cold.binding())
        cold.receive(payload(), "123")
        assertTrue(notice.shown.isEmpty())
    }
    @Test fun replacementBindingCannotReceiveOldHintEvenWhenAccountReturnsToOriginal() {
        val store = MemoryPushStore(); val notice = FakeNotice(); val delivery = PushDelivery(store, notice) { 1000 }
        delivery.accept(accepted()); delivery.invalidate()
        delivery.accept(accepted().copy(registration = accepted().registration.copy(bindingId = ALERT_ID)))
        delivery.receive(payload(), "123"); assertTrue(notice.shown.isEmpty())
    }
}
