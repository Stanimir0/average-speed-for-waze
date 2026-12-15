package com.avgspeed.companion.tracking

import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.MeasurementSnapshot
import com.avgspeed.companion.data.StatsRepository
import com.avgspeed.companion.data.StoredRecord
import com.avgspeed.companion.domain.AverageSpeedCalculator
import com.avgspeed.companion.domain.DrivingContext
import com.avgspeed.companion.domain.FuelEngine
import com.avgspeed.companion.domain.SpeedConsumptionModel
import com.avgspeed.companion.domain.LocationSample
import com.avgspeed.companion.domain.Totals
import com.avgspeed.companion.domain.TrackingState
import com.avgspeed.companion.domain.VisibilityOverride
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface Clock {
    fun elapsedNanos(): Long
    fun wallMillis(): Long
}

/** Problems the user has to be told about. */
enum class TrackingProblem { NO_LOCATION_PERMISSION, NO_PLAY_SERVICES, LOCATION_UPDATES_FAILED, SERVICE_START_FAILED }

data class TrackingUiState(
    val loaded: Boolean = false,
    val active: Boolean = false,
    val trackingState: TrackingState = TrackingState.STOPPED,
    val totals: Totals = Totals(),
    val settings: AppSettings = AppSettings(),
    val override: VisibilityOverride = VisibilityOverride.AUTO,
    val interrupted: Boolean = false,
    val corrupted: Boolean = false,
    val locationEnabled: Boolean = true,
    val saveFailed: Boolean = false,
    val problem: TrackingProblem? = null,
    /** Smoothed GPS speed in km/h; null without a live fix. */
    val liveSpeedKmh: Double? = null,
    /** Current consumption relative to the baseline (1.0 = as the baseline), null without a speed. */
    val fuelFactorNow: Double? = null,
    val drivingContext: DrivingContext = DrivingContext.UNKNOWN,
)

/**
 * The single authoritative measurement state. Every method must be called on one thread (the
 * main thread in the app), which serialises commands and location samples.
 */
