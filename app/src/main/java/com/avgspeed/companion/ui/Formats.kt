package com.avgspeed.companion.ui

import android.content.Context
import com.avgspeed.companion.R
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.Baseline
import com.avgspeed.companion.domain.BaselineSource
import com.avgspeed.companion.domain.Confidence
import com.avgspeed.companion.domain.DrivingContext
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
        /** Trip average from the estimate itself: fuel used over distance driven. */
        val averageLPer100: Double,
        val usedLiters: Double,
        val cost: Double?,
        val baseline: Baseline,
        val context: DrivingContext,
    )

    private val speedModel = SpeedConsumptionModel()

    /** Below this distance the trip average is too noisy to show; the baseline is shown instead. */
    private const val MIN_TRIP_METERS = 1000.0

    /** Null unless there is a baseline (entered, from reference data or calibrated) and fuel applies. */
    fun fuel(state: TrackingUiState, nowMillis: Long = System.currentTimeMillis()): Fuel? {
        val baseline = state.settings.baseline(nowMillis) ?: return null
        val distance = state.totals.distanceMeters
        // Totals saved by an older version have no factor: count them at the baseline.
        val factorMeters = if (state.totals.fuelFactorMeters > 0.0) state.totals.fuelFactorMeters else distance
        val used = FuelEstimator.fuelUsedLiters(factorMeters, baseline.lPer100Km)
        val average = if (distance >= MIN_TRIP_METERS) {
            FuelEstimator.impliedAverage(used, distance) ?: baseline.lPer100Km
        } else {
            baseline.lPer100Km
        }
        val now = state.fuelFactorNow
            ?.takeIf { (state.liveSpeedKmh ?: 0.0) >= MIN_NOW_KMH }
            ?.let { baseline.lPer100Km * it }
        val price = state.settings.fuelPricePerLiter
        return Fuel(
            speedKmh = state.liveSpeedKmh,
            nowLPer100 = now,
            averageLPer100 = average,
            usedLiters = used,
            cost = price?.let { FuelEstimator.cost(used, it) },
            baseline = baseline,
            context = state.drivingContext,
        )
    }

    private const val MIN_NOW_KMH = 5.0

    private fun one(c: Context, value: Double?) = value?.let { String.format(locale(c), "%.1f", it) } ?: NO_VALUE

    private fun two(c: Context, value: Double) = String.format(locale(c), "%.2f", value)

    fun fuelSpeed(c: Context, f: Fuel) =
        c.getString(R.string.fuel_line_speed, f.speedKmh?.let { String.format(locale(c), "%.0f", it) } ?: NO_VALUE)

    fun fuelNow(c: Context, f: Fuel) = c.getString(R.string.fuel_line_now, one(c, f.nowLPer100))

    fun fuelAverage(c: Context, f: Fuel) = c.getString(R.string.fuel_line_average, one(c, f.averageLPer100))

    fun fuelUsed(c: Context, f: Fuel): String = c.getString(R.string.fuel_line_used, two(c, f.usedLiters))

    fun fuelCost(c: Context, f: Fuel): String? = f.cost?.let { c.getString(R.string.fuel_line_cost, two(c, it)) }

    fun sourceLabel(c: Context, baseline: Baseline) = c.getString(
        when (baseline.source) {
            BaselineSource.USER -> R.string.source_user
            BaselineSource.REFERENCE -> R.string.source_reference
            BaselineSource.CALIBRATED_USER -> R.string.source_cal_user
            BaselineSource.CALIBRATED_REFERENCE -> R.string.source_cal_reference
        },
    )

    fun confidenceLabel(c: Context, confidence: Confidence) = c.getString(
        if (confidence == Confidence.MEDIUM) R.string.confidence_medium else R.string.confidence_low,
    )

    fun contextLabel(c: Context, context: DrivingContext) = c.getString(
        when (context) {
            DrivingContext.UNKNOWN -> R.string.context_unknown
            DrivingContext.URBAN -> R.string.context_urban
            DrivingContext.EXTRA_URBAN -> R.string.context_extra_urban
            DrivingContext.MOTORWAY -> R.string.context_motorway
        },
    )

    /** "8.5 L/100 km" for a value that is known, a dash otherwise. */
    fun lPer100(c: Context, value: Double?): String =
        value?.let { c.getString(R.string.info_value, String.format(locale(c), "%.1f", it)) } ?: NO_VALUE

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
