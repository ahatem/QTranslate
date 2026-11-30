package com.github.ahatem.qtranslate.ui.swing.ocr

import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.api.ocr.ImageData
import com.github.ahatem.qtranslate.core.ocr.OcrProviderInfo
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceError
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceState
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.KeyStroke
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class OcrWorkspacePoliciesTest {
    private val provider = OcrProviderInfo(
        id = "ocr",
        name = "OCR",
        iconPath = null,
        languages = listOf(LanguageCode.ENGLISH),
        isLoadingLanguages = false,
    )
    private val image = ImageData(byteArrayOf(1), "png", 10, 10)
    private val ready = OcrWorkspaceState(providers = listOf(provider), providerId = "ocr", image = image)

    @Test
    fun `a missing provider is explained before and after an image arrives`() {
        val beforeImage = ocrStatus(OcrWorkspaceState())
        assertEquals("ocr_workspace.no_provider", beforeImage.key)
        assertNotEquals(OcrStatusTone.ERROR, beforeImage.tone, "nothing has failed yet")

        val afterImage = ocrStatus(OcrWorkspaceState(image = image, error = OcrWorkspaceError.NoProvider))
        assertEquals("ocr_workspace.no_provider", afterImage.key)
        assertEquals(OcrStatusTone.ERROR, afterImage.tone)
    }

    @Test
    fun `work in flight outranks errors`() {
        assertEquals(OcrStatusTone.BUSY, ocrStatus(ready.copy(isRecognizing = true, error = OcrWorkspaceError.Timeout)).tone)
        assertEquals("ocr_workspace.loading_image", ocrStatus(OcrWorkspaceState(isLoadingImage = true)).key)
        val failed = ocrStatus(ready.copy(error = OcrWorkspaceError.Failed("detail")))
        assertEquals("ocr_workspace.recognition_failed", failed.key)
        assertEquals("ocr_workspace.no_text_found", ocrStatus(ready.copy(error = OcrWorkspaceError.NoText)).key)
    }

    @Test
    fun `a finished recognition names its language instead of a vague ready`() {
        val known = ocrStatus(ready.copy(recognizedText = "text", recognizedLanguage = LanguageCode.JAPANESE))
        assertEquals("ocr_workspace.recognized_language", known.key)
        assertEquals(LanguageCode.JAPANESE, known.language)
        assertEquals("ocr_workspace.recognized", ocrStatus(ready.copy(recognizedText = "text")).key)
        assertEquals("ocr_workspace.recognized", ocrStatus(ready.copy(recognizedText = "text", recognizedLanguage = LanguageCode.AUTO)).key)
        assertEquals("ocr_workspace.edited", ocrStatus(ready.copy(recognizedText = "text", isEdited = true)).key)
        assertEquals("ocr_workspace.ready", ocrStatus(ready.copy(image = null)).key)
        assertEquals("ocr_workspace.no_text", ocrStatus(ready).key)
    }

    @Test
    fun `escape stops recognition, then this window's translation, and only then closes`() {
        assertEquals(OcrEscapeAction.CANCEL_RECOGNITION, resolveOcrEscape(isRecognizing = true, isTranslating = true))
        assertEquals(OcrEscapeAction.CANCEL_TRANSLATION, resolveOcrEscape(isRecognizing = false, isTranslating = true))
        assertEquals(OcrEscapeAction.CLOSE, resolveOcrEscape(isRecognizing = false, isTranslating = false))
    }

    @Test
    fun `file choosers stay reachable while typing but a chord never discards typed edits`() {
        for (shortcut in listOf(OcrShortcut.OPEN_IMAGE, OcrShortcut.SAVE_IMAGE)) {
            assertTrue(ocrShortcutAllowed(shortcut, editingText = true, textEdited = true), shortcut.name)
        }
        assertTrue(ocrShortcutAllowed(OcrShortcut.RECOGNIZE, editingText = true, textEdited = false))
        assertFalse(ocrShortcutAllowed(OcrShortcut.RECOGNIZE, editingText = true, textEdited = true))
        assertTrue(ocrShortcutAllowed(OcrShortcut.RECOGNIZE, editingText = false, textEdited = true))
        assertFalse(ocrShortcutAllowed(OcrShortcut.PASTE_IMAGE, editingText = true, textEdited = false), "Ctrl+V belongs to the editor")
        assertTrue(ocrShortcutAllowed(OcrShortcut.PASTE_IMAGE, editingText = false, textEdited = false))
    }

    @Test
    fun `paste in the editor keeps text as text and turns an image-only clipboard into the image`() {
        assertEquals(OcrPasteTarget.TEXT, resolveOcrPaste(clipboardHasText = true, clipboardHasImage = true))
        assertEquals(OcrPasteTarget.TEXT, resolveOcrPaste(clipboardHasText = true, clipboardHasImage = false))
        assertEquals(OcrPasteTarget.TEXT, resolveOcrPaste(clipboardHasText = false, clipboardHasImage = false))
        assertEquals(OcrPasteTarget.IMAGE, resolveOcrPaste(clipboardHasText = false, clipboardHasImage = true))
    }

    @Test
    fun `tooltips name the bound chord`() {
        val stroke = KeyStroke.getKeyStroke(KeyEvent.VK_R, InputEvent.CTRL_DOWN_MASK)
        val tooltip = withShortcut("Recognize", stroke)
        assertTrue(tooltip.startsWith("Recognize ("), tooltip)
        assertTrue(tooltip.endsWith("+${KeyEvent.getKeyText(KeyEvent.VK_R)})"), tooltip)
        assertEquals("Fit (${KeyEvent.getKeyText(KeyEvent.VK_F1)})", withShortcut("Fit", KeyStroke.getKeyStroke(KeyEvent.VK_F1, 0)))
    }

    private val second = provider.copy(id = "second", name = "Second")

    @Test
    fun `no text found offers another language and service only when there is one`() {
        val single = ocrBanner(ready.copy(error = OcrWorkspaceError.NoText))!!
        assertEquals("ocr_workspace.no_text_found", single.key)
        assertEquals(OcrStatusTone.ERROR, single.tone)
        assertEquals(emptyList<OcrFix>(), single.fixes, "one service with one language has nothing to switch to")

        val choices = ocrBanner(
            ready.copy(
                error = OcrWorkspaceError.NoText,
                providers = listOf(provider, second),
                languages = listOf(LanguageCode.ENGLISH, LanguageCode.JAPANESE),
            )
        )!!
        assertEquals(listOf(OcrFix.CHANGE_LANGUAGE, OcrFix.CHANGE_SERVICE), choices.fixes)
    }

    @Test
    fun `a failed or timed out recognition can be tried again`() {
        val failed = ocrBanner(ready.copy(error = OcrWorkspaceError.Failed("detail"), providers = listOf(provider, second)))!!
        assertEquals("ocr_workspace.recognition_failed", failed.key)
        assertEquals(listOf(OcrFix.TRY_AGAIN, OcrFix.CHANGE_SERVICE), failed.fixes)
        assertEquals(listOf(OcrFix.TRY_AGAIN), ocrBanner(ready.copy(error = OcrWorkspaceError.Timeout))!!.fixes)
    }

    @Test
    fun `a missing service points to settings before and after an image arrives`() {
        val before = ocrBanner(OcrWorkspaceState())!!
        assertEquals("ocr_workspace.no_provider", before.key)
        assertEquals(OcrStatusTone.MUTED, before.tone, "nothing has failed yet")
        assertEquals(listOf(OcrFix.OPEN_SETTINGS), before.fixes)

        val after = ocrBanner(OcrWorkspaceState(image = image, error = OcrWorkspaceError.NoProvider))!!
        assertEquals(OcrStatusTone.ERROR, after.tone)
        assertEquals(listOf(OcrFix.OPEN_SETTINGS), after.fixes)
    }

    @Test
    fun `edits waiting for a re-run are offered one and work in flight shows no banner`() {
        val offer = ocrBanner(ready.copy(recognizedText = "edited", isEdited = true, recognizeAgainOffered = true))!!
        assertEquals("ocr_workspace.recognize_again_offer", offer.key)
        assertEquals(listOf(OcrFix.RECOGNIZE_AGAIN), offer.fixes)

        assertNull(ocrBanner(ready.copy(isRecognizing = true, error = OcrWorkspaceError.NoText)))
        assertNull(ocrBanner(OcrWorkspaceState(isLoadingImage = true)))
        assertNull(ocrBanner(ready.copy(recognizedText = "text")))
        assertEquals("ocr_workspace.clipboard_empty", ocrBanner(ready.copy(error = OcrWorkspaceError.ClipboardEmpty))!!.key)
    }

    @Test
    fun `progress over the image names what is happening`() {
        assertEquals("ocr_workspace.loading_image", ocrBusyKey(OcrWorkspaceState(isLoadingImage = true)))
        assertEquals("ocr_workspace.recognizing", ocrBusyKey(ready.copy(isRecognizing = true)))
        assertNull(ocrBusyKey(ready))
    }

    @Test
    fun `without an image the work area stays hidden`() {
        assertFalse(ocrShowsWorkArea(OcrWorkspaceState()))
        assertFalse(ocrShowsWorkArea(OcrWorkspaceState(error = OcrWorkspaceError.ClipboardEmpty)))
        assertTrue(ocrShowsWorkArea(OcrWorkspaceState(isLoadingImage = true)))
        assertTrue(ocrShowsWorkArea(ready))
    }

    @Test
    fun `the translation box says what is happening and only a finished translation can be copied`() {
        val translating = ocrTranslationView(ready.copy(recognizedText = "a", isTranslating = true))
        assertEquals("ocr_workspace.translating", translating.messageKey)
        assertFalse(translating.hasTranslation)

        val updating = ocrTranslationView(ready.copy(recognizedText = "ab", translatedText = "x", isTranslating = true))
        assertEquals("x", updating.text)
        assertTrue(updating.dimmed, "the old translation stays readable while the new one comes")
        assertFalse(updating.hasTranslation)

        val failed = ocrTranslationView(ready.copy(recognizedText = "a", translationFailed = true))
        assertEquals("ocr_workspace.translation_failed", failed.messageKey)
        assertTrue(failed.isError)
        assertTrue(failed.canRetry)
        assertFalse(failed.hasTranslation)

        val done = ocrTranslationView(ready.copy(recognizedText = "a", translatedText = "b"))
        assertTrue(done.hasTranslation)
        assertNull(done.messageKey)
    }
}
