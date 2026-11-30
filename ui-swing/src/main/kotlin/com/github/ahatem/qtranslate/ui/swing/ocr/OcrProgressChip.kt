package com.github.ahatem.qtranslate.ui.swing.ocr

import com.formdev.flatlaf.FlatClientProperties
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JWindow
import javax.swing.UIManager

/**
 * A small always-on-top "Recognizing text..." window shown beside a capture while an immediate
 * OCR workflow runs. It takes no focus, so whatever the user returns to keeps the keyboard.
 */
class OcrProgressChip(
    text: String,
    cancelLabel: String,
    onCancel: () -> Unit,
    owner: Window? = null,
) {
    private val window = JWindow(owner).apply {
        isAlwaysOnTop = true
        focusableWindowState = false
        type = Window.Type.POPUP
    }

    init {
        val content = JPanel(BorderLayout(10, 0)).apply {
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UIManager.getColor("Component.borderColor") ?: java.awt.Color.GRAY),
                BorderFactory.createEmptyBorder(6, 12, 6, 6),
            )
            add(JLabel(text), BorderLayout.LINE_START)
            add(JProgressBar().apply {
                isIndeterminate = true
                preferredSize = Dimension(56, 6)
                accessibleContext.accessibleName = text
            }, BorderLayout.CENTER)
            add(JButton(cancelLabel).apply {
                putClientProperty(FlatClientProperties.BUTTON_TYPE, "toolBarButton")
                isFocusable = false
                addActionListener {
                    dispose()
                    onCancel()
                }
            }, BorderLayout.LINE_END)
        }
        window.contentPane = content
        window.pack()
    }

    /** Places the chip under [selection] (above when there is no room) on its display, and shows it. */
    fun showNear(selection: Rectangle, displays: List<Rectangle>) {
        window.location = chipPosition(selection, window.size, displays)
        window.isVisible = true
    }

    fun dispose() {
        window.isVisible = false
        window.dispose()
    }
}

/**
 * Where the progress chip goes: just below the capture's start, flipped above when the display
 * has no room below, and kept inside the display that holds most of the capture. Works in
 * virtual-desktop coordinates, so displays left of or above the primary are handled.
 */
internal fun chipPosition(selection: Rectangle, chipSize: Dimension, displays: List<Rectangle>, gap: Int = 8): Point {
    val display = displays.maxByOrNull { display ->
        val overlap = display.intersection(selection)
        if (overlap.isEmpty) -1L else overlap.width.toLong() * overlap.height
    } ?: Rectangle(selection.x, selection.y, Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
    val maxX = (display.x + display.width - chipSize.width).coerceAtLeast(display.x)
    val maxY = (display.y + display.height - chipSize.height).coerceAtLeast(display.y)
    val below = selection.y + selection.height + gap
    val above = selection.y - chipSize.height - gap
    val y = when {
        below <= maxY -> below
        above >= display.y -> above
        else -> maxY
    }
    return Point(selection.x.coerceIn(display.x, maxX), y.coerceIn(display.y, maxY))
}
