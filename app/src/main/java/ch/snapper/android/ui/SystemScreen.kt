package ch.snapper.android.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ch.snapper.android.R
import ch.snapper.android.UiError
import ch.snapper.android.data.BacktestPresentation
import ch.snapper.android.data.BacktestStatus
import ch.snapper.android.data.SystemBacktestRunDataDto
import ch.snapper.android.data.SystemDelegateReadDto
import ch.snapper.android.data.SystemHealthCheckDataDto
import ch.snapper.android.data.SystemStrategyProcessDto
import ch.snapper.android.data.SystemUserProfileDto
import ch.snapper.android.features.system.SystemActions
import ch.snapper.android.features.system.SystemFeed
import ch.snapper.android.features.system.SystemFeedState
import ch.snapper.android.features.system.SystemState
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/*
 * The five pushed detail screens reached from the Home entry cards, one per iOS view: HealthView, BacktestsView,
 * StrategiesView, AdminView (Users) and AiIntegrationView (AI Delegates). The top bar carries the title, so the content
 * starts with the data. Session scope and request generations belong to the caller.
 */

/** `HealthView.swift`: a severity-dot header with the version, then the Connections and Gap detection groups. */
internal fun LazyListScope.healthScreen(state: SystemState, actions: SystemActions) = systemDetail(
    SystemFeed.HEALTH, state, state.health, actions,
    EmptyContent(R.drawable.ic_entry_health, R.string.health_empty_title, R.string.health_empty_message),
) { health ->
    item(key = "health.summary") { HealthSummary(health) }
    item(key = "health.connections") {
        GroupedSection(R.string.health_section_connections, "health.connections") {
            StatRow(R.string.system_connections, health.connections.activeConnections.counter())
            StatRow(R.string.system_subscribers, health.connections.zmqSubscribers.counter())
            StatRow(R.string.system_tasks, health.connections.subscriberTasks.counter())
            StatRow(R.string.system_topics, health.topics.active.toString())
            StatRow(R.string.system_clients, health.connections.activeClients.counter())
        }
    }
    item(key = "health.gaps") {
        val bridge = health.gapDetection.bridge
        GroupedSection(R.string.health_section_gap_detection, "health.gaps") {
            StatRow(R.string.system_gaps, bridge.gapsDetected.counter())
            StatRow(R.string.system_resets, bridge.sessionResets.counter())
            StatRow(R.string.system_duplicates, bridge.duplicates.counter())
            StatRow(R.string.system_joins, bridge.midStreamJoins.counter())
            StatRow(R.string.system_unstamped, bridge.rejectedUnstamped.counter())
            StatRow(R.string.system_rest_clients, health.gapDetection.restClients?.size?.toString() ?: "—")
        }
    }
}

/** `BacktestsView.swift`: runs in server order. */
internal fun LazyListScope.backtestsScreen(state: SystemState, actions: SystemActions) = systemDetail(
    SystemFeed.BACKTESTS, state, state.backtests, actions,
    EmptyContent(R.drawable.ic_entry_backtests, R.string.backtests_empty_title, R.string.backtests_empty_message),
) { rows -> rowGroup(SystemFeed.BACKTESTS, rows, { it.publicId }) { BacktestRow(it) } }

/** `StrategiesView.swift`: name-sorted. */
internal fun LazyListScope.strategiesScreen(state: SystemState, actions: SystemActions) = systemDetail(
    SystemFeed.STRATEGIES, state, state.strategies, actions,
    EmptyContent(R.drawable.ic_entry_strategies, R.string.strategies_empty_title, R.string.strategies_empty_message),
) { rows -> rowGroup(SystemFeed.STRATEGIES, rows.sortedBy { it.name }, { it.publicId }) { StrategyRow(it) } }

/** `AdminView.swift`: username-sorted. */
internal fun LazyListScope.usersScreen(state: SystemState, actions: SystemActions) = systemDetail(
    SystemFeed.USERS, state, state.users, actions,
    EmptyContent(R.drawable.ic_entry_users, R.string.users_empty_title, R.string.users_empty_message),
) { rows -> rowGroup(SystemFeed.USERS, rows.sortedBy { it.username }, { it.publicId }) { UserRow(it) } }

/** `AiIntegrationView.swift`: label-sorted. */
internal fun LazyListScope.delegatesScreen(state: SystemState, actions: SystemActions) = systemDetail(
    SystemFeed.DELEGATES, state, state.delegates, actions,
    EmptyContent(R.drawable.ic_entry_delegates, R.string.delegates_empty_title, R.string.delegates_empty_message),
) { rows -> rowGroup(SystemFeed.DELEGATES, rows.sortedBy { it.label }, { it.publicId }) { DelegateRow(it) } }

