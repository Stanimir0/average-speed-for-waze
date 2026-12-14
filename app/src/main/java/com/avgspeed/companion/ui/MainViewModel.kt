package com.avgspeed.companion.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.avgspeed.companion.CompanionApp
import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.tracking.TrackingProblem
import com.avgspeed.companion.tracking.TrackingService
import com.avgspeed.companion.tracking.TrackingUiState
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow

/** Thin command layer: the measurement state itself lives in the application-wide controller. */
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as CompanionApp
    private val controller = app.controller

    val state: StateFlow<TrackingUiState> get() = controller.state

    fun start() {
        controller.reportProblem(null)
        TrackingService.start(app)
    }

    fun command(action: String) {
        if (state.value.active) TrackingService.command(app, action)
    }

    /** Runs in the application scope so the durable write survives the screen closing. */
    fun reset(): Deferred<Boolean> = app.appScope.async { controller.reset() }

    fun updateSettings(transform: (AppSettings) -> AppSettings) = controller.updateSettings(transform)

    fun reportProblem(problem: TrackingProblem?) = controller.reportProblem(problem)
}
