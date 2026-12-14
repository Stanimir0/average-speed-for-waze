package com.avgspeed.companion

import com.avgspeed.companion.domain.GestureResult
import com.avgspeed.companion.domain.TouchGesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchGestureTest {
    private val gesture = TouchGesture(threshold = 20f)

    private fun down() = gesture.down(100f, 100f)

    @Test
    fun `a short still touch is a tap`() {
        down()
        assertEquals(GestureResult.TAP, gesture.up())
    }

    @Test
    fun `jitter within the threshold is still a tap`() {
        down()
        assertNull(gesture.move(112f, 112f, locked = false))
        assertEquals(GestureResult.TAP, gesture.up())
    }

    @Test
    fun `movement beyond the threshold drags and is never a tap`() {
        down()
        assertEquals(30f to 0f, gesture.move(130f, 100f, locked = false))
        assertTrue(gesture.dragging)
        // Coming back to the start is still the same drag.
        assertEquals(0f to 0f, gesture.move(100f, 100f, locked = false))
        assertEquals(GestureResult.DRAG_END, gesture.up())
    }

    @Test
    fun `the threshold is measured as a distance, not per axis`() {
        down()
        assertEquals(15f to 15f, gesture.move(115f, 115f, locked = false))
    }

    @Test
    fun `a locked widget neither drags nor taps when swiped`() {
        down()
        assertNull(gesture.move(200f, 200f, locked = true))
        assertFalse(gesture.dragging)
        assertEquals(GestureResult.NONE, gesture.up())
    }

    @Test
    fun `holding still is a long press, and moving afterwards drags`() {
        down()
        assertTrue(gesture.hold())
        assertEquals(GestureResult.LONG_PRESS, gesture.up())

        down()
        gesture.hold()
        gesture.move(160f, 100f, locked = false)
        assertEquals(GestureResult.DRAG_END, gesture.up())
    }

    @Test
    fun `a long press cannot happen after movement or after the touch ended`() {
        down()
        gesture.move(160f, 100f, locked = false)
        assertFalse(gesture.hold())
        gesture.cancel()
        assertFalse(gesture.hold())
        assertNull(gesture.move(200f, 100f, locked = false))
        assertEquals(GestureResult.NONE, gesture.up())
    }
}