/** The iOS `ContentUnavailableView` shown when a screen has nothing to list. */
private class EmptyContent(@param:DrawableRes val icon: Int, @param:StringRes val title: Int, @param:StringRes val message: Int)

/**
 * The iOS detail-screen states: a centred spinner while a load runs with nothing to show, "Couldn't load" with Retry when
 * a load failed with nothing to show, the empty view, or [content]. Rows already shown stay after a failed refresh, as on
 * iOS. Nothing renders without the feed's permission; a restored screen shows the spinner until its permissions and
 * data arrive ([systemDetailPhase]). A Refresh button stays next to the shell pull-to-refresh ([pullRefresh]).
 */
private fun <T> LazyListScope.systemDetail(
    feed: SystemFeed,
    state: SystemState,
    feedState: SystemFeedState<T>,
    actions: SystemActions,
    empty: EmptyContent,
    content: LazyListScope.(T) -> Unit,
) {
    val phase = systemDetailPhase(feed, state, feedState)
    if (phase == DetailPhase.NONE) return
    val tag = feed.tag
    val value = feedState.value?.takeUnless { it is Collection<*> && it.isEmpty() }
    val error = feedState.error
    when {
        phase == DetailPhase.LOADING -> item(key = "$tag.loading") { LoadingState(tag) }
        phase == DetailPhase.FAILED -> item(key = "$tag.error") { LoadFailedState(tag, error ?: UiError.UNKNOWN) { actions.refresh(feed) } }
        value == null -> item(key = "$tag.empty") { Unavailable("$tag.empty", empty.icon, empty.title, stringResource(empty.message)) }
        else -> content(value)
    }
    if (phase == DetailPhase.READY || phase == DetailPhase.EMPTY) item(key = "$tag.refresh") {
        OutlinedButton(onClick = { actions.refresh(feed) }, enabled = !feedState.isLoading, modifier = Modifier.testTag("$tag.refresh")) {
            Text(stringResource(R.string.refresh))
        }
    }
}

private val SystemFeed.tag: String get() = "system.${name.lowercase(Locale.ROOT)}"

/** One inset-grouped list of rows, divided as in iOS; each row is tagged `system.<feed>.row.<id>`. */
private fun <T> LazyListScope.rowGroup(feed: SystemFeed, rows: List<T>, id: (T) -> String, row: @Composable (T) -> Unit) {
    item(key = "${feed.tag}.list") {
        GroupedSection(null, "${feed.tag}.list") {
            rows.forEachIndexed { index, value ->
                if (index > 0) HorizontalDivider()
                Box(Modifier.fillMaxWidth().testTag("${feed.tag}.row.${id(value)}")) { row(value) }
            }
        }
    }
}

@Composable
private fun LoadingState(tag: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp).testTag("$tag.loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun LoadFailedState(tag: String, error: UiError, retry: () -> Unit) {
    Unavailable("$tag.error", R.drawable.ic_warning, R.string.system_load_failed_title, stringResource(errorMessageRes(error))) {
        Button(onClick = retry, modifier = Modifier.testTag("error.action")) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
internal fun Unavailable(tag: String, @DrawableRes icon: Int, @StringRes title: Int, message: String, action: (@Composable () -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 16.dp).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        if (message.isNotEmpty()) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        action?.invoke()
    }
}

/** iOS `HealthViewModel.severity(for:)`: only healthy, warning and error are classified; anything else is unknown. */
internal enum class HealthSeverity(@param:StringRes val label: Int) {
    HEALTHY(R.string.system_status_healthy), WARNING(R.string.system_status_warning),
    ERROR(R.string.system_status_error), UNKNOWN(R.string.backtests_status_unknown);

    companion object {
        fun of(status: String): HealthSeverity = when (status.lowercase(Locale.ROOT)) {
            "healthy" -> HEALTHY
            "warning" -> WARNING
            "error" -> ERROR
            else -> UNKNOWN
        }
    }
}

@Composable
private fun HealthSummary(health: SystemHealthCheckDataDto) {
    val severity = HealthSeverity.of(health.status)
    val color = when (severity) {
        HealthSeverity.HEALTHY -> risingColor()
        HealthSeverity.WARNING -> StatusOrange
        HealthSeverity.ERROR -> fallingColor()
        HealthSeverity.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    GroupedSection(null, "health.summary") {
        Row(Modifier.fillMaxWidth().testTag("health.severity"), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(color, CircleShape).testTag("health.severity.dot"))
            Text(stringResource(severity.label), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = color)
        }
        StatRow(R.string.system_version, health.version)
    }
}

@Composable
private fun StatRow(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
    }
}

