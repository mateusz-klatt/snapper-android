package ch.snapper.android.features.push

import ch.snapper.android.data.PushPreference
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DevicePushRulesTest {
    private val zone = ZoneId.of("Europe/Budapest")

    @Test
    fun overnightQuietHoursPreserveLocalMinutesAndExistingAmbiguousMuteInstant() {
        val now = Instant.parse("2026-10-24T05:30:00Z")
        val end = Instant.parse("2026-10-25T01:30:00Z")
        val existing = PushPreference(
            "id", "device", "drift", true, "high",
            quietHoursStartMin = 1320, quietHoursEndMin = 420, muteUntil = end.toString(), timezone = zone.id,
        )
        val draft = DevicePushRuleDraft.create(existing.alertType, existing, zone, now)
        val rule = requireNotNull(draft.toRule(zone, now))
        assertEquals(1320, rule.quietHoursStartMin)
        assertEquals(420, rule.quietHoursEndMin)
        assertEquals(end.toString(), rule.muteUntil)
        assertEquals(zone.id, rule.timezone)
    }

    @Test
    fun rejectsNonexistentLocalMuteTimeAndInvalidQuietHour() {
        val now = Instant.parse("2026-03-27T23:00:00Z")
        val draft = DevicePushRuleDraft.create("order_unknown", null, zone, now)
        assertNull(draft.copy(mute = true, muteUntil = "2026-03-29 02:15").toRule(zone, now))
        assertNull(draft.copy(quietHours = true, quietFrom = "24:00").toRule(zone, now))
    }

    @Test
    fun scopeSelectionUsesOnlyActiveCatalogEntriesAndDoesNotCarryFieldsBetweenScopes() {
        val selection = DeviceRuleSelection(DeviceRuleScopeKind.WALLET, "desk", "wallet")
        val desks = setOf("desk")
        val wallets = setOf("wallet")
        assertEquals(DeviceRuleScope("desk", "wallet"), selection.resolve(desks, wallets))
        assertNull(selection.copy(operatorPublicId = null).resolve(desks, wallets))
        assertNull(selection.resolve(emptySet(), wallets))
        assertNull(selection.resolve(desks, setOf("other")))
        assertEquals(DeviceRuleScope("desk"), selection.copy(kind = DeviceRuleScopeKind.DESK).resolve(desks, wallets))
        assertEquals(DeviceRuleScope(), selection.copy(kind = DeviceRuleScopeKind.DEVICE).resolve(emptySet(), emptySet()))
    }
}
