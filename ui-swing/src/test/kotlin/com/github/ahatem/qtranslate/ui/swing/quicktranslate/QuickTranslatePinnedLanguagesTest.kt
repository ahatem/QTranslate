package com.github.ahatem.qtranslate.ui.swing.quicktranslate

import com.github.ahatem.qtranslate.api.core.Logger
import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.core.localization.LanguageTomlParser
import com.github.ahatem.qtranslate.core.localization.LocalizationManager
import com.github.ahatem.qtranslate.core.main.mvi.MainState
import com.github.ahatem.qtranslate.core.settings.data.Configuration
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Quick Translate popup must not disagree with the main window about Pinned Languages. The
 * rules themselves are covered by `LanguageChoicesTest` in `:core`; this checks that the popup's
 * state reads them.
 */
class QuickTranslatePinnedLanguagesTest {

    private class SilentLogger : Logger {
        override fun debug(message: String) = Unit
        override fun info(message: String) = Unit
        override fun warn(message: String) = Unit
        override fun error(message: String, error: Throwable?) = Unit
    }

    private val all = listOf("auto", "en", "es", "eu", "ru", "uk").map(::LanguageCode)
    private val state = MainState(availableLanguages = all, targetLanguage = LanguageCode("en"))

    @Test
    fun `the quick translate popup uses the same target semantics`() {
        val dir = java.nio.file.Files.createTempDirectory("qtranslate-pinned-test").toFile()
        val dialogState = buildQuickTranslateDialogState(
            state,
            Configuration(pinnedLanguages = listOf("en", "es")),
            LocalizationManager(dir, LanguageTomlParser(), SilentLogger())
        )
        assertEquals(all, dialogState.availableLanguages, "the popup's source picker stays complete")
        assertEquals(listOf("en", "es").map(::LanguageCode), dialogState.targetLanguages)
    }
}
