package com.avgspeed.companion.domain

import kotlin.math.max
import kotlin.math.min

/**
 * One refuelling entry, full-tank to full-tank: the distance driven since the previous full tank
 * and the litres needed to fill up again. The actual consumption is litres / distance x 100.
 */
data class CalibrationEntry(
    val id: Long,
    val dateMillis: Long,
    val distanceKm: Double,
    val liters: Double,
    /** What the app's baseline was when the entry was added; for the history only. */
    val baselineAtEntry: Double? = null,
) {
    val actualLPer100Km: Double get() = liters / distanceKm * 100.0
}

enum class EntryProblem { DISTANCE_TOO_SHORT, DISTANCE_TOO_LONG, LITERS_TOO_MANY, NOT_A_NUMBER, NOT_POSITIVE, IMPLAUSIBLE }

data class CalibrationConfig(
    /** Shorter trips are too imprecise (a few litres of tank-filling error matters). */
    val minDistanceKm: Double = 100.0,
    val maxDistanceKm: Double = 3000.0,
    val maxLiters: Double = 300.0,
    /** Plausible actual consumption; outside is almost certainly a typing mistake. */
    val minActual: Double = 1.0,
    val maxActual: Double = 60.0,
    /** How much the baseline you entered counts, in km of driving. */
    val priorWeightKm: Double = 1000.0,
    /** One entry never counts for more than this many km, however long the trip. */
    val entryWeightCapKm: Double = 600.0,
    /** With fewer than [minEntriesForWide] entries the baseline may move at most this far (fraction). */
    val singleEntryMaxShift: Double = 0.15,
    val wideMaxShift: Double = 0.40,
    val minEntriesForWide: Int = 2,
    /** Entries needed for MEDIUM confidence, and the distance they must cover. */
    val mediumEntries: Int = 2,
    val mediumTotalKm: Double = 1000.0,
)

data class CalibrationResult(
    /** The baseline to use. */
    val baseline: Double,
    /** Baseline before calibration (the entered or reference value). */
    val original: Double,
    val entriesUsed: Int,
    val totalKm: Double,
    /** True when the shift limit reduced the change. */
    val limited: Boolean,
    val confidence: Confidence,
)

enum class Confidence { LOW, MEDIUM }

object Calibration {
    /** Checks what the user typed for a new or edited entry. */
    fun validate(
        distanceKm: Double?,
        liters: Double?,
        config: CalibrationConfig = CalibrationConfig(),
    ): EntryProblem? {
        if (distanceKm == null || liters == null || !distanceKm.isFinite() || !liters.isFinite()) return EntryProblem.NOT_A_NUMBER
        if (distanceKm <= 0.0 || liters <= 0.0) return EntryProblem.NOT_POSITIVE
        if (distanceKm < config.minDistanceKm) return EntryProblem.DISTANCE_TOO_SHORT
        if (distanceKm > config.maxDistanceKm) return EntryProblem.DISTANCE_TOO_LONG
        if (liters > config.maxLiters) return EntryProblem.LITERS_TOO_MANY
        val actual = liters / distanceKm * 100.0
        if (actual < config.minActual || actual > config.maxActual) return EntryProblem.IMPLAUSIBLE
        return null
    }

    /** Whether a stored entry takes part in the calculation. */
    fun isUsable(entry: CalibrationEntry, config: CalibrationConfig = CalibrationConfig()) =
        validate(entry.distanceKm, entry.liters, config) == null

    /**
     * The calibrated baseline: a distance-weighted average of the baseline you started with
     * (weight [CalibrationConfig.priorWeightKm]) and every usable entry (weight capped at
     * [CalibrationConfig.entryWeightCapKm] each). The result may move only a limited fraction
     * away from the starting value, less so with a single entry. Returns null when nothing is
     * usable, so the caller falls back to the original value.
     */
    fun calibrate(
        original: Double,
        entries: List<CalibrationEntry>,
        config: CalibrationConfig = CalibrationConfig(),
    ): CalibrationResult? {
        if (!original.isFinite() || original <= 0.0) return null
        val usable = entries.filter { isUsable(it, config) }
        if (usable.isEmpty()) return null
        var weighted = original * config.priorWeightKm
        var weights = config.priorWeightKm
        for (entry in usable) {
            val w = min(entry.distanceKm, config.entryWeightCapKm)
            weighted += entry.actualLPer100Km * w
            weights += w
        }
        val raw = weighted / weights
        val maxShift = if (usable.size < config.minEntriesForWide) config.singleEntryMaxShift else config.wideMaxShift
        val low = original * (1.0 - maxShift)
        val high = original * (1.0 + maxShift)
        val limited = raw < low || raw > high
        val totalKm = usable.sumOf { it.distanceKm }
        val confidence = if (usable.size >= config.mediumEntries && totalKm >= config.mediumTotalKm) {
            Confidence.MEDIUM
        } else {
            Confidence.LOW
        }
        return CalibrationResult(
            baseline = max(low, min(high, raw)),
            original = original,
            entriesUsed = usable.size,
            totalKm = totalKm,
            limited = limited,
            confidence = confidence,
        )
    }

    /** Next free id for a new entry. */
    fun nextId(entries: List<CalibrationEntry>): Long = (entries.maxOfOrNull { it.id } ?: 0L) + 1L
}
