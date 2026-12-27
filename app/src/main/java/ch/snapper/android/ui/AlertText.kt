package ch.snapper.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import ch.snapper.android.R
import ch.snapper.android.data.AlertDto
import java.util.IllegalFormatException
import java.util.Locale

internal data class AlertText(val title: String, val body: String)

private val sideLabels = mapOf(
    "buy" to R.string.alert_argument_side_buy,
    "sell" to R.string.alert_argument_side_sell,
)
private val reasonLabels = mapOf(
    "unknown reason" to R.string.alert_argument_reason_unknown,
    "ambiguous venue response" to R.string.alert_argument_reason_ambiguous,
)
private val driftReasonLabels = mapOf(
    "matched" to R.string.alert_argument_reason_matched,
)
private val statusLabels = mapOf(
    "healthy" to R.string.alert_argument_status_healthy,
    "warning" to R.string.alert_argument_status_warning,
    "error" to R.string.alert_argument_status_error,
)
private val haltLabels = mapOf(
    "none" to R.string.alert_argument_halt_none,
    "none confirmed" to R.string.alert_argument_halt_none_confirmed,
    "pending" to R.string.alert_argument_halt_pending,
    "unknown" to R.string.alert_argument_halt_unknown,
)
private val haltRemainderPattern = Regex("""^(?:([\s\S]*) )?\(\+(\d+) more\)$""")
private val orderSide = mapOf(0 to sideLabels)
private val orderSideAndReason = orderSide + (3 to reasonLabels)
private val cancelReason = mapOf(2 to reasonLabels)
private val driftResolvedReason = mapOf(2 to driftReasonLabels)
private val haltSlotsZeroOne = mapOf(0 to haltLabels, 1 to haltLabels)
private val haltSlotsOneTwo = mapOf(1 to haltLabels, 2 to haltLabels)

private data class AlertTemplate(
    val resource: Int,
    val argumentCount: Int = 0,
    val localizedArguments: Map<Int, Map<String, Int>> = emptyMap(),
    val haltListSlots: Set<Int> = emptySet(),
)

private val titleTemplates = mapOf(
    "alerts.title.order_fill_full" to AlertTemplate(R.string.alert_title_order_fill_full),
    "alerts.title.order_rejected" to AlertTemplate(R.string.alert_title_order_rejected),
    "alerts.title.order_unknown" to AlertTemplate(R.string.alert_title_order_unknown),
    "alerts.title.order_cancel_unknown" to AlertTemplate(R.string.alert_title_order_cancel_unknown),
    "alerts.title.order_manual_check" to AlertTemplate(R.string.alert_title_order_manual_check),
    "alerts.title.position_stop_loss_fired" to AlertTemplate(R.string.alert_title_position_stop_loss_fired),
    "alerts.title.margin_warning" to AlertTemplate(R.string.alert_title_margin_warning),
    "alerts.title.critical_system_error" to AlertTemplate(R.string.alert_title_critical_system_error, 1),
    "alerts.title.live_trading_stopped" to AlertTemplate(R.string.alert_title_live_trading_stopped),
    "alerts.title.live_halt_protection_update" to AlertTemplate(R.string.alert_title_live_halt_protection_update),
    "alerts.title.live_halt_kept_order_cancelled" to AlertTemplate(R.string.alert_title_live_halt_kept_order_cancelled),
    "alerts.title.live_wallet_exits_held_back" to AlertTemplate(R.string.alert_title_live_wallet_exits_held_back),
    "alerts.title.live_loss_equity_unknown" to AlertTemplate(R.string.alert_title_live_loss_equity_unknown),
    "alerts.title.live_loss_funding_unconfirmed" to AlertTemplate(R.string.alert_title_live_loss_funding_unconfirmed),
    "alerts.title.live_wallet_credential_changed" to AlertTemplate(R.string.alert_title_live_wallet_credential_changed),
    "alerts.title.live_wallet_unsent_order" to AlertTemplate(R.string.alert_title_live_wallet_unsent_order),
    "alerts.title.live_wallet_order_id_unstored" to AlertTemplate(R.string.alert_title_live_wallet_order_id_unstored),
    "alerts.title.live_wallet_order_not_settled" to AlertTemplate(R.string.alert_title_live_wallet_order_not_settled),
    "alerts.title.portfolio_drift_detected" to AlertTemplate(R.string.alert_title_portfolio_drift_detected),
    "alerts.title.portfolio_drift_resolved" to AlertTemplate(R.string.alert_title_portfolio_drift_resolved),
    "alerts.title.strategy_close_refused" to AlertTemplate(R.string.alert_title_strategy_close_refused),
    "alerts.title.strategy_stop_waiting" to AlertTemplate(R.string.alert_title_strategy_stop_waiting),
    "alerts.title.strategy_stop_ended" to AlertTemplate(R.string.alert_title_strategy_stop_ended),
)

