package ch.snapper.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.BuildConfig
import ch.snapper.android.R
import ch.snapper.android.data.LocaleSelection
import ch.snapper.android.data.OrderScope

/**
 * Settings in the iOS `SettingsView.swift` order: Language, Financial colors, Account, Connection, Notifications,
 * App info, then Logout. Each group is a [SettingsSection].
 */
@Composable
internal fun SettingsScreen(state: AppUiState, actions: AppActions, open: (Route) -> Unit) {
    val sessionScope = state.user?.let { Triple(OrderScope.from(it), it.primaryOperatorPublicId, it.delegatePublicId) }
    var confirmation by remember(state.backendUrl, sessionScope) { mutableStateOf<AccountConfirmation?>(null) }
    var pendingBackend by remember(state.backendUrl, state.user?.publicId) { mutableStateOf("") }
    SettingsSection(R.string.settings_section_language, "language") {
        LocaleSwitcher(LocaleSelection.localeOf(state.language), actions.selectLocale)
        FormattingRegionPreference(state.language, state.displayPreferences.countryCode, actions.selectFormattingRegion)
        AccountLanguageStatusContent(state.accountLanguage, actions.retryAccountLanguage)
    }
    SettingsSection(R.string.settings_section_financial_color, "financialColor") {
        FinancialColorContent(state.displayPreferences, actions.selectFinancialColor)
    }
    SettingsSection(R.string.settings_section_account, "account") {
        state.user?.let { AccountSettingsContent(it) }
        NavRow(R.string.desk_nav_title, "settings.desks") { open(Route.DESKS) }
    }
    SettingsSection(R.string.settings_section_connection, "connection") {
        SettingsValueRow(R.string.settings_connection_backend, state.backendUrl)
        Text(stringResource(R.string.backend_warning), style = MaterialTheme.typography.bodySmall)
        BackendEditor(state.backendUrl) { value -> pendingBackend = value; confirmation = AccountConfirmation.CHANGE_BACKEND }
    }
    SettingsSection(R.string.settings_section_notifications, "notifications") {
        PushSettingsContent(
            state.push, actions.push,
            DeviceRuleCatalog(state.desks, state.snapshot?.wallets, state.isLoading, actions.desks.reload, actions.refresh),
        )
        NavRow(R.string.settings_notification_preferences, "settings.notificationPreferences") { open(Route.NOTIFICATIONS) }
    }
    SettingsSection(R.string.settings_section_app_info, "appInfo") {
        SettingsValueRow(R.string.settings_app_info_version, BuildConfig.VERSION_NAME)
        SettingsValueRow(R.string.settings_app_info_build, BuildConfig.VERSION_CODE.toString())
        PrivacyPolicyLink()
    }
    SettingsSection(null, "logout") {
        TextButton(
            onClick = { confirmation = AccountConfirmation.LOGOUT },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth().testTag("settings.logout"),
        ) { Text(stringResource(R.string.logout), textAlign = TextAlign.Center) }
    }
    confirmation?.let { kind ->
        AccountSettingsConfirmation(kind, state.isLoading || state.orders.isSubmitting, { confirmation = null },
            orderUnresolved = state.orders.unresolved != null) {
            confirmation = null
            if (kind == AccountConfirmation.LOGOUT) actions.logout() else actions.saveBackend(pendingBackend)
        }
    }
}

/**
 * One group of an iOS inset-grouped list: an optional secondary-styled header above a rounded surface holding the rows.
 * The group is tagged `settings.section.<tag>` and its header `settings.section.<tag>.header`.
 */
@Composable
internal fun SettingsSection(@StringRes title: Int?, tag: String, content: @Composable ColumnScope.() -> Unit) =
    GroupedSection(title, "settings.section.$tag", content = content)

/**
 * An iOS inset-grouped section tagged [tag], with its optional header tagged `<tag>.header` and optional footer tagged
 * `<tag>.footer`. The header is a semantic heading, as iOS Section headers, so TalkBack can jump between sections.
 */
@Composable
internal fun GroupedSection(
    @StringRes title: Int?,
    tag: String,
    @StringRes footer: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        title?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() }.testTag("$tag.header"),
            )
        }
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
        footer?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("$tag.footer"),
            )
        }
    }
}

/** A label-left, value-right row, as the iOS `HStack { Text; Spacer; Text.secondary }` rows. */
@Composable
internal fun SettingsValueRow(@StringRes label: Int, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}
