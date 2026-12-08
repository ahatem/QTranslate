package com.github.ahatem.qtranslate.ui.swing.snippingtool

import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage

/**
 * Captures every scaled display at its device resolution.
 *
 * `Robot.createScreenCapture` returns logical pixels, so on a 150% display OCR would receive two
 * thirds of the real pixels and small text would recognise worse than it should. Displays at 100%
 * are skipped because the logical composite already holds all of their pixels, which keeps the
 * extra memory to the displays that gain from it.
 *
 * [virtualOrigin] is the overlay's top-left on the virtual desktop; the returned bounds are
 * relative to it, the same coordinates the overlay's selection uses. A display that fails to
 * capture is left out, and its selections fall back to the composite.
 */
internal fun captureScaledDisplays(robot: Robot, virtualOrigin: Point): List<DisplayCapture> {
    if (GraphicsEnvironment.isHeadless()) return emptyList()
    return GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.mapNotNull { device ->
        runCatching {
            val config = device.defaultConfiguration
            val transform = config.defaultTransform
            if (transform.scaleX <= 1.0 && transform.scaleY <= 1.0) return@runCatching null
            val displayBounds = config.bounds
            val capture = robot.createMultiResolutionScreenCapture(displayBounds)
            val native = capture.resolutionVariants.maxByOrNull { it.getWidth(null) }
                ?: return@runCatching null
            val image = native.toBufferedImage()
            if (image.width <= displayBounds.width) return@runCatching null
            DisplayCapture(
                bounds = Rectangle(displayBounds).apply { translate(-virtualOrigin.x, -virtualOrigin.y) },
                image = image,
            )
        }.getOrNull()
    }
}

private fun java.awt.Image.toBufferedImage(): BufferedImage {
    if (this is BufferedImage) return this
    val width = getWidth(null)
    val height = getHeight(null)
    val copy = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val g = copy.createGraphics()
    try {
        g.drawImage(this, 0, 0, null)
    } finally {
        g.dispose()
    }
    return copy
}
