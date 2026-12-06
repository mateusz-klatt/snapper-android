package ch.snapper.android.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import ch.snapper.android.AppActions
import ch.snapper.android.AppUiState
import ch.snapper.android.R

/**
 * The password field declares [password] semantics explicitly (#31) instead of relying on the field implementation
 * inferring it from [PasswordVisualTransformation]: accessibility services and `uiautomator` then mask the node, and
 * its `EditableText` carries only the transformed bullets, never the raw secret.
 */
@Composable
internal fun LoginScreen(state: AppUiState, actions: AppActions) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LocaleSwitcher(ch.snapper.android.data.LocaleSelection.localeOf(state.language), actions.selectLocale)
        Image(painterResource(R.drawable.snapper_logo), contentDescription = null, modifier = Modifier.size(80.dp))
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
        Text(stringResource(R.string.subtitle))
        OutlinedTextField(username, { username = it }, label = { Text(stringResource(R.string.username)) },
            singleLine = true, modifier = Modifier.fillMaxWidth().testTag("login.username").semantics { contentType = ContentType.Username })
        OutlinedTextField(password, { password = it }, label = { Text(stringResource(R.string.password)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("login.password").semantics { password(); contentType = ContentType.Password })
        state.error?.let { ErrorCard(it, actions.clearError, R.string.dismiss) }
        Button(onClick = { actions.login(username.trim(), password) },
            enabled = !state.isLoading && username.isNotBlank() && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("login.signIn")) {
            Text(stringResource(if (state.isLoading) R.string.loading else R.string.sign_in))
        }
        Text(
            stringResource(R.string.session_retention_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        AdvancedBackendSection(state.backendUrl, actions.saveBackend)
        PrivacyPolicyLink()
    }
}

/**
 * iOS parity: the backend URL editor sits in a disclosure that always starts collapsed.
 * The draft is hoisted here so collapsing the section does not drop unsaved input; it resets when the saved URL changes.
 */
@Composable
private fun AdvancedBackendSection(backend: String, save: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(backend) { mutableStateOf(backend) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag("login.advanced")) {
            Text(
                stringResource(R.string.login_advanced),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                painterResource(if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded) BackendEditor(backend, draft, { draft = it }, save)
    }
}

@Composable
internal fun BackendEditor(backend: String, save: (String) -> Unit) {
    var draft by rememberSaveable(backend) { mutableStateOf(backend) }
    BackendEditor(backend, draft, { draft = it }, save)
}

@Composable
internal fun BackendEditor(backend: String, draft: String, onDraftChange: (String) -> Unit, save: (String) -> Unit) {
    LocalNetworkAccess()
    OutlinedTextField(draft, onDraftChange, label = { Text(stringResource(R.string.backend)) },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().testTag("settings.backend"))
    TextButton(onClick = { save(draft.trim()) }, enabled = draft.trim() != backend) {
        Text(stringResource(R.string.save))
    }
}
