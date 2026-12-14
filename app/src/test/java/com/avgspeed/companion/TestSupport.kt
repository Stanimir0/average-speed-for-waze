package com.avgspeed.companion

import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.MeasurementSnapshot
import com.avgspeed.companion.data.StatsRepository
import com.avgspeed.companion.data.StoredRecord
import com.avgspeed.companion.domain.LocationSample
import com.avgspeed.companion.tracking.Clock

const val SECOND = 1_000_000_000L
private const val METERS_PER_DEGREE = 111_195.08

/** A fix [northMeters] north of an arbitrary origin, taken at [seconds] since boot. */
fun fix(
    seconds: Double,
    northMeters: Double,
    speed: Float?,
    accuracy: Float? = 5f,
    speedAccuracy: Float? = null,
) = LocationSample(
    latitude = 42.0 + northMeters / METERS_PER_DEGREE,
    longitude = 23.0,
    elapsedNanos = (seconds * SECOND).toLong(),
    accuracyMeters = accuracy,
    speedMps = speed,
    speedAccuracyMps = speedAccuracy,
)

class FakeClock(var nanos: Long = 0L) : Clock {
    override fun elapsedNanos() = nanos
    override fun wallMillis() = 1_000_000L + nanos / 1_000_000
}

/** In-memory repository with the same revision rule as the DataStore implementation. */
class FakeRepository(var record: StoredRecord = StoredRecord()) : StatsRepository {
    var failWrites = false
    var measurementWrites = 0

    override suspend fun load() = record

    override suspend fun saveMeasurement(snapshot: MeasurementSnapshot) {
        check(!failWrites) { "disk full" }
        if (snapshot.revision <= record.measurement.revision) return
        measurementWrites++
        record = record.copy(measurement = snapshot)
    }

    override suspend fun resetMeasurement(snapshot: MeasurementSnapshot) {
        check(!failWrites) { "disk full" }
        measurementWrites++
        record = record.copy(measurement = snapshot, corrupted = false)
    }

    override suspend fun saveSettings(settings: AppSettings) {
        check(!failWrites) { "disk full" }
        record = record.copy(settings = settings)
    }
}
