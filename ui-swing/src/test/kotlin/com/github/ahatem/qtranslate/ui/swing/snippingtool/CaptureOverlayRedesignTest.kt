package com.github.ahatem.qtranslate.ui.swing.snippingtool

import com.formdev.flatlaf.FlatClientProperties
import com.github.ahatem.qtranslate.core.settings.data.OcrPostSelectionAction
import java.awt.Color
import java.awt.Dimension
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JMenuItem
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The capture overlay's selection behaviour: native-resolution crops, redraw and keyboard adjustment. */
class CaptureOverlayRedesignTest {

    @Test
    fun `a selection on a 150 percent display maps to its device pixels`() {
        // A second display to the right of a 1000-wide one, 800 x 600 logical, 1200 x 900 real.
        val display = Rectangle(1000, 0, 800, 600)
        val crop = CaptureGeometry.selectionToDisplayImage(
            selection = Rectangle(1100, 50, 200, 100),
            displayBounds = display,
            nativeSize = Dimension(1200, 900),
        )
        assertEquals(Rectangle(150, 75, 300, 150), crop)
    }

    @Test
    fun `a selection not wholly on the display falls back to the composite`() {
        val display = Rectangle(1000, 0, 800, 600)
        assertNull(
            CaptureGeometry.selectionToDisplayImage(Rectangle(950, 50, 200, 100), display, Dimension(1200, 900)),
            "a selection spanning two displays has no single native image",
        )
        assertNull(CaptureGeometry.selectionToDisplayImage(Rectangle(1100, 50, 0, 100), display, Dimension(1200, 900)))
    }

    @Test
    fun `fractional scales round outwards so no selected pixel is lost`() {
        // 125%: logical 7 maps to 8.75, so the crop starts at 8 and ends at ceil((7 + 3) * 1.25) = 13.
        val crop = CaptureGeometry.selectionToDisplayImage(
            selection = Rectangle(7, 7, 3, 3),
            displayBounds = Rectangle(0, 0, 100, 100),
            nativeSize = Dimension(125, 125),
        )
        assertEquals(Rectangle(8, 8, 5, 5), crop)
    }

    @Test
    fun `the panel crops a selection from the native capture at full resolution`() {
        val composite = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        val native = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB).apply {
            // Paint the native capture red so the crop's source is unambiguous.
            createGraphics().run { color = Color.RED; fillRect(0, 0, 200, 100); dispose() }
        }
        val panel = ScreenCapturePanel({}, {}, {}, {}, {}, {})
        panel.displayCaptures = listOf(DisplayCapture(Rectangle(100, 0, 100, 50), native))
        panel.render(
            ScreenCaptureState(
                screenshot = composite,
                selection = Rectangle(110, 10, 20, 10),
                mode = CaptureMode.SELECTED,
            )
        )

        val image = panel.getSelectedImage()!!

