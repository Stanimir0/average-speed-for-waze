package com.avgspeed.companion.domain

import kotlin.math.exp

/*
 * Fuel estimation (M Edition). Pure Kotlin.
 *
 * Everything here is an ESTIMATE derived from GPS distance and speed and from one number the user
 * types in (their average consumption). Nothing is measured from the engine.
 */

enum class FuelInputError { EMPTY, NOT_A_NUMBER, NOT_POSITIVE, TOO_LARGE, TOO_LONG, INVALID_TEXT, OUT_OF_RANGE }

/** The outcome of checking one text field. */
sealed interface FuelInput<out T> {
    data class Valid<T>(val value: T) : FuelInput<T>
    data class Invalid(val error: FuelInputError) : FuelInput<Nothing>
}

object FuelValidation {
    /** Above this a typing mistake is far more likely than a real car. */
    const val MAX_CONSUMPTION_L_PER_100KM = 100.0
    const val MAX_PRICE_PER_LITER = 1000.0
    const val MAX_NAME_LENGTH = 40

    private val POSITIVE_NUMBER = Regex("""^(\d+([.,]\d*)?|[.,]\d+)$""")
    private val NEGATIVE_NUMBER = Regex("""^-\s*(\d+([.,]\d*)?|[.,]\d+)$""")

    /** Accepts "8.5" and "8,5"; rejects negative, zero, text, exponents and absurd values. */
    private fun parsePositive(text: String, max: Double): FuelInput<Double> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FuelInput.Invalid(FuelInputError.EMPTY)
        if (NEGATIVE_NUMBER.matches(trimmed)) return FuelInput.Invalid(FuelInputError.NOT_POSITIVE)
        if (!POSITIVE_NUMBER.matches(trimmed)) return FuelInput.Invalid(FuelInputError.NOT_A_NUMBER)
        val value = trimmed.replace(',', '.').toDoubleOrNull()
        return when {
            value == null || !value.isFinite() -> FuelInput.Invalid(FuelInputError.NOT_A_NUMBER)
            value <= 0.0 -> FuelInput.Invalid(FuelInputError.NOT_POSITIVE)
            value > max -> FuelInput.Invalid(FuelInputError.TOO_LARGE)
            else -> FuelInput.Valid(value)
        }
    }

    fun parseConsumption(text: String) = parsePositive(text, MAX_CONSUMPTION_L_PER_100KM)

    /** Any positive number up to [max]; used for refuelling entries. */
    fun parseNumber(text: String, max: Double) = parsePositive(text, max)

    /** The price is optional: blank means "no price", which is valid. */
    fun parsePrice(text: String): FuelInput<Double?> {
        if (text.isBlank()) return FuelInput.Valid(null)
        return when (val parsed = parsePositive(text, MAX_PRICE_PER_LITER)) {
            is FuelInput.Valid -> FuelInput.Valid(parsed.value)
            is FuelInput.Invalid -> parsed
        }
    }

    /** Make and model are free text, trimmed and with repeated spaces collapsed. */
    fun cleanName(text: String): FuelInput<String> {
        val cleaned = text.trim().replace(Regex("\\s+"), " ")
        return when {
            cleaned.any { it.isISOControl() } -> FuelInput.Invalid(FuelInputError.INVALID_TEXT)
            cleaned.length > MAX_NAME_LENGTH -> FuelInput.Invalid(FuelInputError.TOO_LONG)
            else -> FuelInput.Valid(cleaned)
        }
    }
}

/** The formulas that need no assumptions. */
object FuelEstimator {
    /** Fuel used = distance x average consumption / 100. */
    fun fuelUsedLiters(distanceMeters: Double, litersPer100Km: Double): Double {
        if (!distanceMeters.isFinite() || distanceMeters <= 0.0) return 0.0
        return distanceMeters / 1000.0 * litersPer100Km / 100.0
    }

    /** Estimated cost = fuel used x price per litre. */
    fun cost(liters: Double, pricePerLiter: Double): Double = liters * pricePerLiter

    /**
     * Average consumption implied by an estimated fuel total and the distance it came from. It
     * equals the configured value by construction, which keeps every displayed number consistent.
     */
    fun impliedAverage(liters: Double, distanceMeters: Double): Double? =
        if (distanceMeters > 0.0) liters / (distanceMeters / 1000.0) * 100.0 else null
}

/**
 * Tunable values of the speed heuristic.
 *
 * [factors] are generic, NOT vehicle specific: consumption at a speed relative to the user's own
 * average. The shape is the familiar one for petrol and diesel cars: poor at crawling speeds
 * (engine losses, stop-and-go), best at moderate steady speeds, rising with the square of speed
 * as air drag takes over. A factor of 1.0 at 60 km/h means "that speed is typical of the average
 * you entered".
 */
