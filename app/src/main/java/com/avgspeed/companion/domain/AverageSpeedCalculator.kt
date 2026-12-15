package com.avgspeed.companion.domain

import kotlin.math.max
import kotlin.math.sqrt

/** What happened to a sample; mainly for tests and diagnostics. */
enum class SampleResult {
    BASELINE,
    INTEGRATED,
    /** Cached, duplicate or out-of-order: ignored, the current baseline is kept. */
    IGNORED,
    /** Unusable fix or gap: the baseline was invalidated and nothing is bridged. */
    REJECTED,
}

/**
 * Deterministic measurement state machine (TRD 4). Pure Kotlin, not thread safe: the caller
 * serialises every call. All times are monotonic nanoseconds since boot.
 */
class AverageSpeedCalculator(
    private val config: EngineConfig = EngineConfig(),
    private val estimator: DistanceEstimator = TrapezoidDistanceEstimator(),
) {
    var totals: Totals = Totals()
        private set

    private var baseline: LocationSample? = null
    private var baselineTrustedSpeed: Double? = null
    private var moving = false
    private var aboveCount = 0
    private var belowCount = 0

    /** True once movement has been confirmed in this Start/Reset session. */
    var sessionTimerStarted = false
        private set

    /** Samples taken at or before this instant predate the session and are never used. */
    private var notBeforeNanos = Long.MIN_VALUE
    private var hadFix = false

    val state: TrackingState
        get() = when {
            baseline == null -> if (hadFix) TrackingState.GPS_UNAVAILABLE else TrackingState.WAITING_FOR_FIX
            !sessionTimerStarted -> TrackingState.WAITING_FOR_MOVEMENT
            else -> TrackingState.TRACKING
        }

    val isMoving: Boolean get() = moving

    /**
     * The latest speed of the accepted fixes in m/s, from the GPS speed when trustworthy and from
     * displacement otherwise; null without a live baseline or when neither is reliable.
     */
    var currentSpeedMps: Double? = null
        private set

    fun restore(saved: Totals) {
        totals = saved.sanitized()
    }

    /** Begins a new Start session; accumulated totals are kept. */
    fun startSession(nowNanos: Long) {
        clearBaseline()
        sessionTimerStarted = false
        hadFix = false
        notBeforeNanos = nowNanos
    }

    /** Ends the session; nothing elapsed while stopped can ever be counted. */
    fun stopSession() {
        clearBaseline()
        sessionTimerStarted = false
        hadFix = false
    }

    /** Clears totals and the pending baseline; no segment that began earlier is integrated. */
    fun reset(nowNanos: Long) {
        totals = Totals()
        clearBaseline()
        sessionTimerStarted = false
        hadFix = false
        notBeforeNanos = nowNanos
    }

    /** Adds distance x consumption-factor for fuel estimation; has no effect on speed or distance. */
    fun addFuelFactorMeters(meters: Double) {
        if (!meters.isFinite() || meters <= 0.0) return
        totals = totals.copy(fuelFactorMeters = totals.fuelFactorMeters + meters)
    }

    fun markCoverageGap() {
        totals = totals.copy(hasCoverageGap = true)
    }

    /** GPS disabled, permission lost, etc. */
    fun signalLost() {
        if (baseline == null) return
        clearBaseline()
        if (sessionTimerStarted) markCoverageGap()
    }

    /** Watchdog: returns true if the baseline was just declared stale. */
    fun checkStale(nowNanos: Long): Boolean {
        val last = baseline ?: return false
        if (nowNanos - last.elapsedNanos <= config.maxIntervalMillis * NANOS_PER_MILLI) return false
        signalLost()
        return true
    }

    fun onSample(sample: LocationSample, nowNanos: Long): SampleResult {
        if (sample.elapsedNanos <= notBeforeNanos) return SampleResult.IGNORED
        if (nowNanos - sample.elapsedNanos > config.maxSampleAgeMillis * NANOS_PER_MILLI) {
            return SampleResult.IGNORED
        }
        val previous = baseline
        if (previous != null && sample.elapsedNanos <= previous.elapsedNanos) return SampleResult.IGNORED
        if (!isUsable(sample)) {
            signalLost()
            return SampleResult.REJECTED
        }

        if (previous == null) {
            establishBaseline(sample, previous = null)
            return SampleResult.BASELINE
        }

        val deltaNanos = sample.elapsedNanos - previous.elapsedNanos
        if (deltaNanos > config.maxIntervalMillis * NANOS_PER_MILLI) {
            // The old fix is too far in the past: this one only starts over.
            signalLost()
            establishBaseline(sample, previous = null)
            return SampleResult.BASELINE
        }

        val deltaSeconds = deltaNanos / 1e9
        if (isImplausibleJump(previous, sample, deltaSeconds)) {
            signalLost()
            return SampleResult.REJECTED
        }

        val previousSpeed = baselineTrustedSpeed
        val currentSpeed = trustedNativeSpeed(sample)
        val motionSpeed = currentSpeed ?: derivedSpeed(previous, sample, deltaSeconds)
        updateMotion(motionSpeed)
        currentSpeedMps = motionSpeed
        val timerWasRunning = sessionTimerStarted
        if (moving) sessionTimerStarted = true

        // Sub-millisecond precision is irrelevant; rounding avoids systematic truncation.
        val deltaMillis = (deltaNanos + NANOS_PER_MILLI / 2) / NANOS_PER_MILLI
        if (timerWasRunning || sessionTimerStarted) {
            var distance = totals.distanceMeters
            var movingMillis = totals.movingMillis
            if (moving) {
                val segment = estimator.distanceMeters(previous, sample, previousSpeed, currentSpeed, deltaSeconds)
                if (segment.isFinite() && segment >= 0.0) {
                    distance += segment
                    movingMillis += deltaMillis
                }
            }
            totals = totals.copy(
                distanceMeters = distance,
                totalEligibleMillis = totals.totalEligibleMillis + deltaMillis,
                movingMillis = movingMillis,
            )
        }
        baseline = sample
        baselineTrustedSpeed = currentSpeed
        return SampleResult.INTEGRATED
    }

    private fun establishBaseline(sample: LocationSample, previous: LocationSample?) {
        baseline = sample
        baselineTrustedSpeed = trustedNativeSpeed(sample)
        currentSpeedMps = baselineTrustedSpeed
        hadFix = true
        // A first sample can count towards hysteresis but can never add time or distance.
        if (previous == null) updateMotion(baselineTrustedSpeed)
    }

    private fun clearBaseline() {
        baseline = null
        baselineTrustedSpeed = null
        currentSpeedMps = null
        moving = false
        aboveCount = 0
        belowCount = 0
    }

    private fun updateMotion(speed: Double?) {
        when {
            // Unknown is neither movement nor a stop: it only breaks "consecutive".
            speed == null -> { aboveCount = 0; belowCount = 0 }
            speed >= config.enterMovingMps -> {
                belowCount = 0
                aboveCount++
                if (aboveCount >= config.confirmationSamples) moving = true
            }
            speed <= config.exitMovingMps -> {
                aboveCount = 0
                belowCount++
                if (belowCount >= config.confirmationSamples) moving = false
            }
            else -> { aboveCount = 0; belowCount = 0 }
        }
    }

    private fun trustedNativeSpeed(sample: LocationSample): Double? {
        val speed = sample.speedMps?.toDouble() ?: return null
        if (!speed.isFinite() || speed < 0.0 || speed > config.maxSpeedMps) return null
        val uncertainty = sample.speedAccuracyMps?.toDouble() ?: return speed
        if (!uncertainty.isFinite() || uncertainty > max(2.0, speed * 0.5)) return null
        return speed
    }

    /** Speed from displacement, only when it is distinguishable from position noise. */
    private fun derivedSpeed(a: LocationSample, b: LocationSample, seconds: Double): Double? {
        val distance = Geo.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        val speed = distance / seconds
        val accA = a.accuracyMeters!!.toDouble()
        val accB = b.accuracyMeters!!.toDouble()
        val noise = sqrt(accA * accA + accB * accB)
        return when {
            distance > noise -> speed
            speed <= config.exitMovingMps -> speed
            else -> null
        }
    }

    private fun isImplausibleJump(a: LocationSample, b: LocationSample, seconds: Double): Boolean {
        val distance = Geo.distanceMeters(a.latitude, a.longitude, b.latitude, b.longitude)
        val slack = a.accuracyMeters!!.toDouble() + b.accuracyMeters!!.toDouble()
        return distance - slack > config.maxSpeedMps * seconds
    }

    private fun isUsable(s: LocationSample): Boolean {
        val accuracy = s.accuracyMeters ?: return false
        if (!accuracy.isFinite() || accuracy < 0f || accuracy > config.maxAccuracyMeters) return false
        if (!s.latitude.isFinite() || !s.longitude.isFinite()) return false
        if (s.latitude !in -90.0..90.0 || s.longitude !in -180.0..180.0) return false
        val speed = s.speedMps
        if (speed != null && (!speed.isFinite() || speed < 0f || speed > config.maxSpeedMps)) return false
        return true
    }

    private fun Totals.sanitized() = copy(
        distanceMeters = if (distanceMeters.isFinite()) max(0.0, distanceMeters) else 0.0,
        totalEligibleMillis = max(0L, totalEligibleMillis),
        movingMillis = max(0L, movingMillis),
        fuelFactorMeters = if (fuelFactorMeters.isFinite()) max(0.0, fuelFactorMeters) else 0.0,
    )

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
