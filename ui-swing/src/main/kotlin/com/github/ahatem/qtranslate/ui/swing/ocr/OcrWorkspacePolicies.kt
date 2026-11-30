package com.github.ahatem.qtranslate.ui.swing.ocr

import com.github.ahatem.qtranslate.api.language.LanguageCode
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceError
import com.github.ahatem.qtranslate.core.ocr.workspace.OcrWorkspaceState
import java.awt.event.KeyEvent
import javax.swing.KeyStroke

/**
 * Presentation decisions of the OCR Workspace, kept free of Swing components so they can be
 * tested without building the dialog.
 */

internal enum class OcrStatusTone { MUTED, BUSY, ERROR }

/** One status line: a localization key, an optional language argument and how to present it. */
internal data class OcrStatus(
    val key: String,
    val language: LanguageCode? = null,
    val tone: OcrStatusTone = OcrStatusTone.MUTED,
)

/** The localization key that explains [error] in the workspace. */
internal fun ocrErrorKey(error: OcrWorkspaceError): String = when (error) {
    OcrWorkspaceError.NoImage -> "ocr_workspace.no_image"
    OcrWorkspaceError.NoProvider -> "ocr_workspace.no_provider"
    OcrWorkspaceError.NoText -> "ocr_workspace.no_text_found"
    OcrWorkspaceError.Timeout -> "status_bar.ocr_timeout"
    OcrWorkspaceError.ImageOpenFailed -> "ocr_workspace.image_open_failed"
    OcrWorkspaceError.ClipboardEmpty -> "ocr_workspace.clipboard_empty"
    is OcrWorkspaceError.Failed -> "ocr_workspace.recognition_failed"
}

/** What the status line says for [state], most urgent first. */
internal fun ocrStatus(state: OcrWorkspaceState): OcrStatus {
    val error = state.error
    return when {
        state.isLoadingImage -> OcrStatus("ocr_workspace.loading_image", tone = OcrStatusTone.BUSY)
        state.isRecognizing -> OcrStatus("ocr_workspace.recognizing", tone = OcrStatusTone.BUSY)
        error != null -> OcrStatus(key = ocrErrorKey(error), tone = OcrStatusTone.ERROR)
        // Say it before the first image arrives, not after the user has captured one.
        state.needsProvider -> OcrStatus("ocr_workspace.no_provider")
        state.isEdited && state.hasText -> OcrStatus("ocr_workspace.edited")
        state.hasText -> state.recognizedLanguage
            ?.takeIf { it != LanguageCode.AUTO }
            ?.let { OcrStatus("ocr_workspace.recognized_language", language = it) }
            ?: OcrStatus("ocr_workspace.recognized")
        !state.hasImage -> OcrStatus("ocr_workspace.ready")
        else -> OcrStatus("ocr_workspace.no_text")
    }
}

/** A way out of a problem, offered as a button beside the message that names it. */
internal enum class OcrFix { TRY_AGAIN, RECOGNIZE_AGAIN, CHANGE_LANGUAGE, CHANGE_SERVICE, OPEN_SETTINGS }

/** The message shown above the workspace content, with the fixes that apply to it. */
internal data class OcrBanner(
    val key: String,
    val tone: OcrStatusTone,
    val fixes: List<OcrFix> = emptyList(),
)

/**
 * What the banner says for [state], or null when there is nothing to fix. Work in flight has no
 * banner: the image shows the progress instead. A fix is offered only when it can help, so a
 * single service never offers "Change service".
 */
internal fun ocrBanner(state: OcrWorkspaceState): OcrBanner? {
    if (state.isLoadingImage || state.isRecognizing) return null
    val changeService = OcrFix.CHANGE_SERVICE.takeIf { state.providers.size > 1 }
    val changeLanguage = OcrFix.CHANGE_LANGUAGE.takeIf { state.languages.size > 1 }
    return when (val error = state.error) {
        OcrWorkspaceError.NoProvider ->
            OcrBanner("ocr_workspace.no_provider", OcrStatusTone.ERROR, listOf(OcrFix.OPEN_SETTINGS))
        OcrWorkspaceError.NoText ->
            OcrBanner("ocr_workspace.no_text_found", OcrStatusTone.ERROR, listOfNotNull(changeLanguage, changeService))
        OcrWorkspaceError.Timeout, is OcrWorkspaceError.Failed ->
            OcrBanner(ocrErrorKey(error), OcrStatusTone.ERROR, listOfNotNull(OcrFix.TRY_AGAIN, changeService))
        OcrWorkspaceError.NoImage, OcrWorkspaceError.ImageOpenFailed, OcrWorkspaceError.ClipboardEmpty ->
            OcrBanner(ocrErrorKey(error), OcrStatusTone.ERROR)
        null -> when {
            // Said before the first image arrives, so nobody captures only to find this out.
            state.needsProvider ->
                OcrBanner("ocr_workspace.no_provider", OcrStatusTone.MUTED, listOf(OcrFix.OPEN_SETTINGS))
            state.recognizeAgainOffered ->
                OcrBanner("ocr_workspace.recognize_again_offer", OcrStatusTone.MUTED, listOf(OcrFix.RECOGNIZE_AGAIN))
            else -> null
        }
    }
}

