package com.avgspeed.companion.domain

/**
 * Consumption figures for one vehicle from an external database, converted to L/100 km.
 * [city] and [highway] may be missing. This is reference data (for example a test-cycle figure
 * for one market), never a measurement of the user's own car.
 */
data class ReferenceData(
    /** Which provider supplied it, for example "fueleconomy.gov". */
    val provider: String,
    /** The provider's own id of the chosen variant. */
    val vehicleId: String,
    /** Human readable variant description from the provider. */
    val label: String,
    val year: Int?,
    val make: String,
    val model: String,
    val combinedLPer100Km: Double?,
    val cityLPer100Km: Double?,
    val highwayLPer100Km: Double?,
    val fuelType: String,
    val transmission: String,
    val fetchedAtMillis: Long,
) {
    /** City over highway consumption, when both are known. */
    val cityHighwayRatio: Double?
        get() = if (cityLPer100Km != null && highwayLPer100Km != null && highwayLPer100Km > 0.0) {
            cityLPer100Km / highwayLPer100Km
        } else {
            null
        }
}

/** How old cached reference data is. */
enum class ReferenceFreshness { FRESH, STALE, EXPIRED }

object ReferencePolicy {
    const val FRESH_DAYS = 90L
    const val EXPIRED_DAYS = 365L
    private const val DAY_MILLIS = 86_400_000L

    /**
     * FRESH for 90 days; STALE up to a year (still used, and a refresh is suggested when online);
     * EXPIRED after that (kept for display, no longer used for estimates). A clock set before the
     * fetch time counts as fresh rather than as an error.
     */
    fun freshness(fetchedAtMillis: Long, nowMillis: Long): ReferenceFreshness {
        val days = (nowMillis - fetchedAtMillis) / DAY_MILLIS
        return when {
            days <= FRESH_DAYS -> ReferenceFreshness.FRESH
            days <= EXPIRED_DAYS -> ReferenceFreshness.STALE
            else -> ReferenceFreshness.EXPIRED
        }
    }

    fun isUsable(data: ReferenceData?, nowMillis: Long) =
        data != null && freshness(data.fetchedAtMillis, nowMillis) != ReferenceFreshness.EXPIRED
}

/** Where the baseline that all fuel figures start from came from. */
enum class BaselineSource { USER, REFERENCE, CALIBRATED_USER, CALIBRATED_REFERENCE }

data class Baseline(
    val lPer100Km: Double,
    val source: BaselineSource,
    val confidence: Confidence,
    val calibration: CalibrationResult? = null,
)

object BaselineResolver {
    /**
     * Priority: the user's own value, then external reference data. A value the user entered is
     * never replaced by reference data. Calibration entries (when enabled and usable) then adjust
     * whichever of the two was chosen. Returns null when there is nothing to start from.
     */
    fun resolve(
        userLPer100Km: Double?,
        reference: ReferenceData?,
        entries: List<CalibrationEntry>,
        useCalibration: Boolean,
        nowMillis: Long,
        config: CalibrationConfig = CalibrationConfig(),
    ): Baseline? {
        val usableReference = reference?.takeIf { ReferencePolicy.isUsable(it, nowMillis) }
        val referenceValue = usableReference?.combinedLPer100Km?.takeIf { it.isFinite() && it > 0.0 }
        val fromUser = userLPer100Km != null && userLPer100Km.isFinite() && userLPer100Km > 0.0
        val start = when {
            fromUser -> userLPer100Km!!
            referenceValue != null -> referenceValue
            else -> return null
        }
        val baseSource = if (fromUser) BaselineSource.USER else BaselineSource.REFERENCE
        val baseConfidence = if (fromUser) Confidence.MEDIUM else Confidence.LOW
        val calibrated = if (useCalibration) Calibration.calibrate(start, entries, config) else null
        if (calibrated == null) return Baseline(start, baseSource, baseConfidence)
        return Baseline(
            lPer100Km = calibrated.baseline,
            source = if (fromUser) BaselineSource.CALIBRATED_USER else BaselineSource.CALIBRATED_REFERENCE,
            confidence = if (calibrated.confidence == Confidence.MEDIUM) Confidence.MEDIUM else baseConfidence,
            calibration = calibrated,
        )
    }
}

/** US MPG (as the EPA publishes) to L/100 km. */
object Units {
    private const val US_MPG_TO_L100 = 235.2145833

    fun mpgToLPer100Km(mpg: Double): Double? =
        if (mpg.isFinite() && mpg > 0.0) US_MPG_TO_L100 / mpg else null
}
