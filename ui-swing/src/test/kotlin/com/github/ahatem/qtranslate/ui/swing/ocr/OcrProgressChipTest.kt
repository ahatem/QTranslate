package com.github.ahatem.qtranslate.ui.swing.ocr

import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals

class OcrProgressChipTest {
    private val chip = Dimension(200, 30)

    @Test
    fun `the chip sits just below the capture`() {
        val position = chipPosition(Rectangle(100, 100, 300, 50), chip, listOf(Rectangle(0, 0, 1920, 1080)))
        assertEquals(Point(100, 158), position)
    }

    @Test
    fun `the chip flips above a capture at the bottom of the display`() {
        val position = chipPosition(Rectangle(100, 1000, 300, 70), chip, listOf(Rectangle(0, 0, 1920, 1080)))
        assertEquals(Point(100, 962), position)
    }

    @Test
    fun `the chip stays on the display left of the primary`() {
        val displays = listOf(Rectangle(-1280, 0, 1280, 1024), Rectangle(0, 0, 1920, 1080))
        val position = chipPosition(Rectangle(-150, 100, 140, 40), chip, displays)
        assertEquals(Point(-200, 148), position, "pushed left so it does not cross onto the primary")
    }

    @Test
    fun `a full-height capture keeps the chip inside the display`() {
        val position = chipPosition(Rectangle(10, 0, 300, 1080), chip, listOf(Rectangle(0, 0, 1920, 1080)))
        assertEquals(Point(10, 1050), position)
    }
}
