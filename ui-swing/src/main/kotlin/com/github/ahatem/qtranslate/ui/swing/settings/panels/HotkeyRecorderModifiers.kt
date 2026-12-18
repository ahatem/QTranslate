package com.github.ahatem.qtranslate.ui.swing.settings.panels

import java.awt.event.InputEvent
import java.awt.event.KeyEvent

internal class HotkeyRecorderModifiers(private val isWindows: Boolean) {
    private var winDown = false

    fun isModifierKey(keyCode: Int): Boolean =
        keyCode in MODIFIER_KEYS || (isWindows && keyCode == KeyEvent.VK_WINDOWS)

    fun update(event: KeyEvent): Int {
        val modifiers = event.modifiersEx
        val meta = InputEvent.META_DOWN_MASK
        if (isWindows && event.keyCode == KeyEvent.VK_WINDOWS) {
            winDown = event.id == KeyEvent.KEY_PRESSED
            return if (winDown) modifiers or meta else modifiers and meta.inv()
        }
        // AWT can report VK_WINDOWS without carrying Meta on the other keys in the chord.
        return if (winDown) modifiers or meta else modifiers
    }

    fun reset() {
        winDown = false
    }

    private companion object {
        val MODIFIER_KEYS = setOf(
            KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH, KeyEvent.VK_META,
        )
    }
}
