package com.github.ahatem.qtranslate.ui.swing.shared.widgets

import com.formdev.flatlaf.fonts.inter.FlatInterFont
import com.formdev.flatlaf.util.FontUtils
import com.github.ahatem.qtranslate.ui.swing.testing.onEdt
import java.awt.Font
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The empty-pane hint is drawn directly, so it must not inherit a font that cannot draw it. */
class AdvancedTextPaneHintFontTest {

    private fun paneWith(font: Font, hint: String): AdvancedTextPane = onEdt {
        AdvancedTextPane(onTextChanged = {}, onTranslateRequest = {}, onListenRequest = {}).apply {
            this.font = font
            hintText = hint
        }
    }

    private fun interFont(): Font {
        FlatInterFont.installLazy()
        FontUtils.loadFontFamily(FlatInterFont.FAMILY)
        return Font(FlatInterFont.FAMILY, Font.PLAIN, 15)
    }

    @Test
    fun `a hint the pane font can draw keeps the pane font`() {
        val inter = interFont()
        val pane = paneWith(inter, "Enter text to translate…")
        assertSame(pane.font, onEdt { pane.hintFontForTest() })
    }

    @Test
    fun `an Arabic or Chinese hint falls back to a font that draws all of it`() {
        val inter = interFont()
        val checked = listOf("أدخل نصًا للترجمة…", "輸入要翻譯的文字…").map { hint ->
            assertTrue(inter.canDisplayUpTo(hint) >= 0, "the bundled Latin face must lack part of $hint")
            // A host without any font for the script cannot show the hint at all; nothing to check.
            if (FontUtils.getCompositeFont(inter.family, inter.style, inter.size).canDisplayUpTo(hint) != -1) {
                return@map false
            }
            val pane = paneWith(inter, hint)
            val chosen = onEdt { pane.hintFontForTest() }
            assertEquals(-1, chosen.canDisplayUpTo(hint), "hint font draws the whole hint $hint")
            assertEquals(pane.font.size, chosen.size, hint)
            assertEquals(pane.font.style, chosen.style, hint)
            true
        }
        assumeTrue(checked.any { it }, "host has no system font for Arabic or Chinese")
    }
}
