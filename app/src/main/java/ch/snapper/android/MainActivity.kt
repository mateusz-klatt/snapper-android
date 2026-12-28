package ch.snapper.android

import android.content.res.Configuration
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ch.snapper.android.data.SessionRepository
import ch.snapper.android.features.accountlanguage.AccountLanguageResolver
import ch.snapper.android.ui.SnapperApp
import ch.snapper.android.ui.SnapperTheme
import ch.snapper.android.ui.LocalNumberLocale
import ch.snapper.android.ui.LocalFinancialColorConvention
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.time.ZoneId
import ch.snapper.android.ui.LocalDisplayTimeZone

class MainActivity : ComponentActivity() {
    private val displayTimeZone = mutableStateOf(ZoneId.systemDefault())
    private val model: SnapperViewModel by viewModels {
        viewModelFactory {
            initializer {
                val appContext = application.applicationContext
                SnapperViewModel(
                    settings = (application as SnapperApplication).settings,
                    sessionFactory = { origin -> SessionRepository.create(appContext, origin, BuildConfig.DEBUG) },
                    defaultOrigin = BuildConfig.DEFAULT_BACKEND_URL,
                    allowLocalHttp = BuildConfig.DEBUG,
                    deviceLanguages = { applicationLanguages(appContext) },
                    pushPlatform = (application as SnapperApplication).push,
                    pendingOrders = (application as SnapperApplication).pendingOrders,
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ch.snapper.android.features.push.AndroidPushPlatform.hint(intent)?.let(model::openPushHint)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            LocalizedContent(state.language) {
                val request = state.savedSessionUnlockRequest
                val title = stringResource(R.string.sign_in)
                LaunchedEffect(request) {
                    if (request == null) return@LaunchedEffect
                    lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
                    val authenticated = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        authenticateSavedSession(title)
                    model.completeSavedSessionUnlock(request, authenticated)
                }
                CompositionLocalProvider(
                    LocalNumberLocale provides state.displayPreferences.formattingLocale(),
                    LocalDisplayTimeZone provides displayTimeZone.value,
                    LocalFinancialColorConvention provides state.displayPreferences.convention(),
                ) {
                    SnapperTheme { SnapperApp(state, model.actions) }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        ch.snapper.android.features.push.AndroidPushPlatform.hint(intent)?.let(model::openPushHint)
    }

    override fun onStart() {
        super.onStart()
        displayTimeZone.value = ZoneId.systemDefault()
        model.onForeground()
    }

    override fun onStop() {
        model.onBackground()
        super.onStop()
    }

    /**
     * Asks for the device credential or a strong biometric, which makes the saved session's key usable again.
     *
     * The result is only a hint to try the decryption once more. Android Keystore decides: it refuses the private key
     * unless the user really authenticated within the key's window, so a wrong `true` opens nothing. The prompt gets no
     * `CryptoObject`, because that needs a key with one authentication per use, and then every cold start would ask.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun authenticateSavedSession(title: String): Boolean = suspendCancellableCoroutine { result ->
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = getSystemService(BiometricManager::class.java)
        if (manager?.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            result.resume(false)
            return@suspendCancellableCoroutine
        }
        val cancellation = CancellationSignal()
        result.invokeOnCancellation { cancellation.cancel() }
        BiometricPrompt.Builder(this)
            .setTitle(title)
            .setAllowedAuthenticators(authenticators)
            .build()
            .authenticate(cancellation, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(authentication: BiometricPrompt.AuthenticationResult) {
                    if (result.isActive) result.resume(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (result.isActive) result.resume(false)
                }
            })
    }
}

@Composable
private fun LocalizedContent(language: String, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val activityResultRegistryOwner = checkNotNull(LocalActivityResultRegistryOwner.current)
    val configuration = LocalConfiguration.current
    val localized = remember(context, configuration, language) {
        val resolved = AccountLanguageResolver.resolve(language, applicationLanguages(context)) ?: "en"
        val copy = Configuration(configuration)
        copy.setLocale(Locale.forLanguageTag(resolved))
        context.createConfigurationContext(copy)
    }
    val direction = if (localized.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }
    CompositionLocalProvider(
        LocalActivity provides activity,
        LocalActivityResultRegistryOwner provides activityResultRegistryOwner,
        LocalContext provides localized,
        LocalConfiguration provides localized.resources.configuration,
        LocalLayoutDirection provides direction,
        content = content,
    )
}

internal fun applicationLanguages(context: Context): List<Locale> {
    val locales = context.applicationContext.resources.configuration.locales
    return List(locales.size()) { locales[it] }
}
