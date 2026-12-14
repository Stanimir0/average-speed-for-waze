package com.avgspeed.companion

import com.avgspeed.companion.domain.AverageMode.MOVING
import com.avgspeed.companion.domain.AverageMode.TOTAL
import com.avgspeed.companion.domain.AverageSpeedCalculator
import com.avgspeed.companion.domain.LocationSample
import com.avgspeed.companion.domain.SampleResult
import com.avgspeed.companion.domain.Totals
import com.avgspeed.companion.domain.TrackingState
import com.avgspeed.companion.domain.TrapezoidDistanceEstimator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AverageSpeedCalculatorTest {
    private val engine = AverageSpeedCalculator().apply { startSession(0) }

    private fun feed(sample: LocationSample) = engine.onSample(sample, sample.elapsedNanos)

    /** One fix per second from [from] to [to] inclusive at a constant [speed]. */
    private fun drive(from: Int, to: Int, startMeters: Double, speed: Float): Double {
        var meters = startMeters
        for (t in from..to) {
            if (t > from) meters += speed
            feed(fix(t.toDouble(), meters, speed))
        }
        return meters
    }

    @Test
    fun `AC-01 total and moving averages from the canonical formula`() {
        val totals = Totals(distanceMeters = 60_000.0, totalEligibleMillis = 3_600_000, movingMillis = 2_700_000)
        assertEquals(60.0, totals.averageKmh(TOTAL)!!, 1e-9)
        assertEquals(80.0, totals.averageKmh(MOVING)!!, 1e-9)

        val later = Totals(90_000.0, 5_400_000, 4_500_000)
        assertEquals(60.0, later.averageKmh(TOTAL)!!, 1e-9)
        assertEquals(72.0, later.averageKmh(MOVING)!!, 1e-9)
    }

    @Test
    fun `AC-01 an hour of fixes with a 15 minute stop`() {
        val speed = (60_000.0 / 2700).toFloat()
        val end = drive(1, 2701, 0.0, speed)
        for (t in 2702..3601) feed(fix(t.toDouble(), end, 0f))
        assertEquals(3_600_000, engine.totals.totalEligibleMillis)
        assertEquals(60.0, engine.totals.averageKmh(TOTAL)!!, 0.05)
        assertEquals(80.0, engine.totals.averageKmh(MOVING)!!, 0.05)
    }

    @Test
    fun `AC-02 distance over time, not the mean of samples`() {
        val estimator = TrapezoidDistanceEstimator()
        val a = fix(0.0, 0.0, 10f)
        val first = estimator.distanceMeters(a, a, 10.0, 10.0, 1.0)
        val second = estimator.distanceMeters(a, a, 20.0, 20.0, 3.0)
        val totals = Totals(first + second, 4_000, 4_000)
        assertEquals(70.0, totals.distanceMeters, 1e-9)
        assertEquals(63.0, totals.averageKmh(TOTAL)!!, 1e-9)
    }

    @Test
    fun `trapezoid averages the two ends of an interval`() {
        val a = fix(0.0, 0.0, 10f)
        assertEquals(45.0, TrapezoidDistanceEstimator().distanceMeters(a, a, 10.0, 20.0, 3.0), 1e-9)
    }

    @Test
    fun `irregular sample timing uses real timestamps`() {
        feed(fix(1.0, 0.0, 10f))
        feed(fix(2.0, 10.0, 10f))
        feed(fix(5.0, 70.0, 20f))
        assertEquals(4_000, engine.totals.totalEligibleMillis)
        assertEquals(10.0 + 45.0, engine.totals.distanceMeters, 1e-9)
    }

    @Test
    fun `displacement is used when native speed is unavailable, never added twice`() {
        feed(fix(1.0, 0.0, null))
        feed(fix(2.0, 20.0, null))
        feed(fix(3.0, 40.0, null))
        // The interval ending at the second confirming sample is the first eligible one.
        assertEquals(1_000, engine.totals.movingMillis)
        assertEquals(20.0, engine.totals.distanceMeters, 0.01)
    }

    @Test
    fun `untrustworthy native speed falls back to displacement`() {
        feed(fix(1.0, 0.0, 40f, speedAccuracy = 30f))
        feed(fix(2.0, 20.0, 40f, speedAccuracy = 30f))
        feed(fix(3.0, 40.0, 40f, speedAccuracy = 30f))
        assertEquals(20.0, engine.totals.distanceMeters, 0.01)
    }

    @Test
    fun `AC-03 stationary noise before movement accumulates nothing`() {
        val random = Random(1)
        for (t in 1..600) {
            val speed = if (t % 3 == 0) null else random.nextFloat()
            feed(fix(t.toDouble(), random.nextDouble(-6.0, 6.0), speed, accuracy = 12f))
        }
        assertTrue(engine.totals.isEmpty)
        assertNull(engine.totals.averageKmh(TOTAL))
        assertNull(engine.totals.averageKmh(MOVING))
        assertEquals(TrackingState.WAITING_FOR_MOVEMENT, engine.state)
    }

    @Test
    fun `a single fast sample is not movement`() {
        feed(fix(1.0, 0.0, 0f))
        feed(fix(2.0, 1.0, 3f))
        feed(fix(3.0, 1.0, 0f))
        feed(fix(4.0, 1.0, 3f))
        assertTrue(engine.totals.isEmpty)
    }

    @Test
    fun `slow driving above the threshold is measured`() {
        drive(1, 101, 0.0, 2f)
        assertEquals(100_000, engine.totals.movingMillis)
        assertEquals(7.2, engine.totals.averageKmh(MOVING)!!, 1e-6)
    }

    @Test
    fun `AC-04 a confirmed stop lowers only the total average`() {
        val end = drive(1, 61, 0.0, 10f)
        feed(fix(62.0, end, 0f))
        feed(fix(63.0, end, 0f))
        val atStop = engine.totals
        for (t in 64..123) feed(fix(t.toDouble(), end, 0f))
        assertEquals(atStop.distanceMeters, engine.totals.distanceMeters, 0.0)
        assertEquals(atStop.movingMillis, engine.totals.movingMillis)
        assertEquals(atStop.totalEligibleMillis + 60_000, engine.totals.totalEligibleMillis)
        assertEquals(atStop.averageKmh(MOVING)!!, engine.totals.averageKmh(MOVING)!!, 0.0)
        assertTrue(engine.totals.averageKmh(TOTAL)!! < atStop.averageKmh(TOTAL)!!)
    }

    @Test
    fun `AC-05 a gap adds no distance or time and is flagged`() {
        val end = drive(1, 10, 0.0, 10f)
        val before = engine.totals
        assertEquals(SampleResult.BASELINE, feed(fix(70.0, end + 600, 10f)))
        assertEquals(before.copy(hasCoverageGap = true), engine.totals)
        feed(fix(71.0, end + 610, 10f))
        assertEquals(before.distanceMeters + 10, engine.totals.distanceMeters, 0.01)
        assertEquals(before.totalEligibleMillis + 1_000, engine.totals.totalEligibleMillis)
    }

    @Test
    fun `the watchdog declares silent GPS unavailable`() {
        drive(1, 10, 0.0, 10f)
        assertFalse(engine.checkStale(15 * SECOND))
        assertTrue(engine.checkStale(16 * SECOND))
        assertEquals(TrackingState.GPS_UNAVAILABLE, engine.state)
        assertTrue(engine.totals.hasCoverageGap)
    }

    @Test
    fun `AC-06 duplicate and out of order fixes are ignored and keep the baseline`() {
        val end = drive(1, 10, 0.0, 10f)
        val before = engine.totals
        assertEquals(SampleResult.IGNORED, feed(fix(10.0, end, 10f)))
        assertEquals(SampleResult.IGNORED, engine.onSample(fix(9.0, end - 10, 10f), 10 * SECOND))
        assertEquals(before, engine.totals)
        feed(fix(11.0, end + 10, 10f))
        assertEquals(before.distanceMeters + 10, engine.totals.distanceMeters, 0.01)
    }

    @Test
    fun `AC-06 inaccurate and implausible fixes break the baseline instead of bridging`() {
        val bad = listOf(
            fix(11.0, 110.0, 10f, accuracy = 80f),
            fix(11.0, 110.0, 10f, accuracy = null),
            fix(11.0, 5_000.0, 10f),
            fix(11.0, 110.0, 200f),
            fix(11.0, 110.0, Float.NaN),
            fix(11.0, Double.NaN, 10f),
        )
        for (sample in bad) {
            val engine = AverageSpeedCalculator().apply { startSession(0) }
            for (t in 1..10) engine.onSample(fix(t.toDouble(), t * 10.0, 10f), t * SECOND)
            val before = engine.totals
            assertEquals(sample.toString(), SampleResult.REJECTED, engine.onSample(sample, sample.elapsedNanos))
            assertEquals(SampleResult.BASELINE, engine.onSample(fix(12.0, 120.0, 10f), 12 * SECOND))
            assertEquals(before.copy(hasCoverageGap = true), engine.totals)
        }
    }

    @Test
    fun `cached fixes older than five seconds or than Start are not used`() {
        val fresh = AverageSpeedCalculator().apply { startSession(100 * SECOND) }
        assertEquals(SampleResult.IGNORED, fresh.onSample(fix(99.0, 0.0, 10f), 101 * SECOND))
        assertEquals(SampleResult.IGNORED, fresh.onSample(fix(101.0, 0.0, 10f), 110 * SECOND))
        assertEquals(TrackingState.WAITING_FOR_FIX, fresh.state)
    }

    @Test
    fun `AC-07 reset rejects segments that began before it`() {
        val end = drive(1, 10, 0.0, 10f)
        engine.reset(10 * SECOND)
        assertTrue(engine.totals.isEmpty)
        assertEquals(SampleResult.IGNORED, feed(fix(10.0, end, 10f)))
        assertEquals(SampleResult.BASELINE, feed(fix(11.0, end + 10, 10f)))
        assertTrue(engine.totals.isEmpty)
        feed(fix(12.0, end + 20, 10f))
        assertEquals(10.0, engine.totals.distanceMeters, 0.01)
    }

    @Test
    fun `AC-10 totals survive stop and start and stopped time is not counted`() {
        drive(1, 11, 0.0, 10f)
        val before = engine.totals
        engine.stopSession()
        engine.startSession(5_000 * SECOND)
        assertEquals(before, engine.totals)
        drive(5_001, 5_011, 100.0, 10f)
        assertEquals(before.totalEligibleMillis + 10_000, engine.totals.totalEligibleMillis)
        assertEquals(before.distanceMeters + 100, engine.totals.distanceMeters, 0.01)
        assertFalse(engine.totals.hasCoverageGap)
    }

    @Test
    fun `corrupt restored values are made safe`() {
        engine.restore(Totals(Double.NaN, -5, -1))
        assertTrue(engine.totals.isEmpty)
    }

    @Test
    fun `random input never produces negative or non-finite results`() {
        val random = Random(42)
        var t = 0.0
        var previous = Totals()
        repeat(20_000) {
            t += random.nextDouble(-1.0, 7.0)
            val sample = fix(
                t, random.nextDouble(-500.0, 500.0),
                if (random.nextBoolean()) random.nextFloat() * 90 else null,
                accuracy = random.nextFloat() * 40,
            )
            engine.onSample(sample, sample.elapsedNanos)
            val totals = engine.totals
            assertTrue(totals.distanceMeters >= previous.distanceMeters && totals.distanceMeters.isFinite())
            assertTrue(totals.totalEligibleMillis >= previous.totalEligibleMillis)
            assertTrue(totals.movingMillis >= previous.movingMillis)
            assertTrue(totals.movingMillis <= totals.totalEligibleMillis)
            previous = totals
        }
    }
}
