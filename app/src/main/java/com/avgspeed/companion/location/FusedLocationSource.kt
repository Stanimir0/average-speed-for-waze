package com.avgspeed.companion.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import com.avgspeed.companion.domain.LocationSample
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

class FusedLocationSource(context: Context) : LocationSource {
    private val client = LocationServices.getFusedLocationProviderClient(context)
    private var callback: LocationCallback? = null

    /** The caller has already checked ACCESS_FINE_LOCATION; a SecurityException reaches onError. */
    @SuppressLint("MissingPermission")
    override fun start(onSamples: (List<LocationSample>) -> Unit, onError: (Throwable) -> Unit) {
        stop()
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MILLIS)
            .setMinUpdateIntervalMillis(MIN_INTERVAL_MILLIS)
            .setMaxUpdateDelayMillis(0)
            .setWaitForAccurateLocation(false)
            .build()
        val listener = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                onSamples(result.locations.map { it.toSample() })
            }
        }
        callback = listener
        try {
            client.requestLocationUpdates(request, listener, Looper.getMainLooper())
                .addOnFailureListener(onError)
        } catch (e: SecurityException) {
            onError(e)
        }
    }

    override fun stop() {
        callback?.let { client.removeLocationUpdates(it) }
        callback = null
    }

    companion object {
        private const val INTERVAL_MILLIS = 1_000L
        private const val MIN_INTERVAL_MILLIS = 500L

        fun Location.toSample() = LocationSample(
            latitude = latitude,
            longitude = longitude,
            elapsedNanos = elapsedRealtimeNanos,
            accuracyMeters = if (hasAccuracy()) accuracy else null,
            speedMps = if (hasSpeed()) speed else null,
            speedAccuracyMps = if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond else null,
        )
    }
}