/** `BacktestRow`: strategy and status capsule, instrument / exchange / target, the labelled metrics, then any error. */
@Composable
private fun BacktestRow(run: SystemBacktestRunDataDto) {
    val locale = LocalNumberLocale.current
    Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(run.strategyName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Capsule(backtestStatusLabel(run.status), backtestStatusColor(run.status))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(run.instrument ?: run.instrumentPublicId, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            Text(run.exchange, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            run.targetExecutionExchange?.takeIf { it.isNotEmpty() }?.let {
                Text("→ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        CaptionMetric(R.string.timeframe, run.timeframe)
        CaptionMetric(R.string.system_period, "${BacktestPresentation.date(run.startDate, locale)} – ${BacktestPresentation.date(run.endDate, locale)}")
        CaptionMetric(R.string.system_initial_cash, BacktestPresentation.initialCash(run.initialCash, locale))
        CaptionMetric(R.string.backtests_field_id, run.publicId.take(12))
        run.error?.takeIf { it.isNotEmpty() }?.let {
            Text(it, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = fallingColor())
        }
    }
}

@Composable
private fun CaptionMetric(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
    }
}

/** `StrategyRow`: display name and running capsule, then the mode and an autostart capsule. */
@Composable
private fun StrategyRow(row: SystemStrategyProcessDto) {
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strategyDisplayName(row.name), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Capsule(stringResource(if (row.running) R.string.system_running else R.string.strategies_status_stopped),
                if (row.running) risingColor() else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.system_mode), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(processModeLabel(row.mode), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
            if (row.enabled) Capsule(stringResource(R.string.system_autostart), MaterialTheme.colorScheme.primary, bold = false, alpha = 0.12f)
        }
    }
}

/** iOS `StrategiesViewModel.displayName(for:)`: `strategy_macd_btc` reads `MACD BTC`; an empty result keeps [name]. */
internal fun strategyDisplayName(name: String): String =
    name.removePrefix("strategy_").split('_').filter { it.isNotEmpty() }.joinToString(" ") { it.uppercase(Locale.ROOT) }.ifEmpty { name }

/** `UserRow`: username over email with the status capsule, then the role capsule and the creation date. */
@Composable
private fun UserRow(row: SystemUserProfileDto) {
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.username, style = MaterialTheme.typography.titleSmall)
                row.email?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ActiveCapsule(row.isActive == true, if (row.isActive == true) R.string.system_active else R.string.system_inactive)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Capsule(userRoleLabel(row.role), roleColor(row.role))
            CreatedLabel(row.createdAt)
        }
    }
}

/** `DelegateRow`: label and status capsule, the username, the two headline caps, then the creation date. */
@Composable
private fun DelegateRow(row: SystemDelegateReadDto) {
    val default = stringResource(R.string.system_default)
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(row.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            ActiveCapsule(row.isActive, if (row.isActive) R.string.system_active else R.string.system_revoked)
        }
        Text(row.username, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InlineMetric(R.string.system_max_orders, row.caps.maxOpenOrders?.toString() ?: default)
            InlineMetric(R.string.system_max_daily, row.caps.maxDailyNotionalUsd?.let { wholeUsd(it, LocalNumberLocale.current) } ?: default)
        }
        CreatedLabel(row.createdAt)
    }
}

/** iOS `capCurrencyText`: whole US dollars in the formatting locale. */
internal fun wholeUsd(value: BigDecimal, locale: Locale): String = NumberFormat.getCurrencyInstance(locale).apply {
    currency = Currency.getInstance("USD")
    minimumFractionDigits = 0
    maximumFractionDigits = 0
    roundingMode = RoundingMode.HALF_EVEN
}.format(value)

