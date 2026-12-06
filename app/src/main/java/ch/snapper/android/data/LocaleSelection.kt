package ch.snapper.android.data

import java.util.Locale

/**
 * One combined locale choice, following iOS `AppLocale`: a country code from [DisplayCountries] selects both the
 * translation catalog ([DisplayCountry.catalogLanguage]) and the formatting region. The empty code is Android's
 * "System default", which keeps following the device for both. Every [SupportedLanguages] tag belongs to exactly one
 * country, so no language Android offered before is lost by choosing countries.
 */
object LocaleSelection {
    /** Rows of the iOS `LocaleSwitcherFocus` grid: 15 rows of 3, the columns being AppLocale's row1, row2 and row3. */
    val grid: List<List<DisplayCountry>> = DisplayCountries.all.chunked(ROW_COUNT).let { columns ->
        List(ROW_COUNT) { row -> columns.map { it[row] } }
    }

    /** Every option in the order the grid shows it, row by row. */
    val gridOrder: List<DisplayCountry> = grid.flatten()

    fun isValid(code: String): Boolean = code.isEmpty() || DisplayCountries.find(code) != null

    /** Catalog language of [code], or "" (follow the device) for the system default. */
    fun languageOf(code: String): String = DisplayCountries.find(code)?.catalogLanguage.orEmpty()

    /** The locale code whose catalog is [language] ("" for the system default), the inverse of [languageOf]. */
    fun localeOf(language: String): String = countryFor(language)?.code.orEmpty()

    /** Whether the formatting region [country] follows the locale of [language] rather than overriding it. */
    fun follows(language: String, country: String): Boolean = country == localeOf(language)

    /** The single country whose catalog is [language]. */
    fun countryFor(language: String): DisplayCountry? = DisplayCountries.all.firstOrNull { it.catalogLanguage == language }

    /**
     * Folds the former independent Language and Country choices into one code without changing the language the user
     * sees. An explicit language wins: its stored country survives only when it uses that language (as iOS
     * `LocaleResolver` keeps a region only with its own language); otherwise the language's own country is chosen. A
     * country without a language survives only when its language is the device's ([deviceLanguage]); otherwise the
     * choice stays the system default, because selecting it would switch the app's language.
     */
    fun migrate(language: String, country: String, deviceLanguage: String): String {
        val explicit = SupportedLanguages.find(language)?.tag
        val stored = DisplayCountries.find(country)
        val effective = explicit ?: deviceLanguage
        if (stored != null && stored.catalogLanguage == effective) return stored.code
        return explicit?.let(::countryFor)?.code.orEmpty()
    }

    /**
     * Search, in grid order, by country code, catalog tag, the country's native and [displayLanguage] names, and the
     * catalog language's native and [displayLanguage] names, so the former Language picker's queries still match.
     */
    fun filter(query: String, displayLanguage: Locale): List<DisplayCountry> {
        val needle = query.trim()
        if (needle.isEmpty()) return gridOrder
        return gridOrder.filter { country ->
            val language = Locale.forLanguageTag(country.catalogLanguage)
            listOf(country.code, country.catalogLanguage, country.nativeName, country.localizedName(displayLanguage),
                language.getDisplayName(language), language.getDisplayName(displayLanguage))
                .any { it.contains(needle, ignoreCase = true) }
        }
    }

    private const val ROW_COUNT = 15
}
