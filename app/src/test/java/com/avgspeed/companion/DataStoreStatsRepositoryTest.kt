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