@Composable
private fun InlineMetric(@StringRes label: Int, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun CreatedLabel(createdAt: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.system_created), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(createdAt.displayDate(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActiveCapsule(active: Boolean, @StringRes label: Int) =
    Capsule(stringResource(label), if (active) risingColor() else MaterialTheme.colorScheme.onSurfaceVariant)

/** The iOS `Capsule` badge: tinted text on a faint fill of the same tint. */
@Composable
private fun Capsule(text: String, tint: Color, bold: Boolean = true, alpha: Float = 0.15f) {
    Surface(shape = CircleShape, color = tint.copy(alpha = alpha)) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            color = tint,
        )
    }
}

private val StatusOrange = Color(0xFFFF9500)
private val StatusPurple = Color(0xFFAF52DE)
private val StatusTeal = Color(0xFF30B0C7)

@Composable
private fun risingColor(): Color = financialColor(BigDecimal.ONE)

@Composable
private fun fallingColor(): Color = financialColor(BigDecimal.ONE.negate())

@Composable
private fun backtestStatusColor(raw: String): Color = when (BacktestPresentation.status(raw)) {
    BacktestStatus.COMPLETED -> risingColor()
    BacktestStatus.FAILED -> fallingColor()
    BacktestStatus.RUNNING -> MaterialTheme.colorScheme.primary
    BacktestStatus.PENDING, BacktestStatus.CANCELLED, BacktestStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** iOS `UserRow.roleColor`. */
@Composable
private fun roleColor(raw: String): Color = when (raw.lowercase(Locale.ROOT)) {
    "admin" -> fallingColor()
    "operator" -> MaterialTheme.colorScheme.primary
    "ai_delegate" -> risingColor()
    "ai_reviewer" -> StatusOrange
    "ai_researcher" -> StatusPurple
    "auditor" -> StatusTeal
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun Long?.counter(): String = this?.toString() ?: "—"

@Composable
private fun backtestStatusLabel(raw: String): String = stringResource(backtestStatusLabelRes(raw))

internal fun backtestStatusLabelRes(raw: String): Int = if (raw.lowercase(Locale.ROOT) == "cancel_requested") {
    R.string.backtests_status_cancel_requested
} else when (BacktestPresentation.status(raw)) {
    BacktestStatus.PENDING -> R.string.backtests_status_pending
    BacktestStatus.RUNNING -> R.string.backtests_status_running
    BacktestStatus.COMPLETED -> R.string.backtests_status_completed
    BacktestStatus.FAILED -> R.string.backtests_status_failed
    BacktestStatus.CANCELLED -> R.string.backtests_status_cancelled
    BacktestStatus.UNKNOWN -> R.string.backtests_status_unknown
}

@Composable
internal fun systemStatusLabel(raw: String): String = systemStatusLabelRes(raw)?.let { stringResource(it) } ?: raw

internal fun systemStatusLabelRes(raw: String): Int? = when (raw.lowercase(Locale.ROOT)) {
    "ready" -> R.string.system_status_ready
    "degraded" -> R.string.system_status_degraded
    "healthy" -> R.string.system_status_healthy
    "running" -> R.string.system_running
    "not_running" -> R.string.system_status_not_running
    "stopped" -> R.string.system_stopped
    "starting" -> R.string.system_status_starting
    "stopping" -> R.string.system_status_stopping
    "error" -> R.string.system_status_error
    "warning" -> R.string.system_status_warning
    "pending" -> R.string.backtests_status_pending
    "completed" -> R.string.backtests_status_completed
    "failed" -> R.string.backtests_status_failed
    "cancelled" -> R.string.backtests_status_cancelled
    "unknown" -> R.string.backtests_status_unknown
    "active" -> R.string.system_active
    "inactive" -> R.string.system_inactive
    "ok" -> R.string.system_status_ok
    else -> null
}

@Composable
internal fun tradingModeLabel(raw: String): String = tradingModeLabelRes(raw)?.let { stringResource(it) } ?: raw

internal fun tradingModeLabelRes(raw: String): Int? = when (raw.lowercase(Locale.ROOT)) {
    "live" -> R.string.order_live
    "paper" -> R.string.paper
    else -> null
}

@Composable
private fun processModeLabel(raw: String): String = processModeLabelRes(raw)?.let { stringResource(it) } ?: raw

internal fun processModeLabelRes(raw: String): Int? = when (raw.lowercase(Locale.ROOT)) {
    "thread" -> R.string.process_mode_thread
    "process" -> R.string.process_mode_process
    else -> tradingModeLabelRes(raw)
}

@Composable
internal fun userRoleLabel(raw: String): String = userRoleLabelRes(raw)?.let { stringResource(it) } ?: raw

internal fun userRoleLabelRes(raw: String): Int? = when (raw.lowercase(Locale.ROOT)) {
    "viewer" -> R.string.settings_role_viewer
    "operator" -> R.string.settings_role_operator
    "admin" -> R.string.settings_role_admin
    "ai_delegate" -> R.string.settings_role_ai_delegate
    "ai_reviewer" -> R.string.settings_role_ai_reviewer
    "ai_researcher" -> R.string.settings_role_ai_researcher
    "auditor" -> R.string.settings_role_auditor
    else -> null
}
