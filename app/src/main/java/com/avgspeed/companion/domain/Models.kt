package com.avgspeed.companion.domain

/** Which average the widget and notification show. Switching never changes stored data. */
enum class AverageMode { TOTAL, MOVING }

/** TRD 3.3 tracking states. Visibility is modelled separately in [VisibilityPolicy]. */
enum class TrackingState { STOPPED, WAITING_FOR_FIX, WAITING_FOR_MOVEMENT, TRACKING, GPS_UNAVAILABLE }

/** The only measurement data that is persisted (TRD 4.1). */
data class Totals(
    val distanceMeters: Double = 0.0,
    val totalEligibleMillis: Long = 0L,
    val movingMillis: Long = 0L,
    val hasCoverageGap: Boolean = false,
    /**
     * M Edition: the sum over the trip of distance x (consumption factor), in metres. Divided by
     * the distance it gives how much thirstier or thriftier than the baseline the driving was.
     * Zero until fuel estimation has seen movement.
     */
    val fuelFactorMeters: Double = 0.0,
) {
    fun averageKmh(mode: AverageMode): Double? {
        val millis = if (mode == AverageMode.TOTAL) totalEligibleMillis else movingMillis
        if (millis <= 0L) return null
        val kmh = 3600.0 * distanceMeters / millis
        return if (kmh.isFinite() && kmh >= 0.0) kmh else null
    }

    val isEmpty: Boolean get() = distanceMeters == 0.0 && totalEligibleMillis == 0L && movingMillis == 0L
}

/** A platform-independent location fix. [elapsedNanos] is monotonic (time since boot). */
data class LocationSample(
    val latitude: Double,
    val longitude: Double,
    val elapsedNanos: Long,
    val accuracyMeters: Float?,
    val speedMps: Float? = null,
    val speedAccuracyMps: Float? = null,
)

/** Initial, not yet field-tuned, parameters (TRD 4.2). */
data class EngineConfig(
    val maxAccuracyMeters: Float = 25f,
    val maxSampleAgeMillis: Long = 5_000,
    val maxIntervalMillis: Long = 5_000,
    val enterMovingMps: Double = 1.5,
    val exitMovingMps: Double = 0.8,
    val confirmationSamples: Int = 2,
    val maxSpeedMps: Double = 75.0,
)
