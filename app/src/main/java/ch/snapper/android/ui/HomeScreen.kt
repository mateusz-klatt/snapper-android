package ch.snapper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R
import ch.snapper.android.data.AlertDto
import ch.snapper.android.data.OrderDto
import ch.snapper.android.data.PositionDto
import ch.snapper.android.data.SystemSystemStatusDataDto
import ch.snapper.android.features.home.*
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

private val StatusGreen = Color(0xFF16A34A)
private val StatusAmber = Color(0xFFD97706)
private val StatusRed = Color(0xFFDC2626)

/**
 * Home in the iOS `HomeView.swift` order: wallet picker, latest alert, Market, connection row, trader status, the other
 * drill-down entry cards, open positions and recent orders. Each entry card keeps its [Route.isAllowed] gate.
 */
@Composable
internal fun HomeScreen(state: AppUiState, actions: AppActions, onOpen: (Route) -> Unit = {}) {
    val glance = HomeGlanceReducer.derive(state)
    val entries = Route.HOME_ENTRIES.filter { it.isAllowed(state.user) }
    Row(Modifier.fillMaxWidth()) { WalletSelector(state, actions) }
    glance.latestAlert?.let { LatestAlertCard(it) }
    if (Route.MARKET in entries) HomeEntryCard(Route.MARKET, glance, onOpen)
    ConnectionStatusRow(glance.badge)
    if (glance.showTraderStatus) TraderStatusSection(glance, actions.loadHome)
    entries.filter { it != Route.MARKET }.forEach { HomeEntryCard(it, glance, onOpen) }
    if (glance.showPositions && glance.openPositions.isNotEmpty()) HomePositionsCard(glance.openPositions)
    if (glance.showOrders && glance.recentOrders.isNotEmpty()) HomeRecentOrdersCard(glance.recentOrders)
}

@Composable
private fun HomeEntryCard(route: Route, glance: HomeGlanceModel, onOpen: (Route) -> Unit) {
    val (icon, subtitle) = when (route) {
        Route.MARKET -> R.drawable.ic_nav_positions to R.string.home_entry_market_subtitle
        Route.HEALTH -> R.drawable.ic_entry_health to R.string.home_entry_health_subtitle
        Route.BACKTESTS -> R.drawable.ic_entry_backtests to R.string.home_entry_backtests_subtitle
        Route.PROCESSES -> R.drawable.ic_nav_settings to R.string.home_entry_processes_subtitle
        Route.AI_REVIEWS -> R.drawable.ic_entry_ai_reviews to R.string.home_entry_ai_reviews_subtitle
        Route.STRATEGIES -> R.drawable.ic_entry_strategies to R.string.home_entry_strategies_subtitle
        Route.USERS -> R.drawable.ic_entry_users to R.string.home_entry_users_subtitle
        Route.DELEGATES -> R.drawable.ic_entry_delegates to R.string.home_entry_delegates_subtitle
        else -> error("$route is not a Home entry")
    }
    val pending = glance.pendingAiReviewCount.takeIf { route == Route.AI_REVIEWS && glance.showPendingAiCount && it > 0 }
    EntryCard(
        icon = icon,
        title = route.title,
        subtitle = subtitle,
        tag = "home.entry.${route.tag}",
        tint = if (route == Route.MARKET) financialColor(BigDecimal.ONE) else MaterialTheme.colorScheme.primary,
        badge = pending?.let { count -> { PendingBadge(count) } },
    ) { onOpen(route) }
}

