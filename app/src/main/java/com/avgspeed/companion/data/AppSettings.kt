package com.avgspeed.companion.data

import com.avgspeed.companion.domain.Baseline
import com.avgspeed.companion.domain.BaselineResolver
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.CalibrationEntry
import com.avgspeed.companion.domain.FuelType
import com.avgspeed.companion.domain.ReferenceData
import com.avgspeed.companion.domain.Transmission
import com.avgspeed.companion.domain.VehicleValidation
import com.avgspeed.companion.domain.NormalizedPosition
import com.avgspeed.companion.domain.Totals

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

enum class WidgetSize { SMALL, MEDIUM, LARGE }

data class AppSettings(
    val autoShow: Boolean = true,
    val mode: AverageMode = AverageMode.TOTAL,
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val size: WidgetSize = WidgetSize.MEDIUM,
    val opacityPercent: Int = 90,
    val locked: Boolean = false,
    val portraitPosition: NormalizedPosition? = null,
    val landscapePosition: NormalizedPosition? = null,
    /** The minimized bubble; until it has been dragged it follows the widget's position. */
    val portraitBubblePosition: NormalizedPosition? = null,
    val landscapeBubblePosition: NormalizedPosition? = null,
    val onboardingSeen: Boolean = false,
    /** M Edition: the user's own vehicle. Fuel figures need [consumptionLPer100Km]. */
    val vehicleMake: String = "",
    val vehicleModel: String = "",
    val consumptionLPer100Km: Double? = null,
    val fuelPricePerLiter: Double? = null,
    /** Which fuel lines the widget shows; the whole block is hidden without a vehicle. */
    val showFuel: Boolean = true,
    val showFuelSpeed: Boolean = true,
    val showFuelNow: Boolean = true,
    val showFuelAverage: Boolean = true,
    val showFuelUsed: Boolean = true,
    /** 1.2.M: more vehicle details, all optional. */
    val vehicleYear: Int? = null,
    val vehicleEngine: String = "",
    val fuelType: FuelType = FuelType.UNSET,
    val transmission: Transmission = Transmission.UNSET,
    val showFuelCost: Boolean = true,
    /** Calibration from refuelling entries is optional; the history is kept either way. */
    val useCalibration: Boolean = true,
    val calibration: List<CalibrationEntry> = emptyList(),
    /** Cached external reference data (works offline); never replaces [consumptionLPer100Km]. */
    val reference: ReferenceData? = null,
) {
    /** True when the user has entered their own consumption. */
    val hasVehicle: Boolean get() = consumptionLPer100Km != null

    /**
     * The baseline all fuel figures start from, or null when there is none (nothing entered and no
     * usable reference) or the vehicle is electric.
     */
    fun baseline(nowMillis: Long): Baseline? {
        if (!VehicleValidation.fuelFiguresApply(fuelType)) return null
        return BaselineResolver.resolve(consumptionLPer100Km, reference, calibration, useCalibration, nowMillis)
    }

    companion object {
        const val MIN_OPACITY = 50
        const val MAX_OPACITY = 100
    }
}

/** The measurement half of the persisted record; written as one atomic unit. */
data class MeasurementSnapshot(
    val totals: Totals = Totals(),
    /** True between Start and Stop; still true after a restart means the process was killed. */
    val sessionActive: Boolean = false,
    val interrupted: Boolean = false,
    /** For display only; never used in calculations. */
    val checkpointWallMillis: Long = 0L,
    /** Monotonic write counter: an older queued write can never replace a newer one. */
    val revision: Long = 0L,
)

data class StoredRecord(
    val measurement: MeasurementSnapshot = MeasurementSnapshot(),
    val settings: AppSettings = AppSettings(),
    /** The stored file was unreadable. Nothing is overwritten until the user resets. */
    val corrupted: Boolean = false,
)

interface StatsRepository {
    suspend fun load(): StoredRecord

    /** Atomic. Ignored if [snapshot] is not newer than what is stored. */
    suspend fun saveMeasurement(snapshot: MeasurementSnapshot)

    suspend fun saveSettings(settings: AppSettings)

    /** Explicit user reset: also clears the corruption marker. */
    suspend fun resetMeasurement(snapshot: MeasurementSnapshot)
}
