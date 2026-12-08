package com.github.ahatem.qtranslate.ui.swing.snippingtool

import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureController(
    private var currentState: ScreenCaptureState,
    private val onStateChanged: (newState: ScreenCaptureState) -> Unit,
    /** Panel-local drawing bounds. Defaults to the screenshot's pixel size for tests. */
    private val selectionBounds: () -> Dimension = {
        Dimension(currentState.screenshot.width, currentState.screenshot.height)
    },
    /**
     * Called on a double-click inside a finished selection. Releasing the mouse never captures:
     * the selection stays adjustable until the user confirms it this way, with Enter or from the
     * toolbar.
     */
    private val onConfirm: (() -> Unit)? = null,
) : MouseAdapter() {

    companion object {
        /** How far from an edge, inside or outside, a press grabs that edge. */
        private const val RESIZE_HANDLE_SIZE = 8
    }

    private var dragStartPoint: Point? = null
    private var dragStartSelection: Rectangle? = null
    private var activeMouseAction = MouseAction.NONE

    fun updateState(newState: ScreenCaptureState) {
        this.currentState = newState
    }

    /**
     * Resets to [CaptureMode.IDLE] so the user can draw a new selection
     * without dismissing the overlay. Called when the user clicks "Re-crop".
     */
    fun resetToIdle() {
        dragStartPoint = null
        dragStartSelection = null
        activeMouseAction = MouseAction.NONE
        onStateChanged(
            currentState.copy(
                mode = CaptureMode.IDLE,
                selection = null,
                mouseAction = MouseAction.CROSSHAIR,
                showButtons = false,
                buttonsPosition = null
            )
        )
    }

    override fun mousePressed(e: MouseEvent) {
        dragStartPoint = e.point
        val currentSelection = currentState.selection

        when (currentState.mode) {
            CaptureMode.IDLE -> startSelection(e.point)

            CaptureMode.SELECTED -> {
                val action = determineMouseAction(e.point, currentSelection!!)
                if (action == MouseAction.NONE) {
                    // A press outside the selection draws a new one. It used to close the
                    // overlay, which threw the capture away on a misclick.
                    startSelection(e.point)
                    return
                }
                activeMouseAction = action
                dragStartSelection = Rectangle(currentSelection)
                val newState = currentState.copy(showButtons = false)
                onStateChanged(newState)
            }

            else -> {}
        }
    }

    private fun startSelection(point: Point) {
        activeMouseAction = MouseAction.CROSSHAIR
        dragStartSelection = null
        val bounds = selectionBounds()
        val start = Point(
            point.x.coerceIn(0, max(0, bounds.width)),
            point.y.coerceIn(0, max(0, bounds.height)),
        )
        dragStartPoint = start
        onStateChanged(
            currentState.copy(
                mode = CaptureMode.SELECTING,
                selection = Rectangle(start.x, start.y, 0, 0),
                showButtons = false,
            )
        )
    }

    /**
     * Moves the selection with the keyboard. Arrow keys nudge by one pixel, ten with Shift.
     * Does nothing without a finished selection or while the mouse is dragging.
     */
    fun nudge(dx: Int, dy: Int) {
        val selection = adjustableSelection() ?: return
        publishAdjusted(CaptureGeometry.moveWithin(selection, dx, dy, selectionBounds()))
    }

    /** Grows or shrinks the selection from its top-left corner with the keyboard. */
    fun resizeBy(dw: Int, dh: Int) {
        val selection = adjustableSelection() ?: return
        publishAdjusted(CaptureGeometry.resizeWithin(selection, dw, dh, selectionBounds()))
    }

    private fun adjustableSelection(): Rectangle? {
        if (currentState.mode != CaptureMode.SELECTED || dragStartPoint != null) return null
        return currentState.selection?.takeIf { it.width > 0 && it.height > 0 }
    }

    private fun publishAdjusted(selection: Rectangle) {
        if (selection == currentState.selection) return
        onStateChanged(currentState.copy(selection = selection, showButtons = true, buttonsPosition = null))
    }

    override fun mouseDragged(e: MouseEvent) {
        val start = dragStartPoint ?: return

        val newSelection = when (activeMouseAction) {
            MouseAction.CROSSHAIR -> createSelectionFromPoints(start, e.point)
            MouseAction.MOVE -> moveSelection(dragStartSelection!!, start, e.point)
            else -> resizeSelection(dragStartSelection!!, start, e.point, activeMouseAction)
        }.let { CaptureGeometry.clampSelection(it, selectionBounds()) }

        onStateChanged(currentState.copy(selection = newSelection))
    }

    override fun mouseReleased(e: MouseEvent) {
        dragStartPoint = null
        dragStartSelection = null

        val newMode =
            if (currentState.selection != null && currentState.selection!!.width > 0 && currentState.selection!!.height > 0) {
                CaptureMode.SELECTED
            } else {
                CaptureMode.IDLE
            }

        val newMouseAction = determineMouseAction(e.point, currentState.selection)

        onStateChanged(
            currentState.copy(
                mode = newMode,
                mouseAction = newMouseAction,
                showButtons = newMode == CaptureMode.SELECTED,
                buttonsPosition = null
            )
        )
    }

    override fun mouseClicked(e: MouseEvent) {
        if (e.button != MouseEvent.BUTTON1 || e.clickCount != 2) return
        if (currentState.mode != CaptureMode.SELECTED) return
        val selection = currentState.selection ?: return
        if (determineMouseAction(e.point, selection) == MouseAction.NONE) return
        onConfirm?.invoke()
    }

    override fun mouseMoved(e: MouseEvent) {
        if (currentState.mode == CaptureMode.SELECTED) {
            val newMouseAction = determineMouseAction(e.point, currentState.selection)
            if (newMouseAction != currentState.mouseAction) {
                onStateChanged(currentState.copy(mouseAction = newMouseAction))
            }
        }
    }

    private fun determineMouseAction(point: Point, selection: Rectangle?): MouseAction {
        if (selection == null || selection.width <= 0 || selection.height <= 0) {
            return MouseAction.CROSSHAIR
        }
        // The grab band reaches outside the selection too, so an edge or a corner handle (drawn
        // across the border) can be taken from either side instead of starting a new selection.
        val grab = Rectangle(selection).apply { grow(RESIZE_HANDLE_SIZE - 1, RESIZE_HANDLE_SIZE - 1) }
        if (!grab.contains(point)) {
            return MouseAction.NONE
        }

        val onWest = abs(point.x - selection.x) < RESIZE_HANDLE_SIZE
        val onEast = abs(point.x - (selection.x + selection.width)) < RESIZE_HANDLE_SIZE
        val onNorth = abs(point.y - selection.y) < RESIZE_HANDLE_SIZE
        val onSouth = abs(point.y - (selection.y + selection.height)) < RESIZE_HANDLE_SIZE

        return when {
            onNorth && onWest -> MouseAction.RESIZE_NW
            onNorth && onEast -> MouseAction.RESIZE_NE
            onSouth && onWest -> MouseAction.RESIZE_SW
            onSouth && onEast -> MouseAction.RESIZE_SE
            onNorth -> MouseAction.RESIZE_N
            onSouth -> MouseAction.RESIZE_S
            onWest -> MouseAction.RESIZE_W
            onEast -> MouseAction.RESIZE_E
            else -> MouseAction.MOVE
        }
    }

    private fun createSelectionFromPoints(p1: Point, p2: Point): Rectangle {
        val x = min(p1.x, p2.x)
        val y = min(p1.y, p2.y)
        val width = abs(p1.x - p2.x)
        val height = abs(p1.y - p2.y)
        return Rectangle(x, y, width, height)
    }

    private fun moveSelection(original: Rectangle, start: Point, current: Point): Rectangle {
        val dx = current.x - start.x
        val dy = current.y - start.y
        return Rectangle(original.x + dx, original.y + dy, original.width, original.height)
    }

    private fun resizeSelection(original: Rectangle, start: Point, current: Point, action: MouseAction): Rectangle {
        var x = original.x
        var y = original.y
        var width = original.width
        var height = original.height
        val dx = current.x - start.x
        val dy = current.y - start.y

        if (action in listOf(MouseAction.RESIZE_W, MouseAction.RESIZE_NW, MouseAction.RESIZE_SW)) {
            x += dx
            width -= dx
        }
        if (action in listOf(MouseAction.RESIZE_E, MouseAction.RESIZE_NE, MouseAction.RESIZE_SE)) {
            width += dx
        }
        if (action in listOf(MouseAction.RESIZE_N, MouseAction.RESIZE_NW, MouseAction.RESIZE_NE)) {
            y += dy
            height -= dy
        }
        if (action in listOf(MouseAction.RESIZE_S, MouseAction.RESIZE_SW, MouseAction.RESIZE_SE)) {
            height += dy
        }

        if (width < 0) {
            x += width
            width = abs(width)
        }
        if (height < 0) {
            y += height
            height = abs(height)
        }

        return Rectangle(x, y, max(width, 0), max(height, 0))
    }
}