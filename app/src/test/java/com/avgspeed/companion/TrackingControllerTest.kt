package com.avgspeed.companion

import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.MeasurementSnapshot
import com.avgspeed.companion.data.StoredRecord
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.Totals
import com.avgspeed.companion.domain.TrackingState
import com.avgspeed.companion.domain.VisibilityOverride
import com.avgspeed.companion.tracking.TrackingController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingControllerTest {
    private val clock = FakeClock()
    private val repository = FakeRepository()

    private fun controller() = TrackingController(repository, clock, CoroutineScope(Dispatchers.Unconfined))
        .also { runBlocking { it.ensureLoaded() } }

    private var meters = 0.0

    /** One fix per second at 10 m/s. */
    private fun TrackingController.drive(generation: Int, seconds: Int) {
        repeat(seconds) {
            clock.nanos += SECOND
            meters += 10
            onSamples(generation, listOf(fix(clock.nanos / 1e9, meters, 10f)))
            tick()
        }
    }

    @Test
    fun `AC-22 repeated start and stop are idempotent`() {
        val controller = controller()
        val first = controller.start()!!
        assertEquals(first, controller.start())
        controller.stop()
        val writes = repository.measurementWrites
        controller.stop()
        assertEquals(writes, repository.measurementWrites)
        assertFalse(controller.state.value.active)
    }

    @Test
    fun `checkpoints are written about every five seconds and on stop`() {
        val controller = controller()
        val generation = controller.start()!!
        controller.drive(generation, 30)
        assertTrue(repository.measurementWrites in 5..8)
        controller.stop()
        assertEquals(controller.state.value.totals, repository.record.measurement.totals)
        assertFalse(repository.record.measurement.sessionActive)
    }

    @Test
    fun `checkpoints also happen when only location callbacks run`() {
        val controller = controller()
        val generation = controller.start()!!
        repeat(12) {
            clock.nanos += SECOND
            meters += 10
            controller.onSamples(generation, listOf(fix(clock.nanos / 1e9, meters, 10f)))
        }
        assertTrue(repository.record.measurement.totals.distanceMeters >= 40.0)
    }

    @Test
    fun `AC-09 visibility changes never touch tracking or totals`() {
        val controller = controller()
        val generation = controller.start()!!
        controller.drive(generation, 10)
        val before = controller.state.value
        controller.setOverride(VisibilityOverride.MANUAL_HIDDEN)
        controller.setOverride(VisibilityOverride.MANUAL_VISIBLE)
        assertEquals(before.totals, controller.state.value.totals)
        assertEquals(generation, controller.start())
    }

    @Test
    fun `a new start resets the manual visibility override`() {
        val controller = controller()
        controller.start()
        controller.setOverride(VisibilityOverride.MANUAL_HIDDEN)
        controller.stop()
        controller.start()
        assertEquals(VisibilityOverride.AUTO, controller.state.value.override)
    }

    @Test
    fun `AC-10 samples after stop or from an old subscription are discarded`() {
        val controller = controller()
        val old = controller.start()!!
        controller.drive(old, 10)
        controller.stop()
        val stopped = controller.state.value.totals
        controller.drive(old, 10)
        assertEquals(stopped, controller.state.value.totals)
        clock.nanos += 3_600 * SECOND
        val generation = controller.start()!!
        controller.drive(old, 5)
        assertEquals(stopped, controller.state.value.totals)
        controller.drive(generation, 10)
        assertEquals(stopped.totalEligibleMillis + 9_000, controller.state.value.totals.totalEligibleMillis)
    }

    @Test
    fun `AC-07 reset clears totals durably, keeps settings and tracking`() = runBlocking {
        val controller = controller()
        controller.updateSettings { it.copy(mode = AverageMode.MOVING) }
        val generation = controller.start()!!
        controller.drive(generation, 10)
        val stale = fix(clock.nanos / 1e9, meters, 10f)

        assertTrue(controller.reset())
        assertTrue(controller.state.value.active)
        assertEquals(AverageMode.MOVING, controller.state.value.settings.mode)
        assertTrue(repository.record.measurement.totals.isEmpty)

        controller.onSamples(generation, listOf(stale))
        assertTrue(controller.state.value.totals.isEmpty)
        assertEquals(TrackingState.WAITING_FOR_FIX, controller.state.value.trackingState)
    }

    @Test
    fun `AC-23 an older queued checkpoint cannot overwrite a reset`() = runBlocking {
        val controller = controller()
        val generation = controller.start()!!
        controller.drive(generation, 20)
        val old = repository.record.measurement
        assertFalse(old.totals.isEmpty)
        controller.reset()
        repository.saveMeasurement(old)
        assertTrue(repository.record.measurement.totals.isEmpty)
    }

    @Test
    fun `AC-11 a killed session is restored, flagged and stays stopped`() {
        val saved = Totals(1_000.0, 100_000, 90_000)
        repository.record = StoredRecord(MeasurementSnapshot(totals = saved, sessionActive = true, revision = 7))
        val controller = controller()
        val state = controller.state.value
        assertFalse(state.active)
        assertTrue(state.interrupted)
        assertEquals(saved.copy(hasCoverageGap = true), state.totals)
        assertFalse(repository.record.measurement.sessionActive)
        assertTrue(repository.record.measurement.revision > 7)
    }

    @Test
    fun `AC-11 a cleanly stopped session is not reported as interrupted`() {
        val first = controller()
        val generation = first.start()!!
        first.drive(generation, 10)
        first.stop()
        val second = controller()
        assertFalse(second.state.value.interrupted)
        assertEquals(first.state.value.totals, second.state.value.totals)
    }

    @Test
    fun `location switched off pauses measurement without inventing values`() {
        val controller = controller()
        val generation = controller.start()!!
        controller.drive(generation, 10)
        val before = controller.state.value.totals
        controller.onLocationEnabled(false)
        assertEquals(TrackingState.GPS_UNAVAILABLE, controller.state.value.trackingState)
        controller.drive(generation, 10)
        assertEquals(before.copy(hasCoverageGap = true), controller.state.value.totals)
        controller.onLocationEnabled(true)
        controller.drive(generation, 2)
        assertEquals(before.distanceMeters + 10, controller.state.value.totals.distanceMeters, 0.01)
    }

    @Test
    fun `corrupted storage blocks tracking until an explicit reset`() = runBlocking {
        repository.record = StoredRecord(corrupted = true)
        val controller = controller()
        assertTrue(controller.state.value.corrupted)
        assertNull(controller.start())
        assertEquals(0, repository.measurementWrites)
        assertTrue(controller.reset())
        assertFalse(repository.record.corrupted)
        assertTrue(controller.start() != null)
        Unit
    }

    @Test
    fun `write failures are reported and retried`() = runBlocking {
        val controller = controller()
        val generation = controller.start()!!
        repository.failWrites = true
        controller.drive(generation, 10)
        assertTrue(controller.state.value.saveFailed)
        assertFalse(controller.reset())
        repository.failWrites = false
        controller.drive(generation, 6)
        assertFalse(controller.state.value.saveFailed)
        assertEquals(controller.state.value.totals.distanceMeters, repository.record.measurement.totals.distanceMeters, 60.0)
    }

    @Test
    fun `AC-20 settings are saved without touching totals`() {
        repository.record = StoredRecord(MeasurementSnapshot(totals = Totals(50.0, 10_000, 5_000), revision = 1))
        val controller = controller()
        controller.updateSettings { it.copy(mode = AverageMode.MOVING, opacityPercent = 60, locked = true) }
        assertEquals(AppSettings(mode = AverageMode.MOVING, opacityPercent = 60, locked = true), repository.record.settings)
        assertEquals(Totals(50.0, 10_000, 5_000), controller.state.value.totals)
    }
}
