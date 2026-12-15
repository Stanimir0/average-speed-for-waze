package com.avgspeed.companion.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.NormalizedPosition
import com.avgspeed.companion.domain.FuelType
import com.avgspeed.companion.domain.Transmission
import com.avgspeed.companion.domain.Totals
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first

/** Preferences DataStore holding one atomically replaced record (schema version 1). */
class DataStoreStatsRepository(private val store: DataStore<Preferences>) : StatsRepository {

    override suspend fun load(): StoredRecord {
        val p = store.data.first()
        return StoredRecord(
            measurement = MeasurementSnapshot(
                totals = Totals(
                    distanceMeters = p[DISTANCE] ?: 0.0,
                    totalEligibleMillis = p[TOTAL_MILLIS] ?: 0L,
                    movingMillis = p[MOVING_MILLIS] ?: 0L,
                    hasCoverageGap = p[COVERAGE_GAP] ?: false,
                    fuelFactorMeters = p[FUEL_FACTOR_M] ?: 0.0,
                ),
                sessionActive = p[SESSION_ACTIVE] ?: false,
                interrupted = p[INTERRUPTED] ?: false,
                checkpointWallMillis = p[CHECKPOINT_WALL] ?: 0L,
                revision = p[REVISION] ?: 0L,
            ),
            settings = AppSettings(
                autoShow = p[AUTO_SHOW] ?: true,
                mode = enumOr(p[MODE], AverageMode.TOTAL),
                theme = enumOr(p[THEME], ThemeChoice.SYSTEM),
                size = enumOr(p[SIZE], WidgetSize.MEDIUM),
                opacityPercent = (p[OPACITY] ?: 90).coerceIn(AppSettings.MIN_OPACITY, AppSettings.MAX_OPACITY),
                locked = p[LOCKED] ?: false,
                portraitPosition = position(p[PORTRAIT_X], p[PORTRAIT_Y]),
                landscapePosition = position(p[LANDSCAPE_X], p[LANDSCAPE_Y]),
                portraitBubblePosition = position(p[BUBBLE_PORTRAIT_X], p[BUBBLE_PORTRAIT_Y]),
                landscapeBubblePosition = position(p[BUBBLE_LANDSCAPE_X], p[BUBBLE_LANDSCAPE_Y]),
                onboardingSeen = p[ONBOARDING] ?: false,
                vehicleMake = p[VEHICLE_MAKE] ?: "",
                vehicleModel = p[VEHICLE_MODEL] ?: "",
                consumptionLPer100Km = p[CONSUMPTION]?.takeIf { it.isFinite() && it > 0.0 },
                fuelPricePerLiter = p[FUEL_PRICE]?.takeIf { it.isFinite() && it > 0.0 },
                showFuel = p[SHOW_FUEL] ?: true,
                showFuelSpeed = p[SHOW_FUEL_SPEED] ?: true,
                showFuelNow = p[SHOW_FUEL_NOW] ?: true,
                showFuelAverage = p[SHOW_FUEL_AVERAGE] ?: true,
                showFuelUsed = p[SHOW_FUEL_USED] ?: true,
                vehicleYear = p[VEHICLE_YEAR],
                vehicleEngine = p[VEHICLE_ENGINE] ?: "",
                fuelType = enumOr(p[FUEL_TYPE], FuelType.UNSET),
                transmission = enumOr(p[TRANSMISSION], Transmission.UNSET),
                showFuelCost = p[SHOW_FUEL_COST] ?: true,
                useCalibration = p[USE_CALIBRATION] ?: true,
                calibration = VehicleJson.decodeEntries(p[CALIBRATION_JSON]),
                reference = VehicleJson.decodeReference(p[REFERENCE_JSON]),
            ),
            corrupted = p[CORRUPTED] ?: false,
        )
    }

    override suspend fun saveMeasurement(snapshot: MeasurementSnapshot) {
        store.edit { p ->
            if (p[CORRUPTED] == true) return@edit
            if (snapshot.revision <= (p[REVISION] ?: 0L)) return@edit
            p.write(snapshot)
        }
    }

