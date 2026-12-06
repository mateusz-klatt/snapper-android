package ch.snapper.android.data

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class LocaleSelectionTest {
    @Test fun unionKeepsEveryFormerLanguageAndCountryOptionExactlyOnce() {
        assertEquals(DisplayCountries.all.map { it.code }.toSet(), LocaleSelection.gridOrder.map { it.code }.toSet())
        assertEquals(45, LocaleSelection.gridOrder.size)
        assertEquals(SupportedLanguages.options.map { it.tag }.toSet(), LocaleSelection.gridOrder.map { it.catalogLanguage }.toSet())
        SupportedLanguages.options.forEach { language ->
            assertEquals(language.tag, LocaleSelection.countryFor(language.tag)?.catalogLanguage)
        }
        assertNull(LocaleSelection.countryFor("zh"))
    }

    @Test fun gridTransposesTheIosRowsIntoFifteenRowsOfThree() {
        assertEquals(15, LocaleSelection.grid.size)
        assertTrue(LocaleSelection.grid.all { it.size == 3 })
        assertEquals(listOf("ie", "cn", "cz"), LocaleSelection.grid.first().map { it.code })
        assertEquals(listOf("us", "hk", "sk"), LocaleSelection.grid[1].map { it.code })
        assertEquals(listOf("gr", "il", "am"), LocaleSelection.grid.last().map { it.code })
        assertEquals(DisplayCountries.all.take(15), LocaleSelection.grid.map { it[0] })
        assertEquals(DisplayCountries.all.drop(30), LocaleSelection.grid.map { it[2] })
        assertEquals(listOf("ie", "cn", "cz", "us", "hk", "sk"), LocaleSelection.gridOrder.take(6).map { it.code })
    }

    @Test fun oneSelectionMapsToItsCatalogLanguageAndRegion() {
        assertEquals("", LocaleSelection.languageOf(""))
        assertEquals("pl", LocaleSelection.languageOf("pl"))
        assertEquals("zh-Hant", LocaleSelection.languageOf("hk"))
        assertEquals("pt-BR", LocaleSelection.languageOf("br"))
        assertEquals("", LocaleSelection.languageOf("xx"))
        assertEquals("hk", LocaleSelection.localeOf("zh-Hant"))
        assertEquals("", LocaleSelection.localeOf(""))
        assertTrue(LocaleSelection.follows("pl", "pl"))
        assertTrue(LocaleSelection.follows("", ""))
        assertFalse(LocaleSelection.follows("en", "pl"))
        assertFalse(LocaleSelection.follows("pl", ""))
        assertEquals(Locale.forLanguageTag("zh-Hant-HK"), DisplayCountries.find("hk")?.nativeLocale)
        assertEquals("sr-Latn-RS", DisplayCountries.find("rs")?.nativeLocale?.toLanguageTag())
        assertTrue(LocaleSelection.isValid(""))
        assertTrue(LocaleSelection.isValid("ie"))
        assertFalse(LocaleSelection.isValid("en"))
        assertFalse(LocaleSelection.isValid("PL"))
    }

    @Test fun migrationFoldsLegacyLanguageAndCountryWithoutChangingTheVisibleLanguage() {
        assertEquals("", LocaleSelection.migrate("", "", "pl"))
        assertEquals("pl", LocaleSelection.migrate("pl", "", "en"))
        assertEquals("pl", LocaleSelection.migrate("pl", "pl", "en"))
        assertEquals("hk", LocaleSelection.migrate("zh-Hant", "hk", "en"))
        assertEquals("us", LocaleSelection.migrate("en", "jp", "ja"))
        assertEquals("jp", LocaleSelection.migrate("", "jp", "ja"))
        assertEquals("", LocaleSelection.migrate("", "jp", "en"))
        assertEquals("", LocaleSelection.migrate("invalid_tag", "PL", "en"))
        assertEquals("de", LocaleSelection.migrate("de", "PL", "en"))
    }

    @Test fun searchMatchesCodesTagsNativeAndLocalizedNamesInGridOrder() {
        assertEquals(LocaleSelection.gridOrder, LocaleSelection.filter("  ", Locale.ENGLISH))
        assertEquals(listOf("pl"), LocaleSelection.filter("Polska", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("de"), LocaleSelection.filter("germany", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("hk"), LocaleSelection.filter("zh-Hant", Locale.ENGLISH).map { it.code })
        assertTrue(LocaleSelection.filter("no match at all", Locale.ENGLISH).isEmpty())
    }

    @Test fun searchStillMatchesLanguageNamesNativeAndLocalized() {
        assertEquals(listOf("us"), LocaleSelection.filter("English", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("pl"), LocaleSelection.filter("Polski", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("ae"), LocaleSelection.filter("Arabic", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("jp"), LocaleSelection.filter("日本語", Locale.ENGLISH).map { it.code })
        assertEquals(listOf("cn", "hk"), LocaleSelection.filter("Chinese", Locale.ENGLISH).map { it.code })
    }

    @Test fun flagsAreRegionalIndicatorPairs() {
        assertEquals("🇵🇱", DisplayCountries.find("pl")?.flagEmoji)
        assertEquals("🇮🇸", DisplayCountries.find("is")?.flagEmoji)
        DisplayCountries.all.forEach { assertEquals(4, it.flagEmoji.length) }
    }
}
