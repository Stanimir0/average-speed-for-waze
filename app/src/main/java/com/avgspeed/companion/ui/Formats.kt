package com.avgspeed.companion.ui

import android.content.Context
import com.avgspeed.companion.R
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.FuelEstimator
import com.avgspeed.companion.domain.SpeedConsumptionModel
import com.avgspeed.companion.domain.TrackingState
import com.avgspeed.companion.tracking.TrackingUiState
import java.util.Locale

/** Text shared by the dashboard, widget and notification. Rounding happens only here. */
object Formats {
    const val NO_VALUE = "—"

    private fun locale(c: Context): Locale = c.resources.configuration.locales[0]

    /** The big number: an em dash while awaiting the first fix, otherwise the held average. */
    fun average(c: Context, state: TrackingUiState, mode: AverageMode = state.settings.mode): String {
        val value = state.totals.averageKmh(mode)
        if (value == null && state.active && state.trackingState == TrackingState.WAITING_FOR_FIX) return NO_VALUE
        return String.format(locale(c), "%.1f", value ?: 0.0)
    }

    fun distance(c: Context, meters: Double): String =
        c.getString(R.string.distance_km, String.format(locale(c), "%.2f", meters / 1000.0))

    fun duration(millis: Long): String {
        val seconds = millis / 1000
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    /** The fuel numbers for one moment, all estimates. Null values are shown as a dash. */
    data class Fuel(
        val speedKmh: Double?,
        val nowLPer100: Double?,
        val averageLPer100: Double,
        val usedLiters: Double,
        val cost: Double?,
    )

    private val speedModel = SpeedConsumptionModel()

    /** Null unless a vehicle is configured. */
    fun fuel(state: TrackingUiState): Fuel? {
        val baseline = state.settings.consumptionLPer100Km ?: return null
        val used = FuelEstimator.fuelUsedLiters(state.totals.distanceMeters, baseline)
        val price = state.settings.fuelPricePerLiter
        return Fuel(
            speedKmh = state.liveSpeedKmh,
            nowLPer100 = speedModel.litersPer100Km(baseline, state.liveSpeedKmh),
            averageLPer100 = baseline,
            usedLiters = used,
            cost = price?.let { FuelEstimator.cost(used, it) },
        )
    }

    private fun one(c: Context, value: Double?) = value?.let { String.format(locale(c), "%.1f", it) } ?: NO_VALUE

    private fun two(c: Context, value: Double) = String.format(locale(c), "%.2f", value)

    fun fuelSpeed(c: Context, f: Fuel) =
        c.getString(R.string.fuel_line_speed, f.speedKmh?.let { String.format(locale(c), "%.0f", it) } ?: NO_VALUE)

    fun fuelNow(c: Context, f: Fuel) = c.getString(R.string.fuel_line_now, one(c, f.nowLPer100))

    fun fuelAverage(c: Context, f: Fuel) = c.getString(R.string.fuel_line_average, one(c, f.averageLPer100))

    fun fuelUsed(c: Context, f: Fuel): String =
        if (f.cost == null) c.getString(R.string.fuel_line_used, two(c, f.usedLiters))
        else c.getString(R.string.fuel_line_used_cost, two(c, f.usedLiters), two(c, f.cost))

    fun vehicleName(settings: com.avgspeed.companion.data.AppSettings) =
        listOf(settings.vehicleMake, settings.vehicleModel).filter { it.isNotBlank() }.joinToString(" ")

    /** One decimal for typing back into a field, with no grouping. */
    fun inputNumber(c: Context, value: Double) = String.format(locale(c), "%s", java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString().replace('.', decimalSeparator(c)))

    private fun decimalSeparator(c: Context) = java.text.DecimalFormatSymbols.getInstance(locale(c)).decimalSeparator

    fun status(c: Context, state: TrackingUiState): String = c.getString(
        when (state.trackingState) {
            TrackingState.STOPPED -> R.string.state_stopped
            TrackingState.WAITING_FOR_FIX -> R.string.state_waiting_fix
            TrackingState.WAITING_FOR_MOVEMENT -> R.string.state_waiting_movement
            TrackingState.TRACKING -> R.string.state_tracking
            TrackingState.GPS_UNAVAILABLE ->
                if (state.locationEnabled) R.string.state_gps_unavailable else R.string.state_location_off
        },
    )

    /** Short widget indicator; null while readings are live. */
    fun widgetIndicator(c: Context, state: TrackingUiState): String? = when (state.trackingState) {
        TrackingState.WAITING_FOR_FIX -> c.getString(R.string.indicator_waiting_fix)
        TrackingState.WAITING_FOR_MOVEMENT -> c.getString(R.string.indicator_waiting_movement)
        TrackingState.GPS_UNAVAILABLE -> c.getString(R.string.indicator_no_gps)
        TrackingState.STOPPED, TrackingState.TRACKING -> null
    }
}