/** The progress shown over the image while it loads or is recognized, or null when idle. */
internal fun ocrBusyKey(state: OcrWorkspaceState): String? = when {
    state.isLoadingImage -> "ocr_workspace.loading_image"
    state.isRecognizing -> "ocr_workspace.recognizing"
    else -> null
}

/**
 * Whether the image and text columns are shown. Without an image the window is one drop target
 * with Capture, Open and Paste, instead of a column of disabled controls beside empty boxes.
 */
internal fun ocrShowsWorkArea(state: OcrWorkspaceState): Boolean =
    state.hasImage || state.isLoadingImage || state.hasText

/**
 * What the translation box shows. [messageKey] replaces the text while there is no translation
 * to show; [dimmed] marks a translation that is being replaced by a newer one.
 */
internal data class OcrTranslationView(
    val text: String,
    val messageKey: String? = null,
    val isError: Boolean = false,
    val dimmed: Boolean = false,
    val canRetry: Boolean = false,
) {
    /** Only a finished translation can be copied or spoken. */
    val hasTranslation: Boolean get() = messageKey == null && !dimmed && text.isNotBlank()
}

internal fun ocrTranslationView(state: OcrWorkspaceState): OcrTranslationView = when {
    state.translationFailed -> OcrTranslationView(
        text = "",
        messageKey = "ocr_workspace.translation_failed",
        isError = true,
        canRetry = state.hasText,
    )
    state.isTranslating && state.translatedText.isBlank() ->
        OcrTranslationView(text = "", messageKey = "ocr_workspace.translating")
    state.isTranslating -> OcrTranslationView(text = state.translatedText, dimmed = true)
    else -> OcrTranslationView(text = state.translatedText)
}

/** What Escape does, most specific first: it stops work before it closes the window. */
internal enum class OcrEscapeAction { CANCEL_RECOGNITION, CANCEL_TRANSLATION, CLOSE }

internal fun resolveOcrEscape(isRecognizing: Boolean, isTranslating: Boolean): OcrEscapeAction = when {
    isRecognizing -> OcrEscapeAction.CANCEL_RECOGNITION
    isTranslating -> OcrEscapeAction.CANCEL_TRANSLATION
    else -> OcrEscapeAction.CLOSE
}

/** Window-wide workspace chords that compete with text editing. */
internal enum class OcrShortcut { RECOGNIZE, OPEN_IMAGE, SAVE_IMAGE, PASTE_IMAGE }

/**
 * Whether [shortcut] may fire while focus is in a text editor.
 *
 * Opening or saving only shows a file chooser, so nothing changes until the user confirms and
 * the chord stays usable while typing. A re-run replaces the text, so it must never discard
 * edits the user typed. Ctrl+V belongs to the editor; its image fallback is [resolveOcrPaste].
 */
internal fun ocrShortcutAllowed(shortcut: OcrShortcut, editingText: Boolean, textEdited: Boolean): Boolean =
    when (shortcut) {
        OcrShortcut.OPEN_IMAGE, OcrShortcut.SAVE_IMAGE -> true
        OcrShortcut.RECOGNIZE -> !editingText || !textEdited
        OcrShortcut.PASTE_IMAGE -> !editingText
    }

internal enum class OcrPasteTarget { TEXT, IMAGE }

/**
 * Where Ctrl+V in the recognized-text editor goes. Text always pastes as text; a clipboard that
 * holds only an image (or image file) becomes the workspace's new image instead of doing nothing.
 */
internal fun resolveOcrPaste(clipboardHasText: Boolean, clipboardHasImage: Boolean): OcrPasteTarget =
    if (!clipboardHasText && clipboardHasImage) OcrPasteTarget.IMAGE else OcrPasteTarget.TEXT

/** "Recognize (Ctrl+R)": a tooltip that teaches the chord bound to the same action. */
internal fun withShortcut(text: String, stroke: KeyStroke): String {
    val modifiers = KeyEvent.getModifiersExText(stroke.modifiers)
    val key = KeyEvent.getKeyText(stroke.keyCode)
    val chord = if (modifiers.isBlank()) key else "$modifiers+$key"
    return "$text ($chord)"
}
