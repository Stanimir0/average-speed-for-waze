package com.avgspeed.companion

import com.avgspeed.companion.domain.AverageSpeedCalculator
import com.avgspeed.companion.domain.DrivingContext
import com.avgspeed.companion.domain.FuelEngine
import com.avgspeed.companion.domain.FuelModelConfig
import com.avgspeed.companion.domain.SpeedConsumptionModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelEngineTest {
    private val second = 1_000_000_000L

    /** Feeds one speed per second for [seconds] seconds, returning the last factor. */
    private fun FuelEngine.cruise(kmh: Double, seconds: Int, startNanos: Long = 0L): Long {
        var t = startNanos
        repeat(seconds) {
            t += second
            onSample(kmh / 3.6, t, kmh / 3.6)
        }
        return t
    }

    @Test
    fun `a steady speed gives the speed curve factor with no acceleration`() {
        val engine = FuelEngine()
        engine.cruise(60.0, 40)
        assertEquals(1.0, engine.factor!!, 0.01)
        assertEquals(0.0, engine.accelMps2, 0.0)
        assertEquals(60.0, engine.speedKmh!!, 0.1)
        val slow = FuelEngine().also { it.cruise(10.0, 40) }
        assertTrue(slow.factor!! > 1.5)
        val fast = FuelEngine().also { it.cruise(140.0, 60) }
        assertTrue(fast.factor!! > 1.5)
    }

    @Test
    fun `GPS noise around a steady speed is not treated as acceleration`() {
        val engine = FuelEngine()
        var t = 0L
        val speeds = listOf(16.7, 16.9, 16.5, 16.8, 16.6, 17.0, 16.4, 16.8, 16.7, 16.6)
        repeat(40) { i ->
            t += second
            engine.onSample(speeds[i % speeds.size], t, 16.7)
            assertEquals("step $i", 0.0, engine.accelMps2, 0.0)
        }
        assertEquals(1.0, engine.factor!!, 0.03)
    }

    @Test
    fun `real acceleration raises the factor and braking lowers it a little`() {
        val steady = FuelEngine().also { it.cruise(50.0, 40) }.factor!!
        val accelerating = FuelEngine()
        var t = accelerating.cruise(50.0, 30)
        var v = 50.0
        var peak = 0.0
        repeat(8) {
            t += second
            v += 3.0 * 3.6 // 3 m/s squared
            accelerating.onSample(v / 3.6, t, v / 3.6)
            peak = maxOf(peak, accelerating.factor!!)
        }
        assertTrue("peak $peak vs steady $steady", peak > steady * 1.1)
        assertTrue(accelerating.accelMps2 > 0.0)

        val braking = FuelEngine()
        t = braking.cruise(80.0, 30)
        val cruiseFactor = braking.factor!!
        v = 80.0
        var low = cruiseFactor
        repeat(6) {
            t += second
            v -= 2.0 * 3.6
            braking.onSample(v / 3.6, t, v / 3.6)
            low = minOf(low, braking.factor!!)
        }
        assertTrue(braking.accelMps2 < 0.0)
        assertTrue("braking $low vs cruise $cruiseFactor", low < cruiseFactor)
        assertTrue("never extreme", low > 0.6)
    }

    @Test
    fun `the factor changes smoothly after a sudden speed change`() {
        val engine = FuelEngine()
        var t = engine.cruise(60.0, 30)
        val before = engine.factor!!
        t += second
        engine.onSample(150.0 / 3.6, t, 41.0) // one wild fix
        val after = engine.factor!!
        assertTrue("jump $before -> $after", after - before < 0.5)
    }

    @Test
    fun `absurd speeds are clamped and the factor stays within its limits`() {
        val engine = FuelEngine()
        engine.cruise(900.0, 60)
        val config = FuelModelConfig()
        assertTrue(engine.speedKmh!! <= config.maxSpeedKmh + 1e-9)
        assertTrue(engine.factor!! <= config.totalMaxFactor)
        assertTrue(engine.factor!! >= config.totalMinFactor)
    }

    @Test
    fun `without a speed there is no factor and distance counts neutrally`() {
        val engine = FuelEngine()
        assertEquals(1.0, engine.onSample(null, second, 10.0), 0.0)
        assertNull(engine.factor)
        assertNull(engine.speedKmh)
        engine.cruise(60.0, 10)
        assertNotNull(engine.factor)
        engine.onSample(null, 20 * second, 0.0)
        assertNull(engine.factor)
        assertEquals(0.0, engine.accelMps2, 0.0)
    }

    @Test
    fun `stop and go driving costs more than the same speed driven steadily`() {
        // Cruising at 30 km/h versus 15 s at 60 km/h and then 20 s stopped (traffic lights).
        val steady = FuelEngine()
        var t = 0L
        var steadyWeighted = 0.0
        var steadyMeters = 0.0
        repeat(240) {
            t += second
            val meters = 30.0 / 3.6
            steadyWeighted += meters * steady.onSample(30.0 / 3.6, t, meters)
            steadyMeters += meters
        }
        val stopGo = FuelEngine()
        t = 0L
        var goWeighted = 0.0
        var goMeters = 0.0
        repeat(12) {
            repeat(15) {
                t += second
                val meters = 60.0 / 3.6
                goWeighted += meters * stopGo.onSample(60.0 / 3.6, t, meters)
                goMeters += meters
            }
            repeat(20) {
                t += second
                stopGo.onSample(0.0, t, 0.0) // standing still: no distance, nothing is counted
            }
        }
        assertTrue(stopGo.stopsPerKm > 0.5)
        assertEquals(DrivingContext.URBAN, stopGo.context)
        assertEquals("stopped time adds no distance", 12 * 15 * 60.0 / 3.6, goMeters, 1e-6)
        // The stop-and-go car is not charged for the idle seconds, only for the driving.
        assertTrue(goWeighted / goMeters > 0.8)
        assertTrue(steadyWeighted / steadyMeters > 1.1) // 30 km/h is a thirsty speed on its own
    }

    @Test
    fun `driving context follows the running average speed`() {
        val city = FuelEngine().also { it.cruise(25.0, 120) }
        assertEquals(DrivingContext.URBAN, city.context)
        val road = FuelEngine().also { it.cruise(70.0, 150) }
        assertEquals(DrivingContext.EXTRA_URBAN, road.context)
        val motorway = FuelEngine().also { it.cruise(120.0, 200) }
        assertEquals(DrivingContext.MOTORWAY, motorway.context)
        val tooEarly = FuelEngine().also { it.cruise(120.0, 10) }
        assertEquals(DrivingContext.UNKNOWN, tooEarly.context)
    }

    @Test
    fun `reset forgets everything`() {
        val engine = FuelEngine().also { it.cruise(120.0, 100) }
        engine.reset()
        assertNull(engine.factor)
        assertNull(engine.speedKmh)
        assertEquals(DrivingContext.UNKNOWN, engine.context)
        assertEquals(0.0, engine.stopsPerKm, 0.0)
    }

    @Test
    fun `reference city and highway data reshapes only the slow part of the curve`() {
        val model = SpeedConsumptionModel()
        // Generic ratio 1.25 means no change.
        assertEquals(1.0, model.urbanScale(1.25), 1e-9)
        assertEquals(1.0, model.urbanScale(null), 0.0)
        assertEquals(1.0, model.urbanScale(Double.NaN), 0.0)
        // A car that is much thirstier in town than the generic curve: the slow part is steeper.
        assertEquals(2.0, model.urbanScale(1.5), 1e-9)
        // A hybrid (city better than highway): flattened, but never below half.
        assertEquals(0.5, model.urbanScale(0.9), 1e-9)
        val generic = model.factor(20.0)
        assertTrue(model.factor(20.0, urbanScale = 2.0) > generic)
        assertTrue(model.factor(20.0, urbanScale = 0.5) < generic)
        // At and above 60 km/h the curve is the same.
        assertEquals(model.factor(100.0), model.factor(100.0, urbanScale = 2.0), 0.0)
        assertEquals(1.0, model.factor(60.0, urbanScale = 2.0), 1e-9)
    }

    // ---- the fuel weight in the totals, with the real speed calculator

    @Test
    fun `fuel factor meters only ever grow with accepted distance`() {
        val calculator = AverageSpeedCalculator()
        calculator.addFuelFactorMeters(-5.0)
        calculator.addFuelFactorMeters(Double.NaN)
        calculator.addFuelFactorMeters(0.0)
        assertEquals(0.0, calculator.totals.fuelFactorMeters, 0.0)
        calculator.addFuelFactorMeters(120.5)
        calculator.addFuelFactorMeters(10.0)
        assertEquals(130.5, calculator.totals.fuelFactorMeters, 1e-9)
        calculator.reset(0L)
        assertEquals(0.0, calculator.totals.fuelFactorMeters, 0.0)
    }

    @Test
    fun `restoring damaged saved totals cleans the fuel weight`() {
        val calculator = AverageSpeedCalculator()
        calculator.restore(com.avgspeed.companion.domain.Totals(fuelFactorMeters = Double.NaN))
        assertEquals(0.0, calculator.totals.fuelFactorMeters, 0.0)
        calculator.restore(com.avgspeed.companion.domain.Totals(fuelFactorMeters = -4.0))
        assertEquals(0.0, calculator.totals.fuelFactorMeters, 0.0)
        calculator.restore(com.avgspeed.companion.domain.Totals(distanceMeters = 500.0, fuelFactorMeters = 640.0))
        assertEquals(640.0, calculator.totals.fuelFactorMeters, 0.0)
    }
}