class TrackingController(
    private val repository: StatsRepository,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val calculator: AverageSpeedCalculator = AverageSpeedCalculator(),
    private val fuelEngine: FuelEngine = FuelEngine(),
) {
    private val mutableState = MutableStateFlow(TrackingUiState())
    val state: StateFlow<TrackingUiState> = mutableState.asStateFlow()

    private val loadMutex = Mutex()
    private var revision = 0L
    private var dirty = false
    private var lastSaveNanos = 0L
    private var subscription = 0

    private val speedModel = SpeedConsumptionModel()
    private val current get() = mutableState.value

    suspend fun ensureLoaded() = loadMutex.withLock {
        if (current.loaded) return@withLock
        val record = try {
            repository.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            StoredRecord(corrupted = true)
        }
        val saved = record.measurement
        revision = saved.revision
        calculator.restore(saved.totals)
        // Still marked active: the previous process died while tracking.
        val killed = saved.sessionActive && !record.corrupted
        if (killed && !saved.totals.isEmpty) calculator.markCoverageGap()
        mutableState.update {
            it.copy(
                loaded = true,
                totals = calculator.totals,
                settings = record.settings,
                interrupted = saved.interrupted || killed,
                corrupted = record.corrupted,
            )
        }
        if (killed) save(sessionActive = false)
    }

    /** Returns the subscription generation the caller must pass back with samples. Idempotent. */
    fun start(): Int? {
        if (!current.loaded || current.corrupted) return null
        if (current.active) return subscription
        subscription++
        calculator.startSession(clock.elapsedNanos())
        mutableState.update {
            it.copy(active = true, override = VisibilityOverride.AUTO, problem = null, locationEnabled = true)
        }
        publish()
        save(sessionActive = true)
        return subscription
    }

    fun onSamples(generation: Int, samples: List<LocationSample>) {
        if (!current.active || generation != subscription || !current.locationEnabled) return
        val before = calculator.totals
        for (sample in samples.sortedBy { it.elapsedNanos }) {
            val distanceBefore = calculator.totals.distanceMeters
            calculator.onSample(sample, clock.elapsedNanos())
            val added = calculator.totals.distanceMeters - distanceBefore
            // Fuel estimation only reads what the calculator already decided; it changes nothing in it.
            val urbanScale = speedModel.urbanScale(current.settings.reference?.cityHighwayRatio)
            val weight = fuelEngine.onSample(calculator.currentSpeedMps, sample.elapsedNanos, added, urbanScale)
            if (added > 0.0) calculator.addFuelFactorMeters(added * weight)
        }
        if (calculator.totals != before) dirty = true
        publish()
        // Also here: with the screen off, timers may run late while fixes still arrive.
        checkpointIfDue()
    }

    fun onLocationEnabled(enabled: Boolean) {
        if (!current.active || current.locationEnabled == enabled) return
        if (!enabled) {
            val before = calculator.totals
            calculator.signalLost()
            if (calculator.totals != before) dirty = true
        }
        mutableState.update { it.copy(locationEnabled = enabled) }
        publish()
    }

    /** Watchdog and periodic checkpoint; call about once per second while active. */
    fun tick() {
        if (!current.active) return
        val before = calculator.totals
        if (calculator.checkStale(clock.elapsedNanos())) {
            if (calculator.totals != before) dirty = true
            publish()
        }
        checkpointIfDue()
    }

    private fun checkpointIfDue() {
        if (dirty && clock.elapsedNanos() - lastSaveNanos >= CHECKPOINT_NANOS) save(sessionActive = true)
    }

    fun stop() {
        if (!current.active) return
        subscription++
        calculator.stopSession()
        mutableState.update { it.copy(active = false, interrupted = false, locationEnabled = true) }
        publish()
        save(sessionActive = false)
    }

    /** The service was destroyed without a user Stop. */
    fun onInterrupted() {
        if (!current.active) return
        subscription++
        calculator.stopSession()
        mutableState.update { it.copy(active = false, interrupted = true) }
        publish()
        save(sessionActive = false)
    }

    /**
     * Clears totals (not settings or tracking state). Returns true only once the zeroed record is
     * durably written; if writing fails it is retried at the next checkpoint.
     */
    suspend fun reset(): Boolean {
        ensureLoaded()
        calculator.reset(clock.elapsedNanos())
        dirty = false
        mutableState.update { it.copy(interrupted = false, corrupted = false) }
        publish()
        val snapshot = snapshot(sessionActive = current.active)
        return write { repository.resetMeasurement(snapshot) }
    }

    fun setOverride(override: VisibilityOverride) {
        if (current.active) mutableState.update { it.copy(override = override) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        if (!current.loaded) return
        val updated = transform(current.settings)
        if (updated == current.settings) return
        mutableState.update { it.copy(settings = updated) }
        scope.launch { write { repository.saveSettings(updated) } }
    }

    fun reportProblem(problem: TrackingProblem?) {
        mutableState.update { it.copy(problem = problem) }
    }

    private fun publish() {
        // No live baseline means no trustworthy speed: never show a stale one.
        if (calculator.state == TrackingState.WAITING_FOR_FIX || calculator.state == TrackingState.GPS_UNAVAILABLE) {
            fuelEngine.reset()
        }
        mutableState.update {
            it.copy(
                totals = calculator.totals,
                liveSpeedKmh = fuelEngine.speedKmh,
                fuelFactorNow = fuelEngine.factor,
                drivingContext = fuelEngine.context,
                trackingState = when {
                    !it.active -> TrackingState.STOPPED
                    !it.locationEnabled -> TrackingState.GPS_UNAVAILABLE
                    else -> calculator.state
                },
            )
        }
    }

    private fun snapshot(sessionActive: Boolean) = MeasurementSnapshot(
        totals = calculator.totals,
        sessionActive = sessionActive,
        interrupted = current.interrupted,
        checkpointWallMillis = clock.wallMillis(),
        revision = ++revision,
    )

    private fun save(sessionActive: Boolean) {
        if (current.corrupted) return
        dirty = false
        lastSaveNanos = clock.elapsedNanos()
        val snapshot = snapshot(sessionActive)
        scope.launch { write { repository.saveMeasurement(snapshot) } }
    }

    private suspend fun write(block: suspend () -> Unit): Boolean = try {
        block()
        mutableState.update { it.copy(saveFailed = false) }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        dirty = true
        mutableState.update { it.copy(saveFailed = true) }
        false
    }

    private companion object {
        const val CHECKPOINT_NANOS = 5_000_000_000L
    }
}
