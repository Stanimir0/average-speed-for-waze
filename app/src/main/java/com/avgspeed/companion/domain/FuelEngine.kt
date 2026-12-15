package com.avgspeed.companion.domain

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** What kind of driving the recent past looks like. Inferred from speed only; a rough guide. */
enum class DrivingContext { UNKNOWN, URBAN, EXTRA_URBAN, MOTORWAY }

/**
 * Turns the stream of GPS speeds into a consumption *factor*: consumption relative to the
 * driver's baseline (1.0 = as the baseline says). It never sees litres, so it does not depend
 * on the baseline, and the baseline can change later without invalidating anything stored.
 *
 * Inputs: current speed (smoothed), acceleration and braking (from the change of smoothed speed,
 * with small changes ignored as GPS noise), stop-and-go (recent stops per km), and optionally the
 * city/highway ratio of external reference data. It does NOT know engine load or injection; the
 * result is a heuristic estimate.
 *
 * Not thread safe; the caller serialises calls (as for the speed calculator).
 */
class FuelEngine(
    private val config: FuelModelConfig = FuelModelConfig(),
    private val model: SpeedConsumptionModel = SpeedConsumptionModel(config),
) {
    private val speedSmoother = SpeedSmoother(config)
    private val accelSmoother = SpeedSmoother(config.copy(smoothingSeconds = config.accelSmoothingSeconds))

    private var lastAccelSpeedKmh: Double? = null
    private var lastAccelNanos = 0L
    private var avgKmh: Double? = null
    private var avgNanos = 0L
    private var firstNanos = 0L
    private var travelledMeters = 0.0
    private var armedForStop = false
    private val stopsAt = ArrayDeque<Double>()
    private var smoothedFactor: Double? = null
    private var factorNanos = 0L

    /** Smoothed GPS speed in km/h; null without a usable speed. */
    var speedKmh: Double? = null
        private set

    /** Acceleration in m/s squared, 0 when within the noise band. */
    var accelMps2 = 0.0
        private set

    var stopsPerKm = 0.0
        private set

    var context = DrivingContext.UNKNOWN
        private set

    /** Smoothed factor for the current moment, or null while no speed is known. */
    var factor: Double? = null
        private set

    /**
     * Feeds one accepted fix. [deltaMeters] is the distance the calculator added for it (0 when
     * stationary or not counted). [urbanScale] comes from [SpeedConsumptionModel.urbanScale].
     * Returns the factor to apply to [deltaMeters] (1.0 when no speed is known).
     */
    fun onSample(speedMps: Double?, nanos: Long, deltaMeters: Double, urbanScale: Double = 1.0): Double {
        val kmh = speedSmoother.update(speedMps, nanos)
        val accelKmh = accelSmoother.update(speedMps, nanos)
        speedKmh = kmh
        if (kmh == null || accelKmh == null) {
            accelMps2 = 0.0
            factor = null
            lastAccelSpeedKmh = null
            return NEUTRAL
        }
        if (firstNanos == 0L) firstNanos = nanos
        if (deltaMeters > 0.0 && deltaMeters.isFinite()) {
            travelledMeters += deltaMeters
            trimStops()
        }
        updateAcceleration(accelKmh, nanos)
        updateContext(kmh, nanos)
        updateStops(kmh)

        var adjust = if (accelMps2 > 0.0) {
            config.accelPenaltyPerMps2 * accelMps2 * (kmh / 30.0).coerceIn(0.5, 2.0)
        } else {
            config.decelCreditPerMps2 * accelMps2 // accelMps2 is negative: a credit
        }
        adjust = adjust.coerceIn(config.accelAdjustMin, config.accelAdjustMax)
        val stopGo = if (context == DrivingContext.URBAN) {
            min(config.stopGoMax, config.stopGoPerStopPerKm * stopsPerKm)
        } else {
            0.0
        }
        val raw = (model.factor(kmh, urbanScale) * (1.0 + adjust) * (1.0 + stopGo))
            .coerceIn(config.totalMinFactor, config.totalMaxFactor)

        val previous = smoothedFactor
        val smoothed = if (previous == null || nanos <= factorNanos) {
            previous ?: raw
        } else {
            val alpha = 1.0 - exp(-((nanos - factorNanos) / 1e9) / config.factorSmoothingSeconds)
            previous + alpha * (raw - previous)
        }
        if (previous == null || nanos > factorNanos) factorNanos = nanos
        smoothedFactor = smoothed
        factor = smoothed
        return smoothed
    }

    private fun updateAcceleration(accelKmh: Double, nanos: Long) {
        val previous = lastAccelSpeedKmh
        val seconds = (nanos - lastAccelNanos) / 1e9
        if (previous != null && seconds in 0.5..5.0) {
            val a = (accelKmh - previous) / 3.6 / seconds
            accelMps2 = if (abs(a) < config.accelNoiseMps2) {
                0.0
            } else {
                a.coerceIn(-config.accelClampMps2, config.accelClampMps2)
            }
        } else if (previous == null || seconds > 5.0) {
            accelMps2 = 0.0
        }
        if (previous == null || seconds >= 0.5) {
            lastAccelSpeedKmh = accelKmh
            lastAccelNanos = nanos
        }
    }

    private fun updateContext(kmh: Double, nanos: Long) {
        val average = avgKmh
        if (average == null || nanos <= avgNanos) {
            if (average == null) avgKmh = kmh
        } else {
            val alpha = 1.0 - exp(-((nanos - avgNanos) / 1e9) / config.contextSeconds)
            avgKmh = average + alpha * (kmh - average)
        }
        if (average == null || nanos > avgNanos) avgNanos = nanos
        val enoughData = (nanos - firstNanos) / 1e9 >= MIN_CONTEXT_SECONDS
        val a = avgKmh ?: kmh
        context = when {
            !enoughData -> DrivingContext.UNKNOWN
            stopsPerKm >= config.urbanStopsPerKm || a < config.urbanBelowKmh -> DrivingContext.URBAN
            a >= config.motorwayFromKmh -> DrivingContext.MOTORWAY
            else -> DrivingContext.EXTRA_URBAN
        }
    }

    private fun updateStops(kmh: Double) {
        if (kmh > STOP_ARM_KMH) armedForStop = true
        if (armedForStop && kmh < STOP_KMH) {
            stopsAt.addLast(travelledMeters)
            armedForStop = false
        }
        trimStops()
        val windowKm = max(MIN_WINDOW_KM, min(WINDOW_KM, travelledMeters / 1000.0))
        stopsPerKm = stopsAt.size / windowKm
    }

    private fun trimStops() {
        while (stopsAt.isNotEmpty() && travelledMeters - stopsAt.first() > WINDOW_KM * 1000.0) stopsAt.removeFirst()
    }

    fun reset() {
        speedSmoother.reset()
        accelSmoother.reset()
        lastAccelSpeedKmh = null
        lastAccelNanos = 0L
        avgKmh = null
        avgNanos = 0L
        firstNanos = 0L
        travelledMeters = 0.0
        armedForStop = false
        stopsAt.clear()
        smoothedFactor = null
        factorNanos = 0L
        speedKmh = null
        accelMps2 = 0.0
        stopsPerKm = 0.0
        context = DrivingContext.UNKNOWN
        factor = null
    }

    private companion object {
        const val NEUTRAL = 1.0
        const val STOP_ARM_KMH = 10.0
        const val STOP_KMH = 3.0
        const val WINDOW_KM = 2.0
        const val MIN_WINDOW_KM = 0.5
        const val MIN_CONTEXT_SECONDS = 30.0
    }
}
