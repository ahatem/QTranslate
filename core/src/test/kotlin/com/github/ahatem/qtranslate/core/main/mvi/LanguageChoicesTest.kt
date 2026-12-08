package com.github.ahatem.qtranslate.core.main.mvi

import com.github.ahatem.qtranslate.api.language.LanguageCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pinned Languages is a target-language preference: it narrows what the user can translate
 * *into*, and never what they can translate *from*.
 *
 * The hint on the settings page has always said "languages to show in the target language
 * picker". The implementation used to narrow every picker instead, which hid source languages
 * the user had not asked to hide, so the two now agree. The main window and Quick Translate both
 * read these rules; `QuickTranslatePinnedLanguagesTest` in `:ui-swing` checks the popup's mapping.
 */
class LanguageChoicesTest {

    private val all = listOf("auto", "en", "es", "eu", "ru", "uk").map(::LanguageCode)
    private val state = MainState(availableLanguages = all, targetLanguage = LanguageCode("en"))

    @Test
    fun `no pinned languages offers every language`() {
        val choices = state.languageChoices(emptyList())
        assertEquals(all, choices.sourceLanguages, "the source picker offers everything, Auto included")
        assertEquals(
            all.filter { it != LanguageCode.AUTO },
            choices.targetLanguages,
            "Auto is never a target",
        )
    }

    @Test
    fun `pins narrow the target picker and leave the source picker alone`() {
        val choices = state.languageChoices(listOf("ru", "es"))
        assertEquals(all, choices.sourceLanguages, "pinning a language never removes a source language")
        assertEquals(
            listOf("en", "es", "ru").map(::LanguageCode),
            choices.targetLanguages,
            "pinned targets keep the translator's order, and the language in use stays available",
        )
    }

    @Test
    fun `the current target stays selectable even when it is not pinned`() {
        val choices = MainState(availableLanguages = all, targetLanguage = LanguageCode("uk"))
            .languageChoices(listOf("en"))
        assertTrue(
            LanguageCode("uk") in choices.targetLanguages,
            "the picker must never hide the language the translation actually uses",
        )
        assertEquals(listOf("en", "uk").map(::LanguageCode), choices.targetLanguages)
    }

    @Test
    fun `a pin the translator does not support contributes nothing`() {
        val choices = state.languageChoices(listOf("ja", "en"))
        assertEquals(listOf("en").map(::LanguageCode), choices.targetLanguages)
    }
}
