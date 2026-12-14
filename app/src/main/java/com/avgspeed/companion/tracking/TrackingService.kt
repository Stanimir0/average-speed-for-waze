package com.avgspeed.companion.tracking

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.location.LocationManager
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.avgspeed.companion.CompanionApp
import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.domain.ForegroundApp
import com.avgspeed.companion.domain.VisibilityInput
import com.avgspeed.companion.domain.VisibilityOverride
import com.avgspeed.companion.domain.VisibilityPolicy
import com.avgspeed.companion.integration.Platform
import com.avgspeed.companion.integration.WazeDetector
import com.avgspeed.companion.location.LocationSource
import com.avgspeed.companion.notification.TrackingNotification
import com.avgspeed.companion.overlay.OverlayManager
import com.avgspeed.companion.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Location foreground service. Owns the single location subscription, the notification, the
 * overlay and Waze monitoring. Everything runs on the main thread.
 */
class TrackingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as CompanionApp
    private val controller get() = app.controller

    private var session: Job? = null
    private var locationSource: LocationSource? = null
    private var detector: WazeDetector? = null
    private var foreground = ForegroundApp.UNKNOWN
    private var receiverRegistered = false
    private var postedNotification: Triple<String, Boolean, Boolean>? = null

    /** Exposed for tests. */
    var overlay: OverlayManager? = null
        private set

    private val running get() = session != null

    private val deviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == LocationManager.PROVIDERS_CHANGED_ACTION) {
                controller.onLocationEnabled(Platform.isLocationEnabled(context))
            }
            refresh()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        TrackingNotification.createChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            reportKilled(startId)
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> handleStart()
            ACTION_STOP -> stopTracking()
            // Where Waze is followed, Show only takes back an earlier Hide.
            ACTION_SHOW -> setOverride(
                if (followsWaze()) VisibilityOverride.AUTO else VisibilityOverride.MANUAL_VISIBLE,
            )
            ACTION_HIDE -> setOverride(VisibilityOverride.MANUAL_HIDDEN)
            ACTION_AUTO -> setOverride(VisibilityOverride.AUTO)
        }
        if (!running) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // Sticky only so that Android tells us after killing the process; see [reportKilled].
        return START_STICKY
    }

    /**
     * Android restarted the service after killing the process. A location service cannot reliably
     * be resumed from the background, so say that tracking stopped instead of pretending.
     */
    private fun reportKilled(startId: Int) {
        if (running) return
        scope.launch {
            controller.ensureLoaded()
            val state = controller.state.value
            if (state.interrupted && !state.active) {
                getSystemService(NotificationManager::class.java)
                    .notify(TrackingNotification.STOPPED_ID, TrackingNotification.stopped(this@TrackingService))
            }
            stopSelf(startId)
        }
    }

    private fun followsWaze() = VisibilityPolicy.followsWaze(
        controller.state.value.settings.autoShow,
        Platform.hasUsageAccess(this),
    )

    private fun handleStart() {
        // Required promptly after startForegroundService, even if the start then fails.
        if (!enterForeground()) {
            controller.reportProblem(
                if (Platform.hasFineLocation(this)) TrackingProblem.SERVICE_START_FAILED
                else TrackingProblem.NO_LOCATION_PERMISSION,
            )
            return
        }
        getSystemService(NotificationManager::class.java).cancel(TrackingNotification.STOPPED_ID)
        if (running) return
        // LAZY so that `session` is assigned before the body can run and possibly shut down.
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { runSession() }
        session = job
        job.start()
    }

    private suspend fun runSession() {
        controller.ensureLoaded()
        val problem = when {
            !Platform.hasFineLocation(this) -> TrackingProblem.NO_LOCATION_PERMISSION
            !app.playServicesCheck(this) -> TrackingProblem.NO_PLAY_SERVICES
            else -> null
        }
        val generation = if (problem == null) controller.start() else null
        if (generation == null) {
            problem?.let(controller::reportProblem)
            shutDown()
            return
        }
        detector = app.wazeDetectorFactory(this)
        overlay = createOverlay()
        registerDeviceReceiver()
        subscribe(generation)
        if (!running) return
        kotlinx.coroutines.coroutineScope {
            launch { controller.state.collect { refresh() } }
            monitor()
        }
    }

    private fun subscribe(generation: Int) {
        val source = app.locationSourceFactory(this)
        locationSource = source
        source.start(
            onSamples = { controller.onSamples(generation, it) },
            onError = { error ->
                Log.w(TAG, "Location updates failed: ${error.javaClass.simpleName}")
                controller.reportProblem(TrackingProblem.LOCATION_UPDATES_FAILED)
                stopTracking()
            },
        )
    }

    /** Watchdog, checkpoint and foreground-app polling; about once per second. */
    private suspend fun CoroutineScope.monitor() {
        while (isActive) {
            if (!Platform.hasFineLocation(this@TrackingService)) {
                controller.reportProblem(TrackingProblem.NO_LOCATION_PERMISSION)
                stopTracking()
                return
            }
            controller.onLocationEnabled(Platform.isLocationEnabled(this@TrackingService))
            controller.tick()
            pollForeground()
            refresh()
            delay(TICK_MILLIS)
        }
    }

    private fun pollForeground() {
        val d = detector ?: return
        // Nothing is visible with the screen off; keep the last answer until it is back on.
        if (!Platform.isScreenInteractive(this)) return
        val next = if (followsWaze() && Platform.canDrawOverlays(this)) {
            d.poll()
        } else {
            d.reset()
            ForegroundApp.UNKNOWN
        }
        val wazeOpened = next == ForegroundApp.WAZE && foreground != ForegroundApp.WAZE
        foreground = next
        if (wazeOpened) onWazeOpened()
    }

    /** Every visit to Waze starts with the full widget, whatever was done during the last one. */
    private fun onWazeOpened() {
        overlay?.expand()
        if (controller.state.value.override == VisibilityOverride.MANUAL_HIDDEN) {
            controller.setOverride(VisibilityOverride.AUTO)
        }
    }

    private fun setOverride(override: VisibilityOverride) {
        if (!running) return
        controller.setOverride(override)
        if (override == VisibilityOverride.AUTO) pollForeground()
        refresh()
    }

    private fun createOverlay() = OverlayManager(
        this,
        object : OverlayManager.Listener {
            override fun onHide() = setOverride(VisibilityOverride.MANUAL_HIDDEN)

            override fun onResetConfirmed() {
                app.appScope.launch { controller.reset() }
            }

            override fun onSettingsRequested() {
                Platform.startSafely(
                    this@TrackingService,
                    Intent(this@TrackingService, MainActivity::class.java),
                )
            }

            override fun onSettingsChanged(transform: (AppSettings) -> AppSettings) =
                controller.updateSettings(transform)
        },
    )

    /** Applies the visibility policy and updates widget and notification. */
    private fun refresh() {
        val widget = overlay ?: return
        val state = controller.state.value
        if (!state.active) return
        val show = VisibilityPolicy.shouldShow(
            VisibilityInput(
                trackingActive = true,
                override = state.override,
                autoShowEnabled = state.settings.autoShow,
                usageAccessGranted = Platform.hasUsageAccess(this),
                foreground = foreground,
                overlayPermission = Platform.canDrawOverlays(this),
                screenInteractive = Platform.isScreenInteractive(this),
                deviceLocked = Platform.isDeviceLocked(this),
            ),
        )
        if (show) widget.show(state) else widget.hide()
        val content = Triple(
            TrackingNotification.text(this, state),
            widget.isShown,
            TrackingNotification.offersShow(this, state),
        )
        if (content != postedNotification) {
            postedNotification = content
            getSystemService(NotificationManager::class.java)
                .notify(TrackingNotification.ID, TrackingNotification.build(this, state, widget.isShown))
        }
    }

    private fun enterForeground(): Boolean = try {
        if (!Platform.hasFineLocation(this) && !Platform.hasCoarseLocation(this)) {
            false
        } else {
            ServiceCompat.startForeground(
                this,
                TrackingNotification.ID,
                TrackingNotification.build(this, controller.state.value, overlay?.isShown == true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
            postedNotification = null
            true
        }
    } catch (e: SecurityException) {
        false
    } catch (e: IllegalStateException) {
        // ForegroundServiceStartNotAllowedException on API 31+.
        false
    }

    private fun stopTracking() {
        controller.stop()
        shutDown()
    }

    private fun shutDown() {
        val job = session
        session = null
        job?.cancel()
        release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        locationSource?.stop()
        locationSource = null
        overlay?.hide()
        overlay = null
        detector?.reset()
        detector = null
        foreground = ForegroundApp.UNKNOWN
        postedNotification = null
        if (receiverRegistered) {
            unregisterReceiver(deviceReceiver)
            receiverRegistered = false
        }
    }

    private fun registerDeviceReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(this, deviceReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
        postedNotification = null
        refresh()
    }

    override fun onDestroy() {
        if (running) controller.onInterrupted()
        session?.cancel()
        session = null
        release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.avgspeed.companion.START"
        const val ACTION_STOP = "com.avgspeed.companion.STOP"
        const val ACTION_SHOW = "com.avgspeed.companion.SHOW"
        const val ACTION_HIDE = "com.avgspeed.companion.HIDE"
        const val ACTION_AUTO = "com.avgspeed.companion.AUTO"
        private const val TICK_MILLIS = 1_000L
        private const val TAG = "TrackingService"

        /** Only call from a visible activity (Android 12+/14+ start restrictions). */
        fun start(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Commands for a session that is already running. */
        fun command(context: Context, action: String) {
            context.startService(Intent(context, TrackingService::class.java).setAction(action))
        }
    }
}
