package ch.snapper.android.data

import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class SupportedLanguagesTest {
    @Test fun exactCatalogTagsAreUniqueCanonicalAndHaveNativeNames() {
        val options = SupportedLanguages.options
        assertEquals(45, options.size)
        assertEquals(45, options.map { it.tag }.toSet().size)
        options.forEach {
            assertEquals(it.tag, Locale.Builder().setLanguageTag(it.tag).build().toLanguageTag())
            assertTrue(it.nativeName.isNotBlank())
        }
        assertEquals(setOf("ar", "he", "fa"), options.filter { it.isRtl }.map { it.tag }.toSet())
        assertEquals("zh-Hans", SupportedLanguages.find("zh-Hans")?.tag)
        assertEquals("zh-Hant", SupportedLanguages.find("zh-Hant")?.tag)
        assertEquals("sr-Latn", SupportedLanguages.find("sr-Latn")?.tag)
        assertNull(SupportedLanguages.find("zh"))
        assertNull(SupportedLanguages.find("unsupported"))
    }

    @Test fun everySupportedLanguageHasMatchingValuesFolderAndNoExtraCatalogsExist() {
        val resDir = listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory }
            ?: error("Could not locate src/main/res from ${File(".").absolutePath}")
        val candidatesByTag = SupportedLanguages.options.associate { option ->
            val candidates = when (option.tag) {
                "en" -> listOf("values")
                "id" -> listOf("values-in", "values-b+id")
                "he" -> listOf("values-iw", "values-b+he")
                else -> listOf("values-${option.tag}", "values-b+${option.tag.replace('-', '+')}")
            }
            option.tag to candidates
        }
        candidatesByTag.forEach { (tag, candidates) ->
            assertTrue(
                "Missing strings.xml values folder for '$tag' (checked ${candidates.joinToString()})",
                candidates.any { resDir.resolve("$it/strings.xml").isFile },
            )
        }
        val expectedFolders = candidatesByTag.values.flatten().toSet()
        val actualLocaleFolders = resDir.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
            .map { it.name }
            .toSet()
        assertTrue(
            "Unexpected locale values folders: ${actualLocaleFolders - expectedFolders}",
            (actualLocaleFolders - expectedFolders).isEmpty(),
        )
    }
}