        assertEquals(40, image.width, "2x display doubles the logical width")
        assertEquals(20, image.height)
        assertEquals(Color.RED.rgb, image.getRGB(0, 0))
        assertEquals(Dimension(40, 20), panel.selectedPixelSize(), "the size badge shows real pixels")
    }

    @Test
    fun `a selection off every scaled display uses the composite`() {
        val composite = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        val panel = ScreenCapturePanel({}, {}, {}, {}, {}, {})
        panel.displayCaptures = listOf(
            DisplayCapture(Rectangle(100, 0, 100, 50), BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB))
        )
        panel.render(ScreenCaptureState(composite, selection = Rectangle(10, 10, 20, 10), mode = CaptureMode.SELECTED))

        val image = panel.getSelectedImage()!!

        assertEquals(20, image.width)
        assertEquals(10, image.height)
    }

    @Test
    fun `pressing outside the selection draws a new one without confirming anything`() {
        val harness = Harness(state(selection = Rectangle(10, 10, 50, 30), mode = CaptureMode.SELECTED))
        val component = JPanel()

        harness.controller.mousePressed(mouse(component, MouseEvent.MOUSE_PRESSED, 100, 60))
        assertEquals(CaptureMode.SELECTING, harness.state.mode, "the overlay stays open and starts drawing")
        harness.controller.mouseDragged(mouse(component, MouseEvent.MOUSE_DRAGGED, 150, 90))
        harness.controller.mouseReleased(mouse(component, MouseEvent.MOUSE_RELEASED, 150, 90))

        assertEquals(Rectangle(100, 60, 50, 30), harness.state.selection)
        assertEquals(CaptureMode.SELECTED, harness.state.mode)
        assertTrue(harness.state.showButtons)
        assertEquals(0, harness.confirms, "a redraw adjusts the capture; it does not capture it")
    }

    @Test
    fun `arrow keys nudge the selection and stop at the panel edge`() {
        val harness = Harness(state(selection = Rectangle(10, 10, 50, 30), mode = CaptureMode.SELECTED))

        harness.controller.nudge(1, 0)
        assertEquals(Rectangle(11, 10, 50, 30), harness.state.selection)

        harness.controller.nudge(-10, -10)
        assertEquals(Rectangle(1, 0, 50, 30), harness.state.selection, "clamped at the top")

        harness.controller.nudge(500, 500)
        assertEquals(Rectangle(150, 70, 50, 30), harness.state.selection, "clamped inside the 200 x 100 panel")
        assertTrue(harness.state.showButtons, "the toolbar follows the selection")
    }

    @Test
    fun `ctrl arrows resize from the top-left corner and keep at least a pixel`() {
        val harness = Harness(state(selection = Rectangle(10, 10, 50, 30), mode = CaptureMode.SELECTED))

        harness.controller.resizeBy(10, 0)
        assertEquals(Rectangle(10, 10, 60, 30), harness.state.selection)

        harness.controller.resizeBy(-100, -100)
        assertEquals(Rectangle(10, 10, 1, 1), harness.state.selection)

        harness.controller.resizeBy(1000, 1000)
        assertEquals(Rectangle(10, 10, 190, 90), harness.state.selection, "never past the panel edge")
    }

    @Test
    fun `keyboard adjustment needs a finished selection`() {
        val harness = Harness(state())
        harness.controller.nudge(5, 5)
        harness.controller.resizeBy(5, 5)
        assertNull(harness.state.selection)
    }

    @Test
    fun `the more menu holds the image actions and new selection`() {
        val actions = mutableListOf<CaptureToolbarAction>()
        val panel = ScreenCapturePanel(
            { actions += CaptureToolbarAction.TRANSLATE }, { actions += CaptureToolbarAction.COPY_TEXT },
            { actions += CaptureToolbarAction.COPY_IMAGE }, { actions += CaptureToolbarAction.SAVE_IMAGE },
            { actions += CaptureToolbarAction.RECROP }, { actions += CaptureToolbarAction.CANCEL },
            { actions += CaptureToolbarAction.WORKSPACE },
        )
        panel.render(
            ScreenCaptureState(
                BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB),
                selection = Rectangle(10, 10, 20, 20),
                mode = CaptureMode.SELECTED,
            )
        )

        panel.moreMenu().components.filterIsInstance<JMenuItem>().forEach { it.doClick(0) }
        panel.trigger(CaptureToolbarAction.WORKSPACE)

        assertEquals(
            listOf(
                CaptureToolbarAction.COPY_IMAGE,
                CaptureToolbarAction.SAVE_IMAGE,
                CaptureToolbarAction.RECROP,
                CaptureToolbarAction.WORKSPACE,
            ),
            actions,
        )
    }

    @Test
    fun `confirming runs the saved workflow, and the toolbar setting confirms with Translate`() {
        assertEquals(CaptureToolbarAction.TRANSLATE, confirmAction(OcrPostSelectionAction.SHOW_ACTIONS))
        assertEquals(CaptureToolbarAction.TRANSLATE, confirmAction(OcrPostSelectionAction.TRANSLATE))
        assertEquals(CaptureToolbarAction.COPY_TEXT, confirmAction(OcrPostSelectionAction.COPY_TEXT))
        assertEquals(CaptureToolbarAction.COPY_IMAGE, confirmAction(OcrPostSelectionAction.COPY_IMAGE))
        assertEquals(CaptureToolbarAction.WORKSPACE, confirmAction(OcrPostSelectionAction.OPEN_WORKSPACE))
    }

    @Test
    fun `the primary action's button is the accented one and confirm runs it`() {
        val actions = mutableListOf<CaptureToolbarAction>()
        val panel = panel(actions, CaptureToolbarAction.COPY_TEXT)

        val primary = panel.primaryButton
        assertEquals("Copy Text", primary?.text)
        assertEquals("default", primary?.getClientProperty(FlatClientProperties.BUTTON_TYPE))
        assertEquals("toolBarButton", panel.translateButton.getClientProperty(FlatClientProperties.BUTTON_TYPE))

        panel.confirm()
        assertEquals(listOf(CaptureToolbarAction.COPY_TEXT), actions)
    }

    @Test
    fun `translate stays the accented default with the action toolbar setting`() {
        val panel = panel(mutableListOf(), CaptureToolbarAction.TRANSLATE)
        assertSame(panel.translateButton, panel.primaryButton)
        assertEquals("default", panel.translateButton.getClientProperty(FlatClientProperties.BUTTON_TYPE))
    }

    @Test
    fun `a primary action without a button still confirms, once there is a selection`() {
        val actions = mutableListOf<CaptureToolbarAction>()
        val panel = ScreenCapturePanel(
            { actions += CaptureToolbarAction.TRANSLATE }, { actions += CaptureToolbarAction.COPY_TEXT },
            { actions += CaptureToolbarAction.COPY_IMAGE }, { actions += CaptureToolbarAction.SAVE_IMAGE },
            { actions += CaptureToolbarAction.RECROP }, { actions += CaptureToolbarAction.CANCEL },
            { actions += CaptureToolbarAction.WORKSPACE },
            primaryAction = CaptureToolbarAction.COPY_IMAGE,
        )
        assertNull(panel.primaryButton)

        panel.render(ScreenCaptureState(BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)))
        panel.confirm()
        assertTrue(actions.isEmpty(), "nothing to capture before a selection exists")

        panel.render(
            ScreenCaptureState(
                BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB),
                selection = Rectangle(10, 10, 20, 20),
                mode = CaptureMode.SELECTED,
            )
        )
        panel.confirm()
        assertEquals(listOf(CaptureToolbarAction.COPY_IMAGE), actions)
    }

    private fun panel(actions: MutableList<CaptureToolbarAction>, primary: CaptureToolbarAction) =
        ScreenCapturePanel(
            { actions += CaptureToolbarAction.TRANSLATE }, { actions += CaptureToolbarAction.COPY_TEXT },
            { actions += CaptureToolbarAction.COPY_IMAGE }, { actions += CaptureToolbarAction.SAVE_IMAGE },
            { actions += CaptureToolbarAction.RECROP }, { actions += CaptureToolbarAction.CANCEL },
            { actions += CaptureToolbarAction.WORKSPACE },
            primaryAction = primary,
        ).apply {
            render(
                ScreenCaptureState(
                    BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB),
                    selection = Rectangle(10, 10, 20, 20),
                    mode = CaptureMode.SELECTED,
                )
            )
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

    private fun state(selection: Rectangle? = null, mode: CaptureMode = CaptureMode.IDLE) = ScreenCaptureState(
        screenshot = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB),
        selection = selection,
        mode = mode,
        showButtons = mode == CaptureMode.SELECTED,
    )

    private fun mouse(component: JPanel, id: Int, x: Int, y: Int) = MouseEvent(
        component, id, System.currentTimeMillis(), 0,
        x, y, 1, false, MouseEvent.BUTTON1,
    )
}
