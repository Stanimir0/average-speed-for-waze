package com.avgspeed.companion

import com.avgspeed.companion.domain.Bounds
import com.avgspeed.companion.domain.ForegroundApp
import com.avgspeed.companion.domain.ForegroundReducer
import com.avgspeed.companion.domain.NormalizedPosition
import com.avgspeed.companion.domain.OverlayGeometry
import com.avgspeed.companion.domain.VisibilityInput
import com.avgspeed.companion.domain.VisibilityOverride
import com.avgspeed.companion.domain.VisibilityPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoliciesTest {
    private val auto = VisibilityInput(
        trackingActive = true,
        override = VisibilityOverride.AUTO,
        autoShowEnabled = true,
        usageAccessGranted = true,
        foreground = ForegroundApp.WAZE,
        overlayPermission = true,
        screenInteractive = true,
        deviceLocked = false,
    )

    private fun shows(input: VisibilityInput) = VisibilityPolicy.shouldShow(input)

    @Test
    fun `AC-13 auto mode follows the Waze foreground`() {
        assertTrue(shows(auto))
        assertFalse(shows(auto.copy(foreground = ForegroundApp.OTHER)))
        assertFalse(shows(auto.copy(foreground = ForegroundApp.UNKNOWN)))
    }

    @Test
    fun `AC-14 without usage access only manual show works`() {
        val noAccess = auto.copy(usageAccessGranted = false)
        assertFalse(shows(noAccess))
        assertTrue(shows(noAccess.copy(override = VisibilityOverride.MANUAL_VISIBLE)))
        assertFalse(shows(auto.copy(autoShowEnabled = false)))
    }

    @Test
    fun `Hide always wins, Show never puts the widget over another app`() {
        assertFalse(shows(auto.copy(override = VisibilityOverride.MANUAL_HIDDEN)))
        assertFalse(shows(auto.copy(override = VisibilityOverride.MANUAL_VISIBLE, foreground = ForegroundApp.OTHER)))
        assertFalse(shows(auto.copy(override = VisibilityOverride.MANUAL_VISIBLE, foreground = ForegroundApp.UNKNOWN)))
    }

    @Test
    fun `AC-15 restrictions override manual show`() {
        val manual = auto.copy(override = VisibilityOverride.MANUAL_VISIBLE, usageAccessGranted = false)
        assertTrue(shows(manual))
        assertFalse(shows(manual.copy(overlayPermission = false)))
        assertFalse(shows(manual.copy(screenInteractive = false)))
        assertFalse(shows(manual.copy(deviceLocked = true)))
        assertFalse(shows(manual.copy(trackingActive = false)))
    }

    @Test
    fun `reducer shows Waze at once and hides after two polls`() {
        val reducer = ForegroundReducer()
        assertEquals(ForegroundApp.UNKNOWN, reducer.poll())
        reducer.onResumed("com.waze", "Main")
        assertEquals(ForegroundApp.WAZE, reducer.poll())
        reducer.onPaused("com.waze", "Main")
        reducer.onResumed("other.app", "A")
        assertEquals(ForegroundApp.WAZE, reducer.poll())
        assertEquals(ForegroundApp.OTHER, reducer.poll())
    }

    @Test
    fun `reducer ignores a switch between Waze screens`() {
        val reducer = ForegroundReducer()
        reducer.onResumed("com.waze", "Main")
        reducer.poll()
        reducer.onPaused("com.waze", "Main")
        reducer.onResumed("com.waze", "Search")
        reducer.onPaused("com.waze", "Main")
        assertEquals(ForegroundApp.WAZE, reducer.poll())
        assertEquals(ForegroundApp.WAZE, reducer.poll())
    }

    @Test
    fun `replaying an overlapping window gives the same answer`() {
        val reducer = ForegroundReducer(hideAfterPolls = 1)
        repeat(2) {
            reducer.onResumed("com.waze", "Main")
            reducer.onPaused("com.waze", "Main")
            reducer.onResumed("launcher", "Home")
        }
        assertEquals(ForegroundApp.OTHER, reducer.poll())
    }

    private val bounds = Bounds(0, 80, 1080, 2200)

    @Test
    fun `AC-18 positions are clamped inside the safe area`() {
        assertEquals(0 to 80, OverlayGeometry.clamp(-50, -50, 200, 200, bounds))
        assertEquals(880 to 2000, OverlayGeometry.clamp(5000, 5000, 200, 200, bounds))
        assertEquals(0 to 80, OverlayGeometry.clamp(10, 100, 2000, 3000, bounds))
    }

    @Test
    fun `AC-18 normalized positions survive rotation and size changes`() {
        val saved = OverlayGeometry.normalize(880, 1040, 200, 200, bounds)
        assertEquals(NormalizedPosition(1f, 0.5f), saved.copy(y = Math.round(saved.y * 100) / 100f))
        val landscape = Bounds(0, 0, 2200, 1000)
        val (x, y) = OverlayGeometry.denormalize(saved, 300, 300, landscape)
        assertEquals(1900, x)
        assertTrue(y in 0..700)
    }

    @Test
    fun `default position is bottom right above the bottom bar`() {
        assertEquals(856 to 1680, OverlayGeometry.defaultPosition(200, 200, bounds, 24, 320))
    }
}
