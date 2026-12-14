package com.avgspeed.companion.ui

import android.content.Context
import com.avgspeed.companion.R
import com.avgspeed.companion.domain.AverageMode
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
