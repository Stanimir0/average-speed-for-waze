package com.avgspeed.companion.domain

/**
 * Distance travelled during one accepted moving interval. Kept behind an interface so the
 * method can be improved without changing stored units or UI.
 */
fun interface DistanceEstimator {
    fun distanceMeters(
        previous: LocationSample,
        current: LocationSample,
        previousTrustedSpeed: Double?,
        currentTrustedSpeed: Double?,
        deltaSeconds: Double,
    ): Double
}

/**
 * Trapezoidal integration of trustworthy native speeds; straight-line displacement between the
 * two accepted fixes when either speed is unavailable. Never both for one interval.
 */
class TrapezoidDistanceEstimator : DistanceEstimator {
    override fun distanceMeters(
        previous: LocationSample,
        current: LocationSample,
        previousTrustedSpeed: Double?,
        currentTrustedSpeed: Double?,
        deltaSeconds: Double,
    ): Double {
        if (previousTrustedSpeed != null && currentTrustedSpeed != null) {
            return (previousTrustedSpeed + currentTrustedSpeed) / 2.0 * deltaSeconds
        }
        return Geo.distanceMeters(
            previous.latitude, previous.longitude, current.latitude, current.longitude,
        )
    }
}
