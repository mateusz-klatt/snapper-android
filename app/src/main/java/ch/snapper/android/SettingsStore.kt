package ch.snapper.android

import android.content.Context
import ch.snapper.android.data.DisplayPreferences
import ch.snapper.android.data.FinancialColorPreference
import ch.snapper.android.data.LocaleSelection
import ch.snapper.android.features.accountlanguage.AccountLanguageResolver
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** [language] and [DisplayPreferences.countryCode] are always one combined locale; see [withLocale]. */
data class ClientPreferences(val backendUrl: String?, val language: String = "", val displayPreferences: DisplayPreferences = DisplayPreferences()) {
    /** The same preferences with [code] (a country, or "" for the system default) as the combined locale. */
    fun withLocale(code: String): ClientPreferences =
        copy(language = LocaleSelection.languageOf(code), displayPreferences = displayPreferences.copy(countryCode = code))
}

interface SettingsStore {
    val preferences: Flow<ClientPreferences>
    suspend fun setBackendUrl(origin: String)
    suspend fun updateDisplayPreferences(transform: (DisplayPreferences) -> DisplayPreferences): DisplayPreferences
    /** Persists the combined locale: a [ch.snapper.android.data.DisplayCountries] code, or "" for the system default. */
    suspend fun setLocale(code: String)
}

/** Stored keys of the combined locale and of the separate Language and Country choices it replaced. */
internal object LocaleKeys {
    val locale = stringPreferencesKey("locale")
    val language = stringPreferencesKey("language")
    val country = stringPreferencesKey("display_country")

    /**
     * The combined locale in [values]. Before [LegacyLocaleMigration] has run, it is derived from the legacy pair the
     * same way, so a store opened without the migration still reads the user's choice.
     */
    fun read(values: Preferences, deviceLanguage: () -> String): String = values[locale]
        ?.takeIf(LocaleSelection::isValid)
        ?: if (values.contains(locale)) "" else LocaleSelection.migrate(values[language].orEmpty(), values[country].orEmpty(), deviceLanguage())

    /** Writes [code], mirroring it into the legacy keys so an older build still reads a consistent pair. */
    fun write(values: MutablePreferences, code: String) {
        require(LocaleSelection.isValid(code))
        values[locale] = code
        values[language] = LocaleSelection.languageOf(code)
        values[country] = code
    }
}

/** One-time fold of the separate Language and Country keys into the combined [LocaleKeys.locale] key. */
internal class LegacyLocaleMigration(private val deviceLanguage: () -> String) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean = !currentData.contains(LocaleKeys.locale)
    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        LocaleKeys.write(this, LocaleKeys.read(currentData, deviceLanguage))
    }
    override suspend fun cleanUp() = Unit
}

/** The catalog language "System default" resolves to, exactly as the UI resolves it. */
internal fun systemCatalogLanguage(locales: List<Locale>): String = AccountLanguageResolver.resolve("", locales) ?: "en"

private val Context.settingsDataStore by preferencesDataStore(name = "snapper_settings",
    produceMigrations = { context -> listOf(LegacyLocaleMigration { systemCatalogLanguage(applicationLanguages(context)) }) })

class DataStoreSettings internal constructor(
    private val store: DataStore<Preferences>,
    private val deviceLanguage: () -> String = { systemCatalogLanguage(listOf(Locale.getDefault())) },
) : SettingsStore {
    constructor(context: Context) : this(context.applicationContext.settingsDataStore,
        { systemCatalogLanguage(applicationLanguages(context)) })
    private val backendKey = stringPreferencesKey("backend_origin")
    private val financialColorKey = stringPreferencesKey("financial_color")

    override val preferences: Flow<ClientPreferences> = store.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { ClientPreferences(it[backendKey], LocaleSelection.languageOf(locale(it)), displayPreferences(it)) }

    private fun locale(values: Preferences): String = LocaleKeys.read(values, deviceLanguage)

    private fun displayPreferences(values: Preferences): DisplayPreferences = DisplayPreferences(
        countryCode = locale(values),
        financialColor = values[financialColorKey]?.let(FinancialColorPreference::parse) ?: FinancialColorPreference.AUTO,
    )

    /** Writes only the financial color; the country belongs to the combined locale, which only [setLocale] changes. */
    override suspend fun updateDisplayPreferences(transform: (DisplayPreferences) -> DisplayPreferences): DisplayPreferences {
        val committed = store.edit { values ->
            values[financialColorKey] = transform(displayPreferences(values)).financialColor.wireValue
        }
        return displayPreferences(committed)
    }

    override suspend fun setBackendUrl(origin: String) {
        store.edit { it[backendKey] = origin }
    }

    override suspend fun setLocale(code: String) {
        require(LocaleSelection.isValid(code))
        store.edit { LocaleKeys.write(it, code) }
    }
}
