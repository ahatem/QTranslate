package com.github.ahatem.qtranslate.ui.swing.main.input

import java.awt.Point
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectionGestureTrackerTest {

    @Test
    fun `click without drag is not a selection`() {
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(10, 10), 0)
        assertFalse(tracker.onReleased(10))
    }

    @Test
    fun `drag past the threshold is a selection`() {
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(3, 3))
        assertFalse(tracker.onReleased(10))
        tracker.onPressed(Point(0, 0), 5_000)
        tracker.onMoved(Point(4, 4))
        assertTrue(tracker.onReleased(5_010))
    }

    @Test
    fun `sparse coalesced positions still cross the threshold`() {
        // Native motion transport collapses floods to latest values; the tracker only ever
        // sees a thin sample plus the exact release. Threshold and release stay correct.
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(60, 0))
        tracker.onMoved(Point(300, 5))
        assertTrue(tracker.onReleased(10))
    }

    @Test
    fun `release without press and move without press are inert`() {
        val tracker = SelectionGestureTracker()
        tracker.onMoved(Point(50, 50))
        assertFalse(tracker.onReleased(0))
    }

    @Test
    fun `press resets a previous drag`() {
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(30, 30))
        tracker.onPressed(Point(5, 5), 10)
        assertFalse(tracker.onReleased(20))
    }

    @Test
    fun `double click on the same spot is a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        assertFalse(tracker.onReleased(60))
        tracker.onPressed(Point(101, 100), 200)
        assertTrue(tracker.onReleased(260))
    }

    @Test
    fun `triple click selects again on the third click`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased(50)
        tracker.onPressed(Point(100, 100), 150)
        assertTrue(tracker.onReleased(200))
        tracker.onPressed(Point(100, 101), 300)
        assertTrue(tracker.onReleased(350))
    }

    @Test
    fun `two clicks slower than the double-click time are not a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased(50)
        tracker.onPressed(Point(100, 100), 551)
        assertFalse(tracker.onReleased(600))
    }

    @Test
    fun `two quick clicks far apart are not a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased(50)
        tracker.onPressed(Point(140, 100), 150)
        assertFalse(tracker.onReleased(200))
    }

    @Test
    fun `a click right after a drag is not a double click`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(40, 0))
        assertTrue(tracker.onReleased(100))
        tracker.onPressed(Point(40, 0), 200)
        assertFalse(tracker.onReleased(250))
    }

    @Test
    fun `reset forgets the click history`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased(50)
        tracker.reset()
        tracker.onPressed(Point(100, 100), 150)
        assertFalse(tracker.onReleased(200))
    }
}
