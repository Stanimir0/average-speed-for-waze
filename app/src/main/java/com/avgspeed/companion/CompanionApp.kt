package com.avgspeed.companion

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.appcompat.app.AppCompatDelegate
import com.avgspeed.companion.data.DataStoreStatsRepository
import com.avgspeed.companion.data.ThemeChoice
import com.avgspeed.companion.integration.Platform
import com.avgspeed.companion.integration.UsageStatsWazeDetector
import com.avgspeed.companion.integration.WazeDetector
import com.avgspeed.companion.location.FusedLocationSource
import com.avgspeed.companion.location.LocationSource
import com.avgspeed.companion.tracking.Clock
import com.avgspeed.companion.tracking.TrackingController
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Holds the process-wide objects; the factories are replaceable in tests. */
class CompanionApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var locationSourceFactory: (Context) -> LocationSource = { FusedLocationSource(it) }
    var wazeDetectorFactory: (Context) -> WazeDetector = { UsageStatsWazeDetector(it) }

    /** The external data source for the vehicle look-up; replaced by a fake in tests. */
    var referenceProviderFactory: () -> com.avgspeed.companion.data.ReferenceProvider =
        { com.avgspeed.companion.data.FuelEconomyGovProvider() }

    /** Recent look-up results, so pressing Look up again does not repeat the request. */
    val variantCache = HashMap<String, Pair<Long, List<com.avgspeed.companion.data.VehicleVariant>>>()

    var playServicesCheck: (Context) -> Boolean = Platform::hasPlayServices

    val controller: TrackingController by lazy {
        TrackingController(
            repository = DataStoreStatsRepository.create({
                File(filesDir, "datastore/companion.preferences_pb")
            }),
            clock = object : Clock {
                override fun elapsedNanos() = SystemClock.elapsedRealtimeNanos()
                override fun wallMillis() = System.currentTimeMillis()
            },
            scope = appScope,
        )
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            controller.state.map { it.loaded to it.settings.theme }.distinctUntilChanged()
                .collect { (loaded, theme) -> if (loaded) applyTheme(theme) }
        }
        appScope.launch { controller.ensureLoaded() }
    }

    private fun applyTheme(theme: ThemeChoice) {
        AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                ThemeChoice.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                ThemeChoice.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                ThemeChoice.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            },
        )
    }
}
