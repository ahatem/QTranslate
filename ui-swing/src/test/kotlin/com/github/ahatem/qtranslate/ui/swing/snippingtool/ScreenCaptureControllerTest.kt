package com.github.ahatem.qtranslate.ui.swing.snippingtool

import java.awt.Dimension
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Real MouseEvents on a headless component. Releasing the mouse only finishes the selection; a
 * double-click on it is what confirms it.
 */
class ScreenCaptureControllerTest {

    @Test
    fun `releasing a drawn selection keeps it adjustable instead of confirming it`() {
        val harness = Harness(state())
        val component = JPanel()

        harness.controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 10, 10))
        harness.controller.mouseDragged(mouse(component, MouseEvent.MOUSE_DRAGGED, 60, 40))
        harness.controller.mouseReleased(mouse(component, MouseEvent.MOUSE_RELEASED, 60, 40))

        assertEquals(0, harness.confirms, "nothing is captured until the user confirms")
        assertEquals(Rectangle(10, 10, 50, 30), harness.state.selection)
        assertEquals(CaptureMode.SELECTED, harness.state.mode)
        assertTrue(harness.state.showButtons)

        // Still adjustable: drag from inside moves it.
        harness.controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 30, 25))
        harness.controller.mouseDragged(mouse(component, MouseEvent.MOUSE_DRAGGED, 40, 30))
        harness.controller.mouseReleased(mouse(component, MouseEvent.MOUSE_RELEASED, 40, 30))

        assertEquals(Rectangle(20, 15, 50, 30), harness.state.selection)
        assertEquals(0, harness.confirms)
    }

    @Test
    fun `a double-click on the selection confirms it`() {
        val harness = Harness(
            state(selection = Rectangle(10, 10, 50, 30), mode = CaptureMode.SELECTED, showButtons = true)
        )
        val component = JPanel()

        harness.controller.mouseClicked(mouse(component, MouseEvent.MOUSE_CLICKED, 30, 25, clicks = 1))
        assertEquals(0, harness.confirms, "a single click is not a confirmation")

        harness.controller.mouseClicked(mouse(component, MouseEvent.MOUSE_CLICKED, 30, 25, clicks = 2))
        assertEquals(1, harness.confirms)
    }

    @Test
    fun `a double-click away from the selection does not confirm it`() {
        val harness = Harness(
            state(selection = Rectangle(10, 10, 50, 30), mode = CaptureMode.SELECTED, showButtons = true)
        )

        harness.controller.mouseClicked(mouse(JPanel(), MouseEvent.MOUSE_CLICKED, 150, 80, clicks = 2))

        assertEquals(0, harness.confirms)
    }

    @Test
    fun `an edge can be grabbed from just outside the selection`() {
        val harness = Harness(
            state(selection = Rectangle(40, 20, 50, 30), mode = CaptureMode.SELECTED, showButtons = true)
        )
        val component = JPanel()

        // Four pixels left of the west edge, halfway down: resize, not a new selection.
        harness.controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 36, 35))
        harness.controller.mouseDragged(mouse(component, MouseEvent.MOUSE_DRAGGED, 26, 35))
        harness.controller.mouseReleased(mouse(component, MouseEvent.MOUSE_RELEASED, 26, 35))

        assertEquals(Rectangle(30, 20, 60, 30), harness.state.selection)
        assertEquals(CaptureMode.SELECTED, harness.state.mode)
    }

    @Test
    fun `a zero-size drag leaves nothing selected`() {
        val harness = Harness(state())
        val component = JPanel()

        harness.controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 10, 10))
        harness.controller.mouseReleased(mouse(component, MouseEvent.MOUSE_RELEASED, 10, 10))

        assertEquals(0, harness.confirms)
        assertEquals(CaptureMode.IDLE, harness.state.mode)
        assertEquals(null, harness.state.selection?.takeIf { it.width > 0 && it.height > 0 })
    }

    @Test
    fun `dragging outside the panel is clamped to the capture bounds`() {
        var state = state()
        val controller = ScreenCaptureController(
            currentState = state,
            onStateChanged = { state = it },
            selectionBounds = { Dimension(200, 100) },
        )
        val component = JPanel()

        controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 10, 10))
        controller.mouseDragged(mouse(component, MouseEvent.MOUSE_DRAGGED, 300, 200))

        assertEquals(Rectangle(10, 10, 190, 90), state.selection)
        assertFalse(state.showButtons)
    }

    private class Harness(initial: ScreenCaptureState) {
        var state = initial
        var confirms = 0
        val controller: ScreenCaptureController = ScreenCaptureController(
            currentState = initial,
            onStateChanged = {
                state = it
                controller.updateState(it)
            },
            selectionBounds = { Dimension(200, 100) },
            onConfirm = { confirms++ },
        )
    }

    private fun state(
        selection: Rectangle? = null,
        mode: CaptureMode = CaptureMode.IDLE,
        showButtons: Boolean = false,
    ) = ScreenCaptureState(
        screenshot = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB),
        selection = selection,
        mode = mode,
        showButtons = showButtons,
    )

    private fun mouse(component: JPanel, id: Int, x: Int, y: Int, clicks: Int = 1) = MouseEvent(
        component,
        id,
        System.currentTimeMillis(),
        0,
        x,
        y,
        clicks,
        false,
        MouseEvent.BUTTON1,
    )
}
