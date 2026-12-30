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

    @Test fun supportedLanguagesMatchCatalogFileInExactOrder() {
        val catalogFile = listOf(File("supported-languages.txt"), File("app/supported-languages.txt"))
            .firstOrNull { it.isFile }
            ?: error("Could not locate supported-languages.txt from ${File(".").absolutePath}")
        val fileTags = catalogFile.readLines()
        assertTrue(fileTags.isNotEmpty())
        assertTrue(fileTags.all { it.isNotEmpty() && it == it.trim() })
        assertEquals(fileTags, SupportedLanguages.options.map { it.tag })
    }

    @Test fun everySupportedLanguageHasExactlyOneValuesFolderAndNoExtraCatalogsExist() {
        val resDir = listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory }
            ?: error("Could not locate src/main/res from ${File(".").absolutePath}")
        val matchedByTag = SupportedLanguages.options.associate { option ->
            val candidates = when (option.tag) {
                "en" -> listOf("values")
                "id" -> listOf("values-in", "values-b+id")
                "he" -> listOf("values-iw", "values-b+he")
                else -> buildList {
                    val parts = option.tag.split('-')
                    if (parts.size == 1) {
                        add("values-${option.tag}")
                        add("values-b+${option.tag}")
                    } else {
                        if (parts.size == 2 && parts[1].length == 2 && parts[1].all(Char::isUpperCase)) {
                            add("values-${parts[0]}-r${parts[1]}")
                        }
                        add("values-b+${option.tag.replace('-', '+')}")
                    }
                }
            }
            val matches = candidates.filter { resDir.resolve("$it/strings.xml").isFile }
            assertEquals(
                "Expected exactly 1 strings.xml values folder for '${option.tag}' (candidates: $candidates, found: $matches)",
                1,
                matches.size,
            )
            option.tag to matches.single()
        }
        matchedByTag.forEach { (tag, folder) ->
            val strings = resDir.resolve("$folder/strings.xml").readText(Charsets.UTF_8)
            for (resource in listOf("push_preview_title", "push_preview_privacy")) {
                assertTrue("$tag missing $resource", Regex("""<string name="$resource">[^<]+</string>""").containsMatchIn(strings))
            }
            if (tag == "pl") assertTrue(strings.contains("Po włączeniu powiadomienia na tym urządzeniu"))
        }
        val expectedFolders = matchedByTag.values.toSet()
        assertEquals(SupportedLanguages.options.size, expectedFolders.size)
        val actualLocaleFolders = resDir.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
            .map { it.name }
            .toSet()
        assertEquals(emptySet<String>(), actualLocaleFolders - expectedFolders)
    }
}