    override suspend fun resetMeasurement(snapshot: MeasurementSnapshot) {
        store.edit { p ->
            p.remove(CORRUPTED)
            p.write(snapshot)
        }
    }

    override suspend fun saveSettings(settings: AppSettings) {
        store.edit { p ->
            p[SCHEMA] = SCHEMA_VERSION
            p[AUTO_SHOW] = settings.autoShow
            p[MODE] = settings.mode.name
            p[THEME] = settings.theme.name
            p[SIZE] = settings.size.name
            p[OPACITY] = settings.opacityPercent
            p[LOCKED] = settings.locked
            p[ONBOARDING] = settings.onboardingSeen
            p[VEHICLE_MAKE] = settings.vehicleMake
            p[VEHICLE_MODEL] = settings.vehicleModel
            p.writeNullable(CONSUMPTION, settings.consumptionLPer100Km)
            p.writeNullable(FUEL_PRICE, settings.fuelPricePerLiter)
            p[SHOW_FUEL] = settings.showFuel
            p[SHOW_FUEL_SPEED] = settings.showFuelSpeed
            p[SHOW_FUEL_NOW] = settings.showFuelNow
            p[SHOW_FUEL_AVERAGE] = settings.showFuelAverage
            p[SHOW_FUEL_USED] = settings.showFuelUsed
            if (settings.vehicleYear == null) p.remove(VEHICLE_YEAR) else p[VEHICLE_YEAR] = settings.vehicleYear
            p[VEHICLE_ENGINE] = settings.vehicleEngine
            p[FUEL_TYPE] = settings.fuelType.name
            p[TRANSMISSION] = settings.transmission.name
            p[SHOW_FUEL_COST] = settings.showFuelCost
            p[USE_CALIBRATION] = settings.useCalibration
            VehicleJson.encode(settings.calibration).let { if (it == null) p.remove(CALIBRATION_JSON) else p[CALIBRATION_JSON] = it }
            VehicleJson.encode(settings.reference).let { if (it == null) p.remove(REFERENCE_JSON) else p[REFERENCE_JSON] = it }
            p.writePosition(PORTRAIT_X, PORTRAIT_Y, settings.portraitPosition)
            p.writePosition(LANDSCAPE_X, LANDSCAPE_Y, settings.landscapePosition)
            p.writePosition(BUBBLE_PORTRAIT_X, BUBBLE_PORTRAIT_Y, settings.portraitBubblePosition)
            p.writePosition(BUBBLE_LANDSCAPE_X, BUBBLE_LANDSCAPE_Y, settings.landscapeBubblePosition)
        }
    }

    private fun MutablePreferences.write(s: MeasurementSnapshot) {
        this[SCHEMA] = SCHEMA_VERSION
        this[DISTANCE] = s.totals.distanceMeters
        this[TOTAL_MILLIS] = s.totals.totalEligibleMillis
        this[MOVING_MILLIS] = s.totals.movingMillis
        this[COVERAGE_GAP] = s.totals.hasCoverageGap
        this[FUEL_FACTOR_M] = s.totals.fuelFactorMeters
        this[SESSION_ACTIVE] = s.sessionActive
        this[INTERRUPTED] = s.interrupted
        this[CHECKPOINT_WALL] = s.checkpointWallMillis
        this[REVISION] = s.revision
    }

    private fun MutablePreferences.writeNullable(key: Preferences.Key<Double>, value: Double?) {
        if (value == null) remove(key) else this[key] = value
    }

    private fun MutablePreferences.writePosition(
        x: Preferences.Key<Float>,
        y: Preferences.Key<Float>,
        value: NormalizedPosition?,
    ) {
        if (value == null) {
            remove(x)
            remove(y)
        } else {
            this[x] = value.x
            this[y] = value.y
        }
    }

    private fun position(x: Float?, y: Float?) =
        if (x == null || y == null || !x.isFinite() || !y.isFinite()) null else NormalizedPosition(x, y)

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback

