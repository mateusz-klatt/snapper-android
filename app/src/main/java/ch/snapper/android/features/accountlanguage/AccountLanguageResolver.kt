package ch.snapper.android.features.accountlanguage

import ch.snapper.android.data.SupportedLanguages
import java.util.Locale

object AccountLanguageResolver {
    /** Explicit choices must already be canonical; system choice resolves independently of display country. */
    fun resolve(choice: String, deviceLocales: List<Locale>): String? {
        if (choice.isNotEmpty()) return SupportedLanguages.find(choice)?.tag
        return deviceLocales.firstNotNullOfOrNull(::catalog) ?: "en"
    }

    private fun catalog(locale: Locale): String? {
        val exact = locale.stripExtensions().toLanguageTag()
        SupportedLanguages.find(exact)?.let { return it.tag }
        return catalog(locale.language, locale.script, locale.country)
    }

    /**
     * Maps a language code to a catalog. Android before API 35 reports Hebrew and Indonesian as the legacy ISO codes
     * "iw" and "in", which iOS `LocaleResolver` also normalizes, so they must not fall through as unsupported.
     */
    internal fun catalog(language: String, script: String, country: String): String? {
        val tag = when (language) {
            "zh" -> if (script != "Hans" && (script == "Hant" || country in setOf("TW", "HK", "MO"))) "zh-Hant" else "zh-Hans"
            "sr" -> "sr-Latn"
            "pt" -> "pt-BR"
            "no", "nb" -> "nb"
            "tl", "fil" -> "fil"
            "iw" -> "he"
            "in" -> "id"
            else -> language
        }
        return SupportedLanguages.find(tag)?.tag
    }
}
