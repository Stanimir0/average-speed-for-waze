package com.avgspeed.companion

import com.avgspeed.companion.domain.Baseline
import com.avgspeed.companion.domain.BaselineResolver
import com.avgspeed.companion.domain.BaselineSource
import com.avgspeed.companion.domain.Calibration
import com.avgspeed.companion.domain.CalibrationEntry
import com.avgspeed.companion.domain.Confidence
import com.avgspeed.companion.domain.EntryProblem
import com.avgspeed.companion.domain.FuelInput
import com.avgspeed.companion.domain.FuelInputError
import com.avgspeed.companion.domain.FuelType
import com.avgspeed.companion.domain.ReferenceData
import com.avgspeed.companion.domain.ReferenceFreshness
import com.avgspeed.companion.domain.ReferencePolicy
import com.avgspeed.companion.domain.Units
import com.avgspeed.companion.domain.VehicleValidation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleAndCalibrationTest {
    // ---- profile validation

    @Test
    fun `year is optional and must be a plausible four digit year`() {
        assertEquals(FuelInput.Valid(null), VehicleValidation.parseYear("", 2026))
        assertEquals(FuelInput.Valid(null), VehicleValidation.parseYear("  ", 2026))
        assertEquals(FuelInput.Valid(1980), VehicleValidation.parseYear("1980", 2026))
        assertEquals(FuelInput.Valid(1900), VehicleValidation.parseYear("1900", 2026))
        assertEquals(FuelInput.Valid(2027), VehicleValidation.parseYear("2027", 2026))
        for (bad in listOf("1899", "2028", "0", "0000")) {
            assertEquals(bad, FuelInput.Invalid(FuelInputError.OUT_OF_RANGE), VehicleValidation.parseYear(bad, 2026))
        }
        for (bad in listOf("abc", "19.8", "-1980", "19800", "1e3", "١٩٨٠")) {
            assertEquals(bad, FuelInput.Invalid(FuelInputError.NOT_A_NUMBER), VehicleValidation.parseYear(bad, 2026))
        }
    }

    @Test
    fun `engine text is cleaned and limited`() {
        assertEquals(FuelInput.Valid("2.3 D XD2"), VehicleValidation.cleanEngine("  2.3   D XD2 "))
        assertEquals(FuelInput.Valid(""), VehicleValidation.cleanEngine(""))
        assertEquals(FuelInput.Invalid(FuelInputError.TOO_LONG), VehicleValidation.cleanEngine("x".repeat(61)))
        assertEquals(FuelInput.Invalid(FuelInputError.INVALID_TEXT), VehicleValidation.cleanEngine("a\u0007b"))
    }

    @Test
    fun `fuel figures do not apply to electric vehicles`() {
        assertFalse(VehicleValidation.fuelFiguresApply(FuelType.ELECTRIC))
        for (type in FuelType.entries - FuelType.ELECTRIC) assertTrue(VehicleValidation.fuelFiguresApply(type))
    }

    // ---- calibration

    private fun entry(id: Long, km: Double, liters: Double) = CalibrationEntry(id, 0L, km, liters)

    @Test
    fun `an entry gives actual consumption from litres and distance`() {
        assertEquals(9.1, entry(1, 500.0, 45.5).actualLPer100Km, 1e-9)
        assertEquals(8.0, entry(1, 250.0, 20.0).actualLPer100Km, 1e-9)
    }

    @Test
    fun `entries are validated`() {
        assertNull(Calibration.validate(500.0, 45.0))
        assertEquals(EntryProblem.DISTANCE_TOO_SHORT, Calibration.validate(99.0, 8.0))
        assertEquals(EntryProblem.DISTANCE_TOO_LONG, Calibration.validate(3001.0, 200.0))
        assertEquals(EntryProblem.NOT_POSITIVE, Calibration.validate(0.0, 10.0))
        assertEquals(EntryProblem.NOT_POSITIVE, Calibration.validate(300.0, -5.0))
        assertEquals(EntryProblem.NOT_A_NUMBER, Calibration.validate(null, 10.0))
        assertEquals(EntryProblem.NOT_A_NUMBER, Calibration.validate(300.0, Double.NaN))
        assertEquals(EntryProblem.LITERS_TOO_MANY, Calibration.validate(3000.0, 301.0))
        // 3 L over 300 km is 1 L/100 km: allowed edge; 2 L is not plausible.
        assertNull(Calibration.validate(300.0, 3.0))
        assertEquals(EntryProblem.IMPLAUSIBLE, Calibration.validate(300.0, 2.0))
        assertEquals(EntryProblem.IMPLAUSIBLE, Calibration.validate(100.0, 70.0))
    }

    @Test
    fun `no usable entry means no calibration`() {
        assertNull(Calibration.calibrate(8.5, emptyList()))
        assertNull(Calibration.calibrate(8.5, listOf(entry(1, 50.0, 4.0))))
        assertNull(Calibration.calibrate(Double.NaN, listOf(entry(1, 500.0, 45.0))))
        assertNull(Calibration.calibrate(0.0, listOf(entry(1, 500.0, 45.0))))
    }

    @Test
    fun `one entry moves the baseline only part of the way and never more than 15 percent`() {
        // 8.5 entered, one 500 km entry at 9.1: (1000 x 8.5 + 500 x 9.1) / 1500 = 8.7
        val result = Calibration.calibrate(8.5, listOf(entry(1, 500.0, 45.5)))!!
        assertEquals(8.7, result.baseline, 1e-9)
        assertFalse(result.limited)
        assertEquals(1, result.entriesUsed)
        assertEquals(Confidence.LOW, result.confidence)
        // A wild single entry (20 L/100 km) is held to +15%.
        val wild = Calibration.calibrate(8.5, listOf(entry(1, 500.0, 100.0)))!!
        assertEquals(8.5 * 1.15, wild.baseline, 1e-9)
        assertTrue(wild.limited)
        val low = Calibration.calibrate(8.5, listOf(entry(1, 500.0, 15.0)))!!
        assertEquals(8.5 * 0.85, low.baseline, 1e-9)
    }

    @Test
    fun `long trips count for at most 600 km each`() {
        val long = Calibration.calibrate(8.0, listOf(entry(1, 3000.0, 270.0)))!!
        val capped = Calibration.calibrate(8.0, listOf(entry(1, 600.0, 54.0)))!!
        assertEquals(capped.baseline, long.baseline, 1e-9)
    }

    @Test
    fun `several consistent entries converge towards the real value within 40 percent`() {
        val entries = (1L..6L).map { entry(it, 600.0, 60.0) } // 10 L/100 km every time
        val result = Calibration.calibrate(8.0, entries)!!
        // (1000 x 8 + 6 x 600 x 10) / 4600 = 9.565...
        assertEquals((8000.0 + 36000.0) / 4600.0, result.baseline, 1e-9)
        assertEquals(Confidence.MEDIUM, result.confidence)
        assertEquals(6, result.entriesUsed)
        val far = Calibration.calibrate(5.0, (1L..20L).map { entry(it, 600.0, 90.0) })!! // 15 vs 5
        assertEquals(5.0 * 1.4, far.baseline, 1e-9)
    }

    @Test
    fun `unusable entries are ignored and the rest still count`() {
        val result = Calibration.calibrate(
            8.5, listOf(entry(1, 50.0, 40.0), entry(2, 500.0, 45.5), entry(3, 500.0, -1.0)),
        )!!
        assertEquals(1, result.entriesUsed)
        assertEquals(8.7, result.baseline, 1e-9)
    }

    @Test
    fun `editing or deleting entries changes the result accordingly`() {
        val first = entry(1, 500.0, 45.5)
        val second = entry(2, 500.0, 55.0)
        val both = Calibration.calibrate(8.5, listOf(first, second))!!.baseline
        val withoutSecond = Calibration.calibrate(8.5, listOf(first))!!.baseline
        val corrected = Calibration.calibrate(8.5, listOf(first, second.copy(liters = 45.0)))!!.baseline
        assertTrue(both > withoutSecond)
        assertTrue(corrected < both)
        assertEquals(3L, Calibration.nextId(listOf(first, second)))
        assertEquals(1L, Calibration.nextId(emptyList()))
    }

    // ---- reference data, freshness and baseline priority

    private val day = 86_400_000L

    private fun reference(combined: Double? = 7.4, fetched: Long = 0L) = ReferenceData(
        provider = "fueleconomy.gov", vehicleId = "123", label = "1995 Peugeot 505", year = 1995,
        make = "Peugeot", model = "505", combinedLPer100Km = combined, cityLPer100Km = 9.2,
        highwayLPer100Km = 6.0, fuelType = "Regular Gasoline", transmission = "Manual 5-spd", fetchedAtMillis = fetched,
    )

    @Test
    fun `reference data goes fresh then stale then expired`() {
        assertEquals(ReferenceFreshness.FRESH, ReferencePolicy.freshness(0, 90 * day))
        assertEquals(ReferenceFreshness.STALE, ReferencePolicy.freshness(0, 91 * day))
        assertEquals(ReferenceFreshness.STALE, ReferencePolicy.freshness(0, 365 * day))
        assertEquals(ReferenceFreshness.EXPIRED, ReferencePolicy.freshness(0, 366 * day))
        // A clock that is behind the fetch time is not an error.
        assertEquals(ReferenceFreshness.FRESH, ReferencePolicy.freshness(10 * day, 0))
        assertTrue(ReferencePolicy.isUsable(reference(), 200 * day))
        assertFalse(ReferencePolicy.isUsable(reference(), 400 * day))
        assertFalse(ReferencePolicy.isUsable(null, 0))
    }

    @Test
    fun `reference data is converted and has a city to highway ratio`() {
        assertEquals(9.8, Units.mpgToLPer100Km(24.0)!!, 0.01)
        assertEquals(7.84, Units.mpgToLPer100Km(30.0)!!, 0.01)
        assertNull(Units.mpgToLPer100Km(0.0))
        assertNull(Units.mpgToLPer100Km(-5.0))
        assertNull(Units.mpgToLPer100Km(Double.NaN))
        assertEquals(9.2 / 6.0, reference().cityHighwayRatio!!, 1e-9)
        assertNull(reference().copy(highwayLPer100Km = null).cityHighwayRatio)
    }

    private fun resolve(
        user: Double? = null,
        ref: ReferenceData? = null,
        entries: List<CalibrationEntry> = emptyList(),
        use: Boolean = true,
        now: Long = day,
    ): Baseline? = BaselineResolver.resolve(user, ref, entries, use, now)

    @Test
    fun `a value you entered is never replaced by reference data`() {
        val baseline = resolve(user = 8.5, ref = reference(combined = 5.0))!!
        assertEquals(8.5, baseline.lPer100Km, 0.0)
        assertEquals(BaselineSource.USER, baseline.source)
        assertEquals(Confidence.MEDIUM, baseline.confidence)
    }

    @Test
    fun `reference data is used only when nothing was entered and is low confidence`() {
        val baseline = resolve(ref = reference())!!
        assertEquals(7.4, baseline.lPer100Km, 0.0)
        assertEquals(BaselineSource.REFERENCE, baseline.source)
        assertEquals(Confidence.LOW, baseline.confidence)
    }

    @Test
    fun `nothing entered and no usable reference gives no baseline`() {
        assertNull(resolve())
        assertNull(resolve(ref = reference(fetched = 0), now = 400 * day))
        assertNull(resolve(ref = reference(combined = null)))
        assertNull(resolve(user = 0.0))
        assertNull(resolve(user = Double.NaN))
    }

    @Test
    fun `calibration adjusts whichever starting value is used and can be switched off`() {
        val entries = listOf(entry(1, 500.0, 45.5))
        val user = resolve(user = 8.5, entries = entries)!!
        assertEquals(BaselineSource.CALIBRATED_USER, user.source)
        assertEquals(8.7, user.lPer100Km, 1e-9)
        assertNotNull(user.calibration)
        val fromRef = resolve(ref = reference(combined = 8.5), entries = entries)!!
        assertEquals(BaselineSource.CALIBRATED_REFERENCE, fromRef.source)
        val off = resolve(user = 8.5, entries = entries, use = false)!!
        assertEquals(BaselineSource.USER, off.source)
        assertEquals(8.5, off.lPer100Km, 0.0)
        assertNull(off.calibration)
    }

    @Test
    fun `calibration with unusable entries falls back to the original`() {
        val baseline = resolve(user = 8.5, entries = listOf(entry(1, 30.0, 2.0)))!!
        assertEquals(BaselineSource.USER, baseline.source)
        assertEquals(8.5, baseline.lPer100Km, 0.0)
    }
}