private val bodyTemplates = mapOf(
    "alerts.body.order_fill_full" to AlertTemplate(R.string.alert_body_order_fill_full, 5, orderSide),
    "alerts.body.order_fill_full_quoted" to AlertTemplate(R.string.alert_body_order_fill_full_quoted, 5, orderSide),
    "alerts.body.order_rejected" to AlertTemplate(R.string.alert_body_order_rejected, 4, orderSideAndReason),
    "alerts.body.order_unknown" to AlertTemplate(R.string.alert_body_order_unknown, 4, orderSideAndReason),
    "alerts.body.order_unknown_unresolved" to AlertTemplate(R.string.alert_body_order_unknown_unresolved, 4, orderSideAndReason),
    "alerts.body.order_cancel_unknown" to AlertTemplate(R.string.alert_body_order_cancel_unknown, 3, cancelReason),
    "alerts.body.order_manual_check" to AlertTemplate(R.string.alert_body_order_manual_check, 4, orderSide),
    "alerts.body.position_stop_loss_fired" to AlertTemplate(R.string.alert_body_position_stop_loss_fired, 2),
    "alerts.body.margin_warning" to AlertTemplate(R.string.alert_body_margin_warning, 4, orderSideAndReason),
    "alerts.body.critical_system_error" to AlertTemplate(R.string.alert_body_critical_system_error, 4, mapOf(2 to statusLabels)),
    "alerts.body.live_trading_stopped" to AlertTemplate(R.string.alert_body_live_trading_stopped),
    "alerts.body.live_halt_protection_known" to AlertTemplate(R.string.alert_body_live_halt_protection_known, 2, haltSlotsZeroOne, setOf(0, 1)),
    "alerts.body.live_halt_protection_known_kept" to AlertTemplate(R.string.alert_body_live_halt_protection_known_kept, 3, haltSlotsZeroOne, setOf(0, 1, 2)),
    "alerts.body.live_halt_protection_incomplete" to AlertTemplate(R.string.alert_body_live_halt_protection_incomplete, 2, haltSlotsZeroOne, setOf(1)),
    "alerts.body.live_halt_protection_incomplete_kept" to AlertTemplate(R.string.alert_body_live_halt_protection_incomplete_kept, 3, haltSlotsZeroOne, setOf(1, 2)),
    "alerts.body.live_halt_protection_partial" to AlertTemplate(R.string.alert_body_live_halt_protection_partial, 3, haltSlotsOneTwo, setOf(0, 2)),
    "alerts.body.live_halt_protection_partial_kept" to AlertTemplate(R.string.alert_body_live_halt_protection_partial_kept, 4, haltSlotsOneTwo, setOf(0, 2, 3)),
    "alerts.body.live_halt_kept_order_cancelled" to AlertTemplate(R.string.alert_body_live_halt_kept_order_cancelled, 4),
    "alerts.body.live_halt_kept_reduce_only_cancelled" to AlertTemplate(R.string.alert_body_live_halt_kept_reduce_only_cancelled, 4),
    "alerts.body.live_wallet_exits_held_back" to AlertTemplate(R.string.alert_body_live_wallet_exits_held_back, 3),
    "alerts.body.live_wallet_exits_held_back_stated" to AlertTemplate(R.string.alert_body_live_wallet_exits_held_back_stated, 4),
    "alerts.body.live_wallet_exits_held_back_unusable" to AlertTemplate(R.string.alert_body_live_wallet_exits_held_back_unusable, 1),
    "alerts.body.live_loss_equity_unknown" to AlertTemplate(R.string.alert_body_live_loss_equity_unknown, 1),
    "alerts.body.live_loss_funding_unconfirmed" to AlertTemplate(R.string.alert_body_live_loss_funding_unconfirmed, 4),
    "alerts.body.live_wallet_credential_changed" to AlertTemplate(R.string.alert_body_live_wallet_credential_changed, 1),
    "alerts.body.live_wallet_unsent_order" to AlertTemplate(R.string.alert_body_live_wallet_unsent_order, 1),
    "alerts.body.live_wallet_order_id_unstored" to AlertTemplate(R.string.alert_body_live_wallet_order_id_unstored, 1),
    "alerts.body.live_wallet_order_not_settled" to AlertTemplate(R.string.alert_body_live_wallet_order_not_settled, 2),
    "alerts.body.portfolio_drift_detected" to AlertTemplate(R.string.alert_body_portfolio_drift_detected, 3),
    "alerts.body.portfolio_drift_resolved" to AlertTemplate(R.string.alert_body_portfolio_drift_resolved, 2),
    "alerts.body.portfolio_drift_resolved_reason" to AlertTemplate(R.string.alert_body_portfolio_drift_resolved_reason, 3, driftResolvedReason),
    "alerts.body.strategy_close_refused" to AlertTemplate(R.string.alert_body_strategy_close_refused, 4),
    "alerts.body.strategy_close_pair_waiting" to AlertTemplate(R.string.alert_body_strategy_close_pair_waiting, 4),
    "alerts.body.strategy_close_pair_manual" to AlertTemplate(R.string.alert_body_strategy_close_pair_manual, 4),
    "alerts.body.strategy_stop_waiting" to AlertTemplate(R.string.alert_body_strategy_stop_waiting, 4),
    "alerts.body.strategy_stop_ended" to AlertTemplate(R.string.alert_body_strategy_stop_ended, 4),
    "alerts.body.strategy_stop_ended_durable" to AlertTemplate(R.string.alert_body_strategy_stop_ended_durable, 3),
)

