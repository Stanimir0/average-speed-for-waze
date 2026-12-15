package com.avgspeed.companion

import com.avgspeed.companion.domain.FuelEstimator
import com.avgspeed.companion.domain.FuelInput
import com.avgspeed.companion.domain.FuelInputError
import com.avgspeed.companion.domain.FuelModelConfig
import com.avgspeed.companion.domain.FuelValidation
import com.avgspeed.companion.domain.SpeedConsumptionModel
import com.avgspeed.companion.domain.SpeedSmoother
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelTest {
    private fun consumption(text: String) = FuelValidation.parseConsumption(text)

    private fun assertInvalid(expected: FuelInputError, result: FuelInput<*>) {
        assertEquals(FuelInput.Invalid(expected), result)
    }

    // ---- the formulas

    @Test
    fun `fuel used is distance times consumption over 100`() {
        assertEquals(4.25, FuelEstimator.fuelUsedLiters(50_000.0, 8.5), 1e-9)
        assertEquals(0.0, FuelEstimator.fuelUsedLiters(0.0, 8.5), 0.0)
        assertEquals(0.85, FuelEstimator.fuelUsedLiters(10_000.0, 8.5), 1e-9)
        assertEquals(12.0, FuelEstimator.fuelUsedLiters(200_000.0, 6.0), 1e-9)
        assertEquals(0.0535, FuelEstimator.fuelUsedLiters(1_000.0, 5.35), 1e-9)
        assertEquals(31.5, FuelEstimator.fuelUsedLiters(100_000.0, 31.5), 1e-9)
    }

    @Test
    fun `bad distances never give negative or invalid fuel`() {
        assertEquals(0.0, FuelEstimator.fuelUsedLiters(-5.0, 8.0), 0.0)
        assertEquals(0.0, FuelEstimator.fuelUsedLiters(Double.NaN, 8.0), 0.0)
        assertEquals(0.0, FuelEstimator.fuelUsedLiters(Double.POSITIVE_INFINITY, 8.0), 0.0)
    }

    @Test
    fun `cost is fuel used times price`() {
        assertEquals(7.65, FuelEstimator.cost(4.25, 1.8), 1e-9)
        assertEquals(0.0, FuelEstimator.cost(0.0, 2.5), 0.0)
    }

    @Test
    fun `the implied average equals the configured value`() {
        for ((km, l100) in listOf(1.0 to 8.5, 50.0 to 8.5, 123.4 to 5.7, 0.5 to 30.0)) {
            val liters = FuelEstimator.fuelUsedLiters(km * 1000, l100)
            assertEquals(l100, FuelEstimator.impliedAverage(liters, km * 1000)!!, 1e-9)
        }
        assertNull(FuelEstimator.impliedAverage(0.0, 0.0))
    }

    // ---- validation

    @Test
    fun `valid consumption with a point or a comma`() {
        assertEquals(FuelInput.Valid(8.5), consumption("8.5"))
        assertEquals(FuelInput.Valid(8.5), consumption("8,5"))
        assertEquals(FuelInput.Valid(8.5), consumption("  8.5  "))
        assertEquals(FuelInput.Valid(10.0), consumption("10"))
        assertEquals(FuelInput.Valid(0.5), consumption(".5"))
        assertEquals(FuelInput.Valid(100.0), consumption("100"))
    }

    @Test
    fun `consumption rejects empty, zero and negative values`() {
        assertInvalid(FuelInputError.EMPTY, consumption(""))
        assertInvalid(FuelInputError.EMPTY, consumption("   "))
        assertInvalid(FuelInputError.NOT_POSITIVE, consumption("0"))
        assertInvalid(FuelInputError.NOT_POSITIVE, consumption("0.0"))
        assertInvalid(FuelInputError.NOT_POSITIVE, consumption("0,00"))
        assertInvalid(FuelInputError.NOT_POSITIVE, consumption("-8.5"))
        assertInvalid(FuelInputError.NOT_POSITIVE, consumption("-0"))
    }

    @Test
    fun `consumption rejects text, special values and absurd numbers`() {
        for (bad in listOf("abc", "8.5.3", "8..5", "1e3", "NaN", "Infinity", "-Infinity", "8 5", "8.5L", "+8.5", "--5", ".", ",", "1,234.5")) {
            assertInvalid(FuelInputError.NOT_A_NUMBER, consumption(bad))
        }
        assertInvalid(FuelInputError.TOO_LARGE, consumption("100.01"))
        assertInvalid(FuelInputError.TOO_LARGE, consumption("850"))
        assertInvalid(FuelInputError.TOO_LARGE, consumption("99999999999999999999999"))
    }

    @Test
    fun `price is optional but must be valid when given`() {
        assertEquals(FuelInput.Valid(null), FuelValidation.parsePrice(""))
        assertEquals(FuelInput.Valid(null), FuelValidation.parsePrice("   "))
        assertEquals(FuelInput.Valid(1.89), FuelValidation.parsePrice("1,89"))
        assertEquals(FuelInput.Valid(2.5), FuelValidation.parsePrice("2.5"))
        assertInvalid(FuelInputError.NOT_POSITIVE, FuelValidation.parsePrice("-1"))
        assertInvalid(FuelInputError.NOT_POSITIVE, FuelValidation.parsePrice("0"))
        assertInvalid(FuelInputError.NOT_A_NUMBER, FuelValidation.parsePrice("cheap"))
        assertInvalid(FuelInputError.TOO_LARGE, FuelValidation.parsePrice("1000.5"))
    }

    @Test
    fun `names are trimmed, collapsed and length limited`() {
        assertEquals(FuelInput.Valid("Peugeot"), FuelValidation.cleanName("  Peugeot "))
        assertEquals(FuelInput.Valid("Land Rover"), FuelValidation.cleanName("Land    Rover"))
        assertEquals(FuelInput.Valid(""), FuelValidation.cleanName("   "))
        assertEquals(FuelInput.Valid("Москвич 412"), FuelValidation.cleanName("Москвич 412"))
        assertInvalid(FuelInputError.TOO_LONG, FuelValidation.cleanName("x".repeat(41)))
        assertInvalid(FuelInputError.INVALID_TEXT, FuelValidation.cleanName("bad\u0000name"))
        assertEquals(FuelInput.Valid("x".repeat(40)), FuelValidation.cleanName("x".repeat(40)))
    }

    // ---- the speed heuristic

    private val model = SpeedConsumptionModel()

    @Test
    fun `the factor follows the documented table and interpolates`() {
        assertEquals(1.0, model.factor(60.0), 1e-9)
        assertEquals(1.7, model.factor(10.0), 1e-9)
        assertEquals(1.025, model.factor(50.0), 1e-9)
        assertEquals(1.19, model.factor(110.0), 1e-9)
        // Held flat beyond the table, never extreme.
        assertEquals(2.1, model.factor(200.0), 1e-9)
        assertEquals(2.1, model.factor(10_000.0), 1e-9)
    }

    @Test
    fun `the curve is U shaped with its minimum at moderate speed`() {
        val speeds = (5..160 step 5).map { it.toDouble() }
        val best = speeds.minBy { model.factor(it) }
        assertTrue("minimum at $best", best in 60.0..90.0)
        assertTrue(model.factor(10.0) > model.factor(40.0))
        assertTrue(model.factor(150.0) > model.factor(100.0))
        assertTrue(speeds.all { model.factor(it) in 0.8..2.2 })
    }

    @Test
    fun `current consumption scales the user's baseline`() {
        assertEquals(8.5, model.litersPer100Km(8.5, 60.0)!!, 1e-9)
        assertEquals(8.5 * 1.7, model.litersPer100Km(8.5, 10.0)!!, 1e-9)
        assertEquals(4.0 * 1.3, model.litersPer100Km(4.0, 120.0)!!, 1e-9)
    }

    @Test
    fun `nothing is estimated while stationary or without speed`() {
        assertNull(model.litersPer100Km(8.5, null))
        assertNull(model.litersPer100Km(8.5, 0.0))
        assertNull(model.litersPer100Km(8.5, 4.9))
        assertNull(model.litersPer100Km(8.5, Double.NaN))
        assertNotNull(model.litersPer100Km(8.5, 5.0))
    }

    @Test
    fun `a custom configuration changes the result without code changes`() {
        val flat = SpeedConsumptionModel(FuelModelConfig(factors = listOf(0.0 to 1.0, 200.0 to 1.0)))
        assertEquals(7.0, flat.litersPer100Km(7.0, 30.0)!!, 1e-9)
        assertEquals(7.0, flat.litersPer100Km(7.0, 150.0)!!, 1e-9)
    }

    // ---- smoothing

    @Test
    fun `smoothing damps a spike and settles on a steady speed`() {
        val smoother = SpeedSmoother()
        var t = 0L
        fun step(mps: Double?): Double? {
            t += 1_000_000_000L
            return smoother.update(mps, t)
        }
        assertEquals(36.0, step(10.0)!!, 1e-9)
        repeat(10) { step(10.0) }
        val spiked = step(60.0)!!
        assertTrue("one wild fix must not jump to 216 km/h: $spiked", spiked < 80.0)
        var settled = spiked
        repeat(60) { settled = step(10.0)!! }
        assertEquals(36.0, settled, 0.5)
    }

    @Test
    fun `smoothing clamps absurd speeds and resets without a speed`() {
        val smoother = SpeedSmoother()
        assertEquals(220.0, smoother.update(500.0, 1_000_000_000L)!!, 1e-9)
        assertNull(smoother.update(null, 2_000_000_000L))
        assertNull(smoother.valueKmh)
        assertNull(smoother.update(Double.NaN, 3_000_000_000L))
        assertNull(smoother.update(-1.0, 4_000_000_000L))
        assertEquals(36.0, smoother.update(10.0, 5_000_000_000L)!!, 1e-9)
    }

    @Test
    fun `smoothing ignores out of order fixes`() {
        val smoother = SpeedSmoother()
        smoother.update(10.0, 5_000_000_000L)
        val before = smoother.valueKmh
        smoother.update(30.0, 4_000_000_000L)
        assertEquals(before, smoother.valueKmh)
    }

    @Test
    fun `smoothing depends on elapsed time, not on the number of fixes`() {
        val fast = SpeedSmoother()
        val slow = SpeedSmoother()
        fast.update(0.0, 0L)
        slow.update(0.0, 0L)
        for (i in 1..10) fast.update(10.0, i * 100_000_000L)
        slow.update(10.0, 1_000_000_000L)
        assertEquals(slow.valueKmh!!, fast.valueKmh!!, 1e-6)
    }
}
