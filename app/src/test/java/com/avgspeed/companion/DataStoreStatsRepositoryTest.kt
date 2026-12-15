package com.avgspeed.companion

import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.DataStoreStatsRepository
import com.avgspeed.companion.data.MeasurementSnapshot
import com.avgspeed.companion.data.ThemeChoice
import com.avgspeed.companion.data.WidgetSize
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.NormalizedPosition
import com.avgspeed.companion.domain.Totals
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real DataStore on real files; Robolectric supplies the Android SDK level it checks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataStoreStatsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, "stats.preferences_pb")

    /** Runs [block] against a new instance and closes it, as a process restart would. */
    private fun <T> session(block: suspend (DataStoreStatsRepository) -> T): T = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        try {
            block(DataStoreStatsRepository.create({ file }, scope))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private val totals = Totals(1234.5, 60_000, 45_000, hasCoverageGap = true)

    @Test
    fun `AC-11 and AC-20 measurement and settings survive a restart`() {
        val settings = AppSettings(
            autoShow = false, mode = AverageMode.MOVING, theme = ThemeChoice.DARK, size = WidgetSize.LARGE,
            opacityPercent = 55, locked = true, portraitPosition = NormalizedPosition(0.25f, 0.5f),
            portraitBubblePosition = NormalizedPosition(1f, 0f),
            landscapeBubblePosition = NormalizedPosition(0.75f, 1f),
            onboardingSeen = true,
            vehicleMake = "Peugeot", vehicleModel = "504", consumptionLPer100Km = 8.5, fuelPricePerLiter = 1.89,
            showFuelNow = false, showFuelUsed = false,
        )
        val snapshot = MeasurementSnapshot(totals, sessionActive = true, checkpointWallMillis = 99, revision = 3)
        session {
            it.saveMeasurement(snapshot)
            it.saveSettings(settings)
        }
        val loaded = session { it.load() }
        assertEquals(snapshot, loaded.measurement)
        assertEquals(settings, loaded.settings)
        assertFalse(loaded.corrupted)
    }

    @Test
    fun `removing the price or the vehicle is stored as removed`() {
        val full = AppSettings(vehicleMake = "Peugeot", vehicleModel = "504", consumptionLPer100Km = 8.5, fuelPricePerLiter = 2.0)
        session { it.saveSettings(full) }
        session { it.saveSettings(full.copy(fuelPricePerLiter = null)) }
        assertEquals(null, session { it.load() }.settings.fuelPricePerLiter)
        assertEquals(8.5, session { it.load() }.settings.consumptionLPer100Km!!, 0.0)
        session { it.saveSettings(full.copy(vehicleMake = "", vehicleModel = "", consumptionLPer100Km = null, fuelPricePerLiter = null)) }
        val cleared = session { it.load() }.settings
        assertFalse(cleared.hasVehicle)
        assertEquals("", cleared.vehicleMake)
    }

    @Test
    fun `the 1_2 vehicle profile, reference and calibration history survive a restart`() {
        val reference = com.avgspeed.companion.domain.ReferenceData(
            provider = "fueleconomy.gov", vehicleId = "12345", label = "1995 Peugeot 505", year = 1995, make = "Peugeot",
            model = "505", combinedLPer100Km = 10.7, cityLPer100Km = 12.4, highwayLPer100Km = 8.7,
            fuelType = "Regular Gasoline", transmission = "Manual 5-spd", fetchedAtMillis = 123_456L,
        )
        val settings = AppSettings(
            vehicleMake = "Peugeot", vehicleModel = "505", vehicleYear = 1995, vehicleEngine = "2.0 D",
            fuelType = com.avgspeed.companion.domain.FuelType.DIESEL,
            transmission = com.avgspeed.companion.domain.Transmission.MANUAL,
            consumptionLPer100Km = null, showFuelCost = false, useCalibration = false,
            calibration = listOf(
                com.avgspeed.companion.domain.CalibrationEntry(1, 1000L, 500.0, 45.5, 8.5),
                com.avgspeed.companion.domain.CalibrationEntry(2, 2000L, 640.0, 60.0, null),
            ),
            reference = reference,
        )
        val snapshot = MeasurementSnapshot(totals.copy(fuelFactorMeters = 1500.25), sessionActive = false, checkpointWallMillis = 5, revision = 1)
        session { it.saveMeasurement(snapshot); it.saveSettings(settings) }
        val loaded = session { it.load() }
        assertEquals(settings, loaded.settings)
        assertEquals(1500.25, loaded.measurement!!.totals.fuelFactorMeters, 0.0)
        // Removing them is stored as removed.
        session { it.saveSettings(settings.copy(reference = null, calibration = emptyList(), vehicleYear = null)) }
        val cleared = session { it.load() }.settings
        assertEquals(null, cleared.reference)
        assertTrue(cleared.calibration.isEmpty())
        assertEquals(null, cleared.vehicleYear)
    }

    @Test
    fun `a settings file without any vehicle loads with fuel off`() {
        session { it.saveSettings(AppSettings()) }
        val loaded = session { it.load() }.settings
        assertFalse(loaded.hasVehicle)
        assertEquals(null, loaded.fuelPricePerLiter)
        assertTrue(loaded.showFuel)
    }

    @Test
    fun `AC-23 an older revision never replaces a newer one`() {
        session {
            it.saveMeasurement(MeasurementSnapshot(totals, revision = 5))
            it.resetMeasurement(MeasurementSnapshot(revision = 7))
            it.saveMeasurement(MeasurementSnapshot(totals, revision = 6))
        }
        assertTrue(session { it.load() }.measurement.totals.isEmpty)
    }

    @Test
    fun `a damaged file is marked and copied, not silently zeroed`() {
        val garbage = byteArrayOf(0x7f, 0x7f, 0x7f, 0x01, 0x02)
        file.writeBytes(garbage)
        session {
            assertTrue(it.load().corrupted)
            // Checkpoints are refused while the user has not reset.
            it.saveMeasurement(MeasurementSnapshot(totals, revision = 1))
            assertTrue(it.load().measurement.totals.isEmpty)
        }
        assertTrue(File(file.path + ".corrupt").readBytes().contentEquals(garbage))
        session { it.resetMeasurement(MeasurementSnapshot(revision = 1)) }
        assertFalse(session { it.load() }.corrupted)
    }
}
