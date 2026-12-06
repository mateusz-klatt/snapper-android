package ch.snapper.android.features.accountlanguage

import ch.snapper.android.data.LocaleSelection
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountLanguageResolverTest {
    @Test fun hebrewAndIndonesianResolveFromModernAndLegacyIsoCodes() {
        for (tag in listOf("he-IL", "id-ID")) {
            val expected = tag.substringBefore('-')
            assertEquals(expected, AccountLanguageResolver.resolve("", listOf(Locale.forLanguageTag(tag))))
        }
        @Suppress("DEPRECATION")
        val constructed = listOf(Locale("iw", "IL"), Locale("in", "ID"))
        assertEquals(listOf("he", "id"), constructed.map { AccountLanguageResolver.resolve("", listOf(it)) })
        assertEquals("he", AccountLanguageResolver.catalog("iw", "", "IL"))
        assertEquals("id", AccountLanguageResolver.catalog("in", "", "ID"))
    }

    @Test fun legacyDeviceCodesKeepIsraelAndIndonesiaThroughMigration() {
        val israel = AccountLanguageResolver.catalog("iw", "", "IL").orEmpty()
        val indonesia = AccountLanguageResolver.catalog("in", "", "ID").orEmpty()
        assertEquals("il", LocaleSelection.migrate("", "il", israel))
        assertEquals("id", LocaleSelection.migrate("", "id", indonesia))
    }
}
