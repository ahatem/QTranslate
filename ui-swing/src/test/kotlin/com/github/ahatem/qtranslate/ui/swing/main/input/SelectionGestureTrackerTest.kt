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
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `drag past the threshold is a selection`() {
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(3, 3))
        assertFalse(tracker.onReleased())
        tracker.onPressed(Point(0, 0), 5_000)
        tracker.onMoved(Point(4, 4))
        assertTrue(tracker.onReleased())
    }

    @Test
    fun `sparse coalesced positions still cross the threshold`() {
        // Native motion transport collapses floods to latest values; the tracker only ever
        // sees a thin sample plus the exact release. Threshold and release stay correct.
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(60, 0))
        tracker.onMoved(Point(300, 5))
        assertTrue(tracker.onReleased())
    }

    @Test
    fun `release without press and move without press are inert`() {
        val tracker = SelectionGestureTracker()
        tracker.onMoved(Point(50, 50))
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `press resets a previous drag`() {
        val tracker = SelectionGestureTracker()
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(30, 30))
        tracker.onPressed(Point(5, 5), 10)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `double click on the same spot is a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        assertFalse(tracker.onReleased())
        tracker.onPressed(Point(101, 100), 200)
        assertTrue(tracker.onReleased())
    }

    @Test
    fun `triple click selects again on the third click`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased()
        tracker.onPressed(Point(100, 100), 150)
        assertTrue(tracker.onReleased())
        tracker.onPressed(Point(100, 101), 300)
        assertTrue(tracker.onReleased())
    }

    @Test
    fun `the press after a triple click starts a new sequence`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        for (pressMs in listOf(0L, 150L, 300L)) {
            tracker.onPressed(Point(100, 100), pressMs)
            tracker.onReleased()
        }
        tracker.onPressed(Point(100, 100), 450)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `the double-click time runs from press to press`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased()
        // Released late, so release-to-press is short, but press-to-press is over the limit.
        tracker.onPressed(Point(100, 100), 520)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `two clicks slower than the double-click time are not a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased()
        tracker.onPressed(Point(100, 100), 551)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `two quick clicks far apart are not a selection`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased()
        tracker.onPressed(Point(140, 100), 150)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `a click right after a drag is not a double click`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(0, 0), 0)
        tracker.onMoved(Point(40, 0))
        assertTrue(tracker.onReleased())
        tracker.onPressed(Point(40, 0), 200)
        assertFalse(tracker.onReleased())
    }

    @Test
    fun `reset forgets the click history`() {
        val tracker = SelectionGestureTracker(multiClickIntervalMs = 500)
        tracker.onPressed(Point(100, 100), 0)
        tracker.onReleased()
        tracker.reset()
        tracker.onPressed(Point(100, 100), 150)
        assertFalse(tracker.onReleased())
    }
}
