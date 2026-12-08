package com.github.ahatem.qtranslate.ui.swing.ocr

import javax.swing.JLayeredPane
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The workspace's zoom controls float over the image. If the pane they share claims its children
 * never overlap, a repaint of the image paints over the controls until the pointer passes them.
 */
class FloatingControlsPaneTest {

    @Test
    fun `a plain layered pane forgets the overlap when children are layered after they are added`() {
        // The trap the workspace fell into, kept here so the reason for the subclass stays visible.
        val pane = JLayeredPane()
        val image = JPanel()
        val controls = JPanel()
        pane.add(image)
        pane.add(controls)
        pane.setLayer(controls, JLayeredPane.POPUP_LAYER)

        assertTrue(pane.isOptimizedDrawingEnabled)
    }

    @Test
    fun `the floating controls pane always repaints its children together`() {
        val pane = FloatingControlsPane()
        assertFalse(pane.isOptimizedDrawingEnabled, "empty")

        pane.add(JPanel())
        pane.add(JPanel())
        pane.setLayer(pane.getComponent(0), JLayeredPane.POPUP_LAYER)

        assertFalse(pane.isOptimizedDrawingEnabled, "overlapping children, however they were layered")
        assertFalse(pane.isOpaque, "the image underneath paints the background")
    }
}

class FloatingControlsLayerTest {

    @Test
    fun `from Kotlin, add with a layer constant is an index and leaves the child on the default layer`() {
        // The trap behind the missing zoom controls, kept so the reason for addOnLayer stays visible.
        val pane = JLayeredPane()
        val image = JPanel()
        val controls = JPanel()
        pane.add(image, JLayeredPane.DEFAULT_LAYER)
        pane.add(controls, JLayeredPane.POPUP_LAYER)

        assertEquals(JLayeredPane.DEFAULT_LAYER, pane.getLayer(controls))
    }

    @Test
    fun `controls added on the popup layer paint above the image`() {
        val pane = FloatingControlsPane()
        val image = JPanel()
        val controls = JPanel()
        pane.addOnLayer(image, JLayeredPane.DEFAULT_LAYER)
        pane.addOnLayer(controls, JLayeredPane.POPUP_LAYER)

        assertEquals(JLayeredPane.POPUP_LAYER, pane.getLayer(controls))
        // A layered pane paints from the last index to the first, so the controls come first.
        assertTrue(pane.getIndexOf(controls) < pane.getIndexOf(image), "controls paint over the image")
    }
}
