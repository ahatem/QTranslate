package com.github.ahatem.qtranslate.ui.swing.settings.panels

import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The command list's accessibility strings in every shipped locale: never the raw key, an empty
 * label or an unsubstituted `%s`. Every bundled translation carries its own text for them, so a
 * locale that shows the English instead has lost its translation.
 */
class KeyboardPanelLocalizationFallbackTest {

    private val keys = listOf(
        "settings_hotkeys.column_actions",
        "settings_hotkeys.command_list_accessible_name",
        "settings_hotkeys.row_actions_accessible_name",
        "settings_hotkeys.row_actions_accessible_description",
    )

    @Test
    fun `every shipped locale shows its own text and never the key`() {
        val tags = shippedLanguageTags()
        assertTrue(tags.size >= 15, "expected the shipped locales, found $tags")
        for (tag in tags.filterNot { it.startsWith("en") }) {
            val localizer = shippedLocalizerFor(tag)
            val file = java.io.File(shippedLanguagesDirectory(), "$tag.toml").readText()
            for (key in keys) {
                val text = localizer.getString(key)
                assertNotEquals(key, text, "$tag leaks the key for $key")
                assertTrue(text.isNotBlank(), "$tag renders an empty label for $key")
                // Compared with the file rather than with English: "Actions" is also French.
                val name = key.substringAfter('.')
                assertTrue(
                    Regex("(?m)^$name\\s*=").containsMatchIn(file),
                    "$tag has no translation of $key and falls back to English",
                )
            }
        }
    }

    @Test
    fun `the row actions description substitutes the command in every locale`() {
        for (tag in shippedLanguageTags()) {
            val text = shippedLocalizerFor(tag)
                .getString("settings_hotkeys.row_actions_accessible_description", "Translate")
            assertTrue(
                text.contains("Translate") && !text.contains("%s"),
                "$tag left the placeholder unformatted: $text",
            )
        }
    }
}