internal fun resolveAlertText(alert: AlertDto, resource: (Int) -> String): AlertText = AlertText(
    title = renderAlertField(alert.titleLocKey?.let(titleTemplates::get), alert.titleLocArgs.orEmpty(), alert.title, resource),
    body = renderAlertField(alert.bodyLocKey?.let(bodyTemplates::get), alert.bodyLocArgs.orEmpty(), alert.body, resource),
)

private fun localizeHaltRemainder(value: String, resource: (Int) -> String): String {
    val match = haltRemainderPattern.matchEntire(value) ?: return value
    val prefix = match.groups[1]?.value
    val count = match.groups[2]?.value ?: return value
    val more = String.format(Locale.ROOT, resource(R.string.alert_argument_halt_more_count), count)
    return if (prefix != null) "$prefix $more" else more
}

private fun renderAlertField(template: AlertTemplate?, arguments: List<String>, fallback: String, resource: (Int) -> String): String {
    if (template == null || arguments.size != template.argumentCount) return fallback
    val format = resource(template.resource)
    if (arguments.isEmpty()) return format
    val localized = arguments.mapIndexed { index, value ->
        val base = if (index in template.haltListSlots) localizeHaltRemainder(value, resource) else value
        template.localizedArguments[index]?.get(base.lowercase(Locale.ROOT))?.let(resource) ?: base
    }
    return try {
        String.format(Locale.ROOT, format, *localized.toTypedArray())
    } catch (_: IllegalFormatException) {
        fallback
    }
}

@Composable
internal fun localizedAlertText(alert: AlertDto): AlertText {
    val resources = LocalResources.current
    val text = resolveAlertText(alert) { resources.getString(it) }
    return text.copy(title = text.title.ifBlank { alertTypeLabel(alert.alertType) })
}