    companion object {
        private const val SCHEMA_VERSION = 1

        private val SCHEMA = intPreferencesKey("schema_version")
        private val DISTANCE = doublePreferencesKey("distance_m")
        private val TOTAL_MILLIS = longPreferencesKey("total_ms")
        private val MOVING_MILLIS = longPreferencesKey("moving_ms")
        private val FUEL_FACTOR_M = doublePreferencesKey("fuel_factor_m")
        private val COVERAGE_GAP = booleanPreferencesKey("coverage_gap")
        private val SESSION_ACTIVE = booleanPreferencesKey("session_active")
        private val INTERRUPTED = booleanPreferencesKey("interrupted")
        private val CHECKPOINT_WALL = longPreferencesKey("checkpoint_wall_ms")
        private val REVISION = longPreferencesKey("revision")
        private val CORRUPTED = booleanPreferencesKey("corrupted")
        private val AUTO_SHOW = booleanPreferencesKey("auto_show")
        private val MODE = stringPreferencesKey("mode")
        private val THEME = stringPreferencesKey("theme")
        private val SIZE = stringPreferencesKey("widget_size")
        private val OPACITY = intPreferencesKey("opacity")
        private val LOCKED = booleanPreferencesKey("locked")
        private val ONBOARDING = booleanPreferencesKey("onboarding_seen")
        private val PORTRAIT_X = floatPreferencesKey("portrait_x")
        private val PORTRAIT_Y = floatPreferencesKey("portrait_y")
        private val LANDSCAPE_X = floatPreferencesKey("landscape_x")
        private val LANDSCAPE_Y = floatPreferencesKey("landscape_y")
        private val VEHICLE_YEAR = intPreferencesKey("vehicle_year")
        private val VEHICLE_ENGINE = stringPreferencesKey("vehicle_engine")
        private val FUEL_TYPE = stringPreferencesKey("fuel_type")
        private val TRANSMISSION = stringPreferencesKey("transmission")
        private val SHOW_FUEL_COST = booleanPreferencesKey("show_fuel_cost")
        private val USE_CALIBRATION = booleanPreferencesKey("use_calibration")
        private val CALIBRATION_JSON = stringPreferencesKey("calibration_json")
        private val REFERENCE_JSON = stringPreferencesKey("reference_json")
        private val VEHICLE_MAKE = stringPreferencesKey("vehicle_make")
        private val VEHICLE_MODEL = stringPreferencesKey("vehicle_model")
        private val CONSUMPTION = doublePreferencesKey("consumption_l100")
        private val FUEL_PRICE = doublePreferencesKey("fuel_price")
        private val SHOW_FUEL = booleanPreferencesKey("show_fuel")
        private val SHOW_FUEL_SPEED = booleanPreferencesKey("show_fuel_speed")
        private val SHOW_FUEL_NOW = booleanPreferencesKey("show_fuel_now")
        private val SHOW_FUEL_AVERAGE = booleanPreferencesKey("show_fuel_average")
        private val SHOW_FUEL_USED = booleanPreferencesKey("show_fuel_used")
        private val BUBBLE_PORTRAIT_X = floatPreferencesKey("bubble_portrait_x")
        private val BUBBLE_PORTRAIT_Y = floatPreferencesKey("bubble_portrait_y")
        private val BUBBLE_LANDSCAPE_X = floatPreferencesKey("bubble_landscape_x")
        private val BUBBLE_LANDSCAPE_Y = floatPreferencesKey("bubble_landscape_y")

        /** A damaged file is copied aside and marked, never silently replaced by zeros. */
        fun create(
            file: () -> File,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ) = DataStoreStatsRepository(
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler {
                    val damaged = file()
                    runCatching { damaged.copyTo(File(damaged.path + ".corrupt"), overwrite = true) }
                    preferencesOf(CORRUPTED to true)
                },
                scope = scope,
                produceFile = file,
            ),
        )
    }
}
