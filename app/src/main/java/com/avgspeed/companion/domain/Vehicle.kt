package com.avgspeed.companion.domain

/** Fuel type of the user's vehicle. [ELECTRIC] has no litres, so no fuel figures are shown for it. */
enum class FuelType { UNSET, PETROL, DIESEL, LPG, HYBRID, ELECTRIC }

enum class Transmission { UNSET, MANUAL, AUTOMATIC }

object VehicleValidation {
    const val MIN_YEAR = 1900
    const val MAX_ENGINE_LENGTH = 60

    /** Production year is optional (blank is fine); otherwise 1900 up to next year. */
    fun parseYear(text: String, currentYear: Int): FuelInput<Int?> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FuelInput.Valid(null)
        if (!trimmed.all { it in '0'..'9' } || trimmed.length > 4) return FuelInput.Invalid(FuelInputError.NOT_A_NUMBER)
        val year = trimmed.toInt()
        return if (year in MIN_YEAR..currentYear + 1) FuelInput.Valid(year) else FuelInput.Invalid(FuelInputError.OUT_OF_RANGE)
    }

    /** Engine or variant description: free text, trimmed and collapsed, optional. */
    fun cleanEngine(text: String): FuelInput<String> {
        val cleaned = text.trim().replace(Regex("\\s+"), " ")
        return when {
            cleaned.any { it.isISOControl() } -> FuelInput.Invalid(FuelInputError.INVALID_TEXT)
            cleaned.length > MAX_ENGINE_LENGTH -> FuelInput.Invalid(FuelInputError.TOO_LONG)
            else -> FuelInput.Valid(cleaned)
        }
    }

    /** Fuel figures in litres make no sense for an electric car. */
    fun fuelFiguresApply(fuelType: FuelType) = fuelType != FuelType.ELECTRIC
}
