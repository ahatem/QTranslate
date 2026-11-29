package com.github.ahatem.qtranslate.ui.swing.main.input

import java.awt.Point

/**
 * Pure press/drag/release bookkeeping for the floating selection-icon gesture.
 *
 * A gesture counts as a selection when the pointer travelled [minDistancePx] while the
 * primary button was held, or when the click is a repeat click (the second or third click
 * of a double or triple click) that landed within [multiClickSlopPx] of the previous click
 * and started within [multiClickIntervalMs] of its release. A single click alone is not a
 * selection. The release location is owned by the caller (it reports where the pointer was
 * released for popup placement); this tracker only answers whether the gesture selected.
 *
 * Times are monotonic milliseconds supplied by the caller, so the tracker stays clock-free.
 */
class SelectionGestureTracker(
    private val minDistancePx: Double = DEFAULT_MIN_DISTANCE_PX,
    private val multiClickIntervalMs: Long = DEFAULT_MULTI_CLICK_INTERVAL_MS,
    private val multiClickSlopPx: Double = DEFAULT_MULTI_CLICK_SLOP_PX,
) {

    private var start: Point? = null
    private var dragged = false
    private var repeatClick = false

    private var lastClickAt: Point? = null
    private var lastClickReleasedMs = 0L

    fun onPressed(point: Point, nowMs: Long) {
        val previous = lastClickAt
        repeatClick = previous != null &&
            nowMs - lastClickReleasedMs in 0..multiClickIntervalMs &&
            previous.distance(point) <= multiClickSlopPx
        start = point
        dragged = false
    }

    fun onMoved(point: Point) {
        val origin = start ?: return
        if (origin.distance(point) >= minDistancePx) dragged = true
    }

    /**
     * Ends the gesture. Returns true when the press had become a drag or completed a
     * double/triple click; always resets the press, so a press without a matching release
     * cannot leak held state into the next gesture.
     */
    fun onReleased(nowMs: Long): Boolean {
        val origin = start
        val selected = origin != null && (dragged || repeatClick)
        if (origin != null && !dragged) {
            lastClickAt = origin
            lastClickReleasedMs = nowMs
        } else {
            lastClickAt = null
        }
        start = null
        dragged = false
        repeatClick = false
        return selected
    }

    /** Forgets the current press and any click history, for a press the caller does not track. */
    fun reset() {
        start = null
        dragged = false
        repeatClick = false
        lastClickAt = null
    }

    companion object {
        const val DEFAULT_MIN_DISTANCE_PX = 5.0

        /** Windows' default double-click time; the host passes the platform value when it has one. */
        const val DEFAULT_MULTI_CLICK_INTERVAL_MS = 500L

        /** Windows' default double-click rectangle is 4 px wide, so allow that much travel. */
        const val DEFAULT_MULTI_CLICK_SLOP_PX = 4.0
    }
}
