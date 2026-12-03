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
private val statusLabels = mapOf(
    "healthy" to R.string.alert_argument_status_healthy,
    "warning" to R.string.alert_argument_status_warning,
    "error" to R.string.alert_argument_status_error,
)
private val orderSide = mapOf(0 to sideLabels)
private val orderSideAndReason = orderSide + (3 to reasonLabels)

private data class AlertTemplate(
    val resource: Int,
    val argumentCount: Int = 0,
    val localizedArguments: Map<Int, Map<String, Int>> = emptyMap(),
)

private val titleTemplates = mapOf(
    "alerts.title.order_fill_full" to AlertTemplate(R.string.alert_title_order_fill_full),
    "alerts.title.order_rejected" to AlertTemplate(R.string.alert_title_order_rejected),
    "alerts.title.order_unknown" to AlertTemplate(R.string.alert_title_order_unknown),
    "alerts.title.position_stop_loss_fired" to AlertTemplate(R.string.alert_title_position_stop_loss_fired),
    "alerts.title.margin_warning" to AlertTemplate(R.string.alert_title_margin_warning),
    "alerts.title.critical_system_error" to AlertTemplate(R.string.alert_title_critical_system_error, 1),
)

private val bodyTemplates = mapOf(
    "alerts.body.order_fill_full" to AlertTemplate(R.string.alert_body_order_fill_full, 5, orderSide),
    "alerts.body.order_fill_full_quoted" to AlertTemplate(R.string.alert_body_order_fill_full_quoted, 5, orderSide),
    "alerts.body.order_rejected" to AlertTemplate(R.string.alert_body_order_rejected, 4, orderSideAndReason),
    "alerts.body.order_unknown" to AlertTemplate(R.string.alert_body_order_unknown, 4, orderSideAndReason),
    "alerts.body.order_unknown_unresolved" to AlertTemplate(R.string.alert_body_order_unknown_unresolved, 4, orderSideAndReason),
    "alerts.body.position_stop_loss_fired" to AlertTemplate(R.string.alert_body_position_stop_loss_fired, 2),
    "alerts.body.margin_warning" to AlertTemplate(R.string.alert_body_margin_warning, 4, orderSideAndReason),
    "alerts.body.critical_system_error" to AlertTemplate(R.string.alert_body_critical_system_error, 4, mapOf(2 to statusLabels)),
)

internal fun resolveAlertText(alert: AlertDto, resource: (Int) -> String): AlertText = AlertText(
    title = renderAlertField(alert.titleLocKey?.let(titleTemplates::get), alert.titleLocArgs.orEmpty(), alert.title, resource),
    body = renderAlertField(alert.bodyLocKey?.let(bodyTemplates::get), alert.bodyLocArgs.orEmpty(), alert.body, resource),
)

private fun renderAlertField(template: AlertTemplate?, arguments: List<String>, fallback: String, resource: (Int) -> String): String {
    if (template == null || arguments.size != template.argumentCount) return fallback
    val format = resource(template.resource)
    if (arguments.isEmpty()) return format
    val localized = arguments.mapIndexed { index, value ->
        template.localizedArguments[index]?.get(value.lowercase(Locale.ROOT))?.let(resource) ?: value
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
