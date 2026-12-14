package com.avgspeed.companion.domain

import kotlin.math.hypot

enum class GestureResult { TAP, LONG_PRESS, DRAG_END, NONE }

/**
 * Tells a tap, a press-and-hold and a drag apart. Movement beyond [threshold] pixels starts a drag
 * at once (no long press needed), and such a gesture can never end as a tap.
 */
class TouchGesture(private val threshold: Float) {
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var held = false
    private var active = false

    var dragging = false
        private set

    fun down(x: Float, y: Float) {
        downX = x
        downY = y
        moved = false
        held = false
        dragging = false
        active = true
    }

    /** The offset from the start of the drag, or null while this is not (or may not be) a drag. */
    fun move(x: Float, y: Float, locked: Boolean): Pair<Float, Float>? {
        if (!active) return null
        val dx = x - downX
        val dy = y - downY
        if (!moved && hypot(dx, dy) > threshold) {
            moved = true
            dragging = !locked
        }
        return if (dragging) dx to dy else null
    }

    /** Call when the long-press time has passed; true if the finger is still in place. */
    fun hold(): Boolean {
        held = active && !moved
        return held
    }

    fun up(): GestureResult {
        val result = when {
            !active -> GestureResult.NONE
            dragging -> GestureResult.DRAG_END
            moved -> GestureResult.NONE
            held -> GestureResult.LONG_PRESS
            else -> GestureResult.TAP
        }
        cancel()
        return result
    }

    fun cancel() {
        active = false
        dragging = false
    }
}