data class FuelModelConfig(
    /** Speed in km/h to factor, ascending; linearly interpolated, held flat outside the range. */
    val factors: List<Pair<Double, Double>> = listOf(
        5.0 to 1.9,
        10.0 to 1.7,
        20.0 to 1.35,
        30.0 to 1.15,
        40.0 to 1.05,
        60.0 to 1.0,
        80.0 to 0.97,
        100.0 to 1.08,
        120.0 to 1.3,
        140.0 to 1.65,
        160.0 to 2.1,
    ),
    /** Below this no consumption is shown: standing still or crawling is not estimated. */
    val minSpeedKmh: Double = 5.0,
    /** GPS speeds above this are treated as errors and clamped. */
    val maxSpeedKmh: Double = 220.0,
    val minFactor: Double = 0.8,
    val maxFactor: Double = 2.2,
    /** Time constant of the smoothing; larger is calmer. */
    val smoothingSeconds: Double = 4.0,
    /** Shorter smoothing used only to estimate acceleration. */
    val accelSmoothingSeconds: Double = 2.0,
    /** Changes of speed below this (m/s squared) are treated as GPS noise, not acceleration. */
    val accelNoiseMps2: Double = 0.3,
    val accelClampMps2: Double = 3.0,
    /** Extra consumption per m/s squared of acceleration at 30 km/h (scaled with speed, 0.5x to 2x). */
    val accelPenaltyPerMps2: Double = 0.10,
    /** Consumption saved per m/s squared of braking (engine braking, fuel cut). */
    val decelCreditPerMps2: Double = 0.04,
    val accelAdjustMin: Double = -0.15,
    val accelAdjustMax: Double = 0.60,
    /** Stop-and-go: extra consumption per stop per km in urban driving, capped. */
    val stopGoPerStopPerKm: Double = 0.04,
    val stopGoMax: Double = 0.15,
    /** Overall limits of the final factor. */
    val totalMinFactor: Double = 0.6,
    val totalMaxFactor: Double = 3.0,
    /** Smoothing of the final factor, so the shown number never jumps. */
    val factorSmoothingSeconds: Double = 3.0,
    /** Time constant of the running average speed that classifies urban, extra-urban or motorway. */
    val contextSeconds: Double = 60.0,
    val urbanBelowKmh: Double = 40.0,
    val motorwayFromKmh: Double = 90.0,
    val urbanStopsPerKm: Double = 1.5,
    /** The generic city / highway consumption ratio the curve above corresponds to. */
    val genericCityHighwayRatio: Double = 1.25,
)

class SpeedConsumptionModel(private val config: FuelModelConfig = FuelModelConfig()) {
    init {
        require(config.factors.size >= 2) { "at least two points" }
        require(config.factors.zipWithNext().all { (a, b) -> a.first < b.first }) { "speeds must ascend" }
    }

    /**
     * Scale of the below-60 km/h part of the curve for a vehicle whose reference data says its city
     * consumption is [cityHighwayRatio] times its highway consumption. 1.0 for the generic curve;
     * limited to 0.5 to 2.0 so imperfect reference data cannot distort the curve.
     */
    fun urbanScale(cityHighwayRatio: Double?): Double {
        if (cityHighwayRatio == null || !cityHighwayRatio.isFinite() || cityHighwayRatio <= 0.0) return 1.0
        val generic = config.genericCityHighwayRatio
        return ((cityHighwayRatio - 1.0) / (generic - 1.0)).coerceIn(0.5, 2.0)
    }

    fun factor(speedKmh: Double, urbanScale: Double = 1.0): Double {
        val table = config.factors
        val speed = speedKmh.coerceIn(0.0, config.maxSpeedKmh)
        val raw = when {
            speed <= table.first().first -> table.first().second
            speed >= table.last().first -> table.last().second
            else -> {
                val i = table.indexOfLast { it.first <= speed }
                val (x0, y0) = table[i]
                val (x1, y1) = table[i + 1]
                y0 + (y1 - y0) * (speed - x0) / (x1 - x0)
            }
        }
        val scaled = if (speed < REFERENCE_SPEED_KMH) 1.0 + (raw - 1.0) * urbanScale else raw
        return scaled.coerceIn(config.minFactor, config.maxFactor)
    }

    /** Estimated current consumption, or null when the car is (nearly) standing still. */
    fun litersPer100Km(baseline: Double, speedKmh: Double?, urbanScale: Double = 1.0): Double? {
        if (speedKmh == null || !speedKmh.isFinite() || speedKmh < config.minSpeedKmh) return null
        return baseline * factor(speedKmh, urbanScale)
    }

    private companion object {
        const val REFERENCE_SPEED_KMH = 60.0
    }
}

/**
 * Calms GPS speed: clamps absurd values and averages over [FuelModelConfig.smoothingSeconds]
 * with an exponential filter that accounts for the real time between fixes.
 */
class SpeedSmoother(private val config: FuelModelConfig = FuelModelConfig()) {
    var valueKmh: Double? = null
        private set
    private var lastNanos = 0L

    fun update(speedMps: Double?, nanos: Long): Double? {
        if (speedMps == null || !speedMps.isFinite() || speedMps < 0.0) {
            reset()
            return null
        }
        val kmh = (speedMps * 3.6).coerceAtMost(config.maxSpeedKmh)
        val current = valueKmh
        if (current == null) {
            valueKmh = kmh
            lastNanos = nanos
        } else if (nanos > lastNanos) {
            val seconds = (nanos - lastNanos) / 1e9
            val alpha = 1.0 - exp(-seconds / config.smoothingSeconds)
            valueKmh = current + alpha * (kmh - current)
            lastNanos = nanos
        }
        return valueKmh
    }

    fun reset() {
        valueKmh = null
        lastNanos = 0L
    }
}
