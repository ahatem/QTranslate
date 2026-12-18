package com.github.ahatem.qtranslate.ui.swing.settings.panels

import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JTextField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HotkeyRecorderModifiersTest {
    private val source = JTextField()

    @Test
    fun `Win contributes Meta even when AWT omits it from the main key event`() {
        val recorder = HotkeyRecorderModifiers(isWindows = true)
        val shift = InputEvent.SHIFT_DOWN_MASK
        val meta = InputEvent.META_DOWN_MASK

        assertTrue(recorder.isModifierKey(KeyEvent.VK_WINDOWS))
        assertEquals(meta, recorder.update(press(KeyEvent.VK_WINDOWS)))
        assertEquals(shift or meta, recorder.update(press(KeyEvent.VK_SHIFT, shift)))
        assertEquals(shift or meta, recorder.update(press(KeyEvent.VK_Q, shift)))
        assertEquals(shift, recorder.update(release(KeyEvent.VK_WINDOWS, shift or meta)))
        assertEquals(shift, recorder.update(press(KeyEvent.VK_Q, shift)))
    }

    @Test
    fun `losing focus clears a Win press whose release may never arrive`() {
        val recorder = HotkeyRecorderModifiers(isWindows = true)
        recorder.update(press(KeyEvent.VK_WINDOWS))
        recorder.reset()
        assertEquals(0, recorder.update(press(KeyEvent.VK_Q)))
    }

    @Test
    fun `other platforms keep using the AWT Meta modifier`() {
        val recorder = HotkeyRecorderModifiers(isWindows = false)
        val meta = InputEvent.META_DOWN_MASK
        assertFalse(recorder.isModifierKey(KeyEvent.VK_WINDOWS))
        assertTrue(recorder.isModifierKey(KeyEvent.VK_META))
        assertEquals(meta, recorder.update(press(KeyEvent.VK_Q, meta)))
    }

    private fun press(keyCode: Int, modifiers: Int = 0) =
        KeyEvent(source, KeyEvent.KEY_PRESSED, 0, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED)

    private fun release(keyCode: Int, modifiers: Int = 0) =
        KeyEvent(source, KeyEvent.KEY_RELEASED, 0, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED)
}
