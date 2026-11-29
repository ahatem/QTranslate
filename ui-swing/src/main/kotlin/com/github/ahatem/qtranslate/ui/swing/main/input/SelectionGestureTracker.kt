package com.github.ahatem.qtranslate.ui.swing.main.input

import java.awt.Point

/**
 * Pure press/drag/release bookkeeping for the floating selection-icon gesture.
 *
 * A gesture counts as a selection when the pointer travelled [minDistancePx] while the
 * primary button was held, or when the click is the second or third of a click sequence
 * (a double-click selects a word, a triple-click a line). A single click alone is not a
 * selection. Click counting follows the platform convention, the same one QInput's
 * `SelectionGestureDetector` uses: a press continues the sequence when it comes within
 * [multiClickIntervalMs] and [multiClickSlopPx] of the previous press, a drag ends the
 * sequence, and the press after a triple-click starts a new one. The release location is
 * owned by the caller (it reports where the pointer was released for popup placement).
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

    private var clickCount = 0
    private var lastPressAt: Point? = null
    private var lastPressMs = 0L

    fun onPressed(point: Point, nowMs: Long) {
        val previous = lastPressAt
        val continues = previous != null &&
            clickCount in 1..2 &&
            nowMs - lastPressMs in 0..multiClickIntervalMs &&
            previous.distance(point) <= multiClickSlopPx
        clickCount = if (continues) clickCount + 1 else 1
        lastPressAt = point
        lastPressMs = nowMs
        start = point
        dragged = false
    }

    fun onMoved(point: Point) {
        val origin = start ?: return
        if (origin.distance(point) >= minDistancePx) dragged = true
    }

    /**
     * Ends the gesture. Returns true when the press had become a drag or was the second or
     * third click of a sequence; always resets the press, so a press without a matching
     * release cannot leak held state into the next gesture.
     */
    fun onReleased(): Boolean {
        val pressed = start != null
        val selected = pressed && (dragged || clickCount >= 2)
        // A drag ends the click sequence; so does a release that never had a press.
        if (!pressed || dragged) clickCount = 0
        start = null
        dragged = false
        return selected
    }

    /** Forgets the current press and the click sequence, for a press the caller does not track. */
    fun reset() {
        start = null
        dragged = false
        clickCount = 0
        lastPressAt = null
    }

    companion object {
        const val DEFAULT_MIN_DISTANCE_PX = 5.0

        /** Windows' default double-click time; the host passes the platform value when it has one. */
        const val DEFAULT_MULTI_CLICK_INTERVAL_MS = 500L

        /** The largest press-to-press distance that still continues a click sequence. */
        const val DEFAULT_MULTI_CLICK_SLOP_PX = 4.0
    }
}