/** The AI Reviews pending count, as the iOS `AiReviewsEntryCard` capsule: shown only for a non-zero count. */
@Composable
private fun PendingBadge(count: Int) {
    val label = stringResource(R.string.home_ai_reviews_pending_badge, count)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = label }.testTag("home.aiReviews.pendingCount"),
    ) {
        Text(
            NumberFormat.getIntegerInstance(LocalNumberLocale.current).format(count),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun ConnectionStatusRow(badge: HomeConnectionBadge) {
    val dotColor = when (badge.health) {
        HomeConnectionHealth.FRESH -> StatusGreen
        HomeConnectionHealth.WARNING -> StatusAmber
        HomeConnectionHealth.DISCONNECTED -> StatusRed
    }
    val base = stringResource(when (badge.label) {
        HomeConnectionLabel.CONNECTED -> R.string.home_connection_connected
        HomeConnectionLabel.CONNECTING -> R.string.home_connection_connecting
        HomeConnectionLabel.AUTHENTICATING -> R.string.home_connection_authenticating
        HomeConnectionLabel.DISCONNECTED -> R.string.home_connection_disconnected
    })
    val text = if (badge.label == HomeConnectionLabel.CONNECTED && badge.ageSeconds != null) {
        "$base · ${pluralStringResource(R.plurals.home_heartbeat_age_seconds, badge.ageSeconds, badge.ageSeconds)}"
    } else base
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {}.testTag("home.connection")) {
        Box(Modifier.size(8.dp).background(dotColor, CircleShape))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LatestAlertCard(alert: AlertDto) {
    val message = localizedAlertText(alert)
    val border = if (alert.isSafetyCritical) BorderStroke(1.dp, MaterialTheme.colorScheme.error) else null
    Card(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("home.latestAlert"), border = border) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.home_section_latest_alert), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(alert.timestamp.displayTimestamp(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (alert.isSafetyCritical) {
                Text(stringResource(R.string.safety_critical), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            Text(message.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (message.body.isNotBlank()) {
                Text(message.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TraderStatusSection(glance: HomeGlanceModel, retry: () -> Unit) {
    when {
        glance.traderStatus != null -> TraderStatusCard(glance.traderStatus, HomeGlanceReducer.statTiles(glance))
        glance.traderLoading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        glance.traderError != null -> ErrorCard(glance.traderError, retry)
    }
}

/**
 * iOS `systemStatusView`: the trader status pill, the active strategies row, then a divider over a two-column grid of
 * stat tiles. A lone tile keeps its column width, as in the iOS `LazyVGrid`.
 */
@Composable
private fun TraderStatusCard(status: SystemSystemStatusDataDto, tiles: List<HomeStat>) {
    val running = status.trader.status == "running"
    Card(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("home.traderStatus")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.system_trader), style = MaterialTheme.typography.titleMedium)
                StatusPill(systemStatusLabel(status.trader.status), if (running) StatusGreen else StatusRed)
            }
            if (!status.strategies.isNullOrEmpty()) {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.home_active_strategies), style = MaterialTheme.typography.bodyMedium)
                    Text(status.strategies.size.toString(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            if (tiles.isNotEmpty()) {
                HorizontalDivider()
                StatGrid(tiles)
            }
        }
    }
}

@Composable
private fun StatGrid(tiles: List<HomeStat>) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        tiles.chunked(HOME_STAT_COLUMNS).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { StatTile(it) }
                repeat(HOME_STAT_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One tile of the trader card's stat grid (iOS `statView`): caption label over a headline value. */
@Composable
private fun RowScope.StatTile(stat: HomeStat) {
    Column(Modifier.weight(1f).testTag(homeStatTag(stat.tile)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(homeStatLabelRes(stat.tile)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stat.value.toString(), style = MaterialTheme.typography.titleMedium)
    }
}

private const val HOME_STAT_COLUMNS = 2

/** iOS `home.section.openPositions` and `home.systemStatus.activeOrders`. */
internal fun homeStatLabelRes(tile: HomeStatTile): Int = when (tile) {
    HomeStatTile.OPEN_POSITIONS -> R.string.home_section_open_positions
    HomeStatTile.ACTIVE_ORDERS -> R.string.home_active_orders
}

internal fun homeStatTag(tile: HomeStatTile): String = "home.stat.${tile.name.lowercase(Locale.ROOT)}"

@Composable
private fun HomePositionsCard(positions: List<PositionDto>) {
    Card(Modifier.fillMaxWidth().testTag("home.positions")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_section_open_positions), style = MaterialTheme.typography.titleMedium)
            positions.forEachIndexed { index, position ->
                if (index > 0) HorizontalDivider()
                HomePositionRow(position)
            }
        }
    }
}

@Composable
private fun HomePositionRow(position: PositionDto) {
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("home.positions.row"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(position.instrument, style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.home_position_qty_at_price, position.quantity.display(), position.averagePrice.display()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(positionUsd(position.unrealizedPnl, LocalNumberLocale.current), style = MaterialTheme.typography.titleSmall, color = positionPnlColor(position))
                Text(stringResource(R.string.positions_timeline_chart_unrealized), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (position.hasStaleMark) PositionMark(position)
    }
}

@Composable
private fun HomeRecentOrdersCard(orders: List<OrderDto>) {
    Card(Modifier.fillMaxWidth().testTag("home.orders")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_section_recent_orders), style = MaterialTheme.typography.titleMedium)
            orders.forEachIndexed { index, order ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("home.orders.row"), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(order.instrument, style = MaterialTheme.typography.titleSmall)
                        Text("${tradeSideLabel(order.side)} ${order.size.display()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(orderStatusLabel(order.status), orderStatusColor(order.status))
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, tint: Color) {
    Surface(shape = MaterialTheme.shapes.small, color = tint.copy(alpha = 0.16f)) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

@Composable
private fun orderStatusColor(status: String): Color = when (status.lowercase(Locale.ROOT)) {
    "filled" -> StatusGreen
    "partially_filled" -> StatusAmber
    "cancelled", "rejected" -> StatusRed
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
