package ch.snapper.android.features.push

import ch.snapper.android.data.DevicePushRule
import ch.snapper.android.data.PushPreference
import ch.snapper.android.features.notifications.notificationPriorities
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal val deviceRuleAlertTypes = listOf(
    "order_fill_full", "order_rejected", "order_unknown", "position_stop_loss_fired",
    "margin_warning", "critical_system_error", "drift",
)

internal val deviceRulePriorities = notificationPriorities

internal enum class DeviceRuleScopeKind { DEVICE, DESK, WALLET }

internal data class DeviceRuleScope(
    val operatorPublicId: String? = null,
    val walletPublicId: String? = null,
) {
    val kind: DeviceRuleScopeKind
        get() = when {
            walletPublicId != null -> DeviceRuleScopeKind.WALLET
            operatorPublicId != null -> DeviceRuleScopeKind.DESK
            else -> DeviceRuleScopeKind.DEVICE
        }
}

internal data class DeviceRuleSelection(
    val kind: DeviceRuleScopeKind = DeviceRuleScopeKind.DEVICE,
    val operatorPublicId: String? = null,
    val walletPublicId: String? = null,
) {
    fun resolve(availableDesks: Set<String>, availableWallets: Set<String>): DeviceRuleScope? {
        if (kind == DeviceRuleScopeKind.DEVICE) return DeviceRuleScope()
        val desk = operatorPublicId?.takeIf { it in availableDesks } ?: return null
        if (kind == DeviceRuleScopeKind.DESK) return DeviceRuleScope(operatorPublicId = desk)
        val wallet = walletPublicId?.takeIf { it in availableWallets } ?: return null
        return DeviceRuleScope(desk, wallet)
    }
}

internal data class DeviceRuleKey(val alertType: String, val scope: DeviceRuleScope)

internal val PushPreference.ruleKey: DeviceRuleKey
    get() = DeviceRuleKey(alertType, DeviceRuleScope(operatorPublicId, walletPublicId))

internal val DevicePushRule.ruleKey: DeviceRuleKey
    get() = DeviceRuleKey(alertType, DeviceRuleScope(operatorPublicId, walletPublicId))

internal data class DevicePushRuleDraft(
    val alertType: String,
    val enabled: Boolean,
    val priority: String,
    val quietHours: Boolean,
    val quietFrom: String,
    val quietTo: String,
    val mute: Boolean,
    val muteUntil: String,
    val selectedMuteInstant: Instant? = null,
) {
    fun toRule(zone: ZoneId, now: Instant, scope: DeviceRuleScope = DeviceRuleScope()): DevicePushRule? {
        if (alertType !in deviceRuleAlertTypes || priority !in deviceRulePriorities) return null
        val start = if (quietHours) parseMinute(quietFrom) ?: return null else null
        val end = if (quietHours) parseMinute(quietTo) ?: return null else null
        val until = if (mute) muteInstant(zone, now) ?: return null else null
        return DevicePushRule(
            alertType, enabled, priority, start, end, until?.toString(), zone.id,
            scope.operatorPublicId, scope.walletPublicId,
        )
    }

    private fun muteInstant(zone: ZoneId, now: Instant): Instant? {
        val local = runCatching { LocalDateTime.parse(muteUntil.trim().replace(' ', 'T')) }.getOrNull()
            ?: return null
        val offsets = zone.rules.getValidOffsets(local)
        val unchanged = selectedMuteInstant?.takeIf {
            LocalDateTime.ofInstant(it, zone).truncatedTo(ChronoUnit.MINUTES) == local
        }
        return (unchanged ?: offsets.map { local.toInstant(it) }.firstOrNull { it > now })?.takeIf { it > now }
    }

    companion object {
        fun create(type: String, existing: PushPreference?, zone: ZoneId, now: Instant): DevicePushRuleDraft {
            val muteEnd = existing?.muteUntil?.let { runCatching { Instant.parse(it) }.getOrNull() }
            val initialMute = muteEnd?.takeIf { it > now } ?: now.plusSeconds(3600)
            val quietStart = existing?.quietHoursStartMin?.takeIf { it in 0..1439 }
            val quietEnd = existing?.quietHoursEndMin?.takeIf { it in 0..1439 }
            return DevicePushRuleDraft(
                alertType = type,
                enabled = existing?.enabled ?: true,
                priority = existing?.minPriority ?: "medium",
                quietHours = quietStart != null && quietEnd != null,
                quietFrom = displayMinute(quietStart ?: 22 * 60),
                quietTo = displayMinute(quietEnd ?: 7 * 60),
                mute = muteEnd?.isAfter(now) == true,
                muteUntil = displayMuteTime(initialMute, zone),
                selectedMuteInstant = initialMute,
            )
        }

        fun displayMinute(minute: Int): String =
            LocalTime.ofSecondOfDay(minute.toLong() * 60).toString()

        fun displayMuteTime(until: Instant, zone: ZoneId): String =
            LocalDateTime.ofInstant(until, zone).truncatedTo(ChronoUnit.MINUTES).toString().replace('T', ' ')
    }
}

private fun parseMinute(value: String): Int? =
    runCatching { LocalTime.parse(value.trim()) }.getOrNull()
        ?.takeIf { it.second == 0 && it.nano == 0 }?.let { it.hour * 60 + it.minute }
