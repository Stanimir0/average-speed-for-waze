package com.avgspeed.companion

import android.app.NotificationManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.ForegroundApp
import com.avgspeed.companion.domain.LocationSample
import com.avgspeed.companion.integration.Platform
import com.avgspeed.companion.integration.WazeDetector
import com.avgspeed.companion.location.FusedLocationSource
import com.avgspeed.companion.location.LocationSource
import com.avgspeed.companion.tracking.TrackingService
import com.avgspeed.companion.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device smoke test: real foreground service, window manager and storage; GPS is faked so the
 * result does not depend on the sky. Timeouts are generous for slow emulators.
 */
@RunWith(AndroidJUnit4::class)
class DeviceSmokeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: CompanionApp = ApplicationProvider.getApplicationContext()

    private var listener: ((List<LocationSample>) -> Unit)? = null

    @Volatile
    private var foreground = ForegroundApp.OTHER
    private var meters = 0.0

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 90_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for $what" }
            SystemClock.sleep(200)
        }
    }

    private fun overlayPresent() = shell("dumpsys window windows")
        .lineSequence().any { "Window #" in it && app.packageName in it && "/" !in it.substringAfter(app.packageName) }

    /** Feeds [seconds] fixes, one per second, moving north at 10 m/s. */
    private fun drive(seconds: Int) {
        repeat(seconds) {
            SystemClock.sleep(1_000)
            meters += 10
            instrumentation.runOnMainSync {
                listener?.invoke(
                    listOf(
                        LocationSample(42.0 + meters / 111_195.0, 23.0, SystemClock.elapsedRealtimeNanos(), 5f, 10f),
                    ),
                )
            }
        }
    }

    @Test
    fun followWazeMeasureResetStop() {
        // The widget is deliberately hidden on the lock screen.
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        val pkg = app.packageName
        shell("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION")
        shell("pm grant $pkg android.permission.ACCESS_FINE_LOCATION")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
        shell("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        shell("appops set $pkg GET_USAGE_STATS allow")
        app.wazeDetectorFactory = {
            object : WazeDetector {
                override fun poll() = foreground
                override fun reset() = Unit
            }
        }
        shell("settings put secure location_mode 3")
        app.locationSourceFactory = {
            object : LocationSource {
                override fun start(onSamples: (List<LocationSample>) -> Unit, onError: (Throwable) -> Unit) {
                    listener = onSamples
                }

                override fun stop() {
                    listener = null
                }
            }
        }
        app.playServicesCheck = { true }
        val controller = app.controller
        waitFor("stored data") { controller.state.value.loaded }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { TrackingService.start(it) }
            waitFor("tracking") { controller.state.value.active && listener != null }
            assertTrue("hidden outside Waze", !overlayPresent())

            foreground = ForegroundApp.WAZE
            waitFor("overlay over Waze") { overlayPresent() }
            drive(4)

            foreground = ForegroundApp.OTHER
            waitFor("overlay hidden") { !overlayPresent() }
            val before = controller.state.value.totals.distanceMeters
            drive(4)
            waitFor("measuring while hidden") { controller.state.value.totals.distanceMeters > before }

            foreground = ForegroundApp.WAZE
            waitFor("overlay back") { overlayPresent() }
            val notifications = app.getSystemService(NotificationManager::class.java).activeNotifications
            assertTrue("foreground notification", notifications.isNotEmpty())

            val reset = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) { controller.reset() }
            assertTrue(reset)
            assertEquals(0.0, controller.state.value.totals.distanceMeters, 0.0)

            instrumentation.runOnMainSync { TrackingService.command(app, TrackingService.ACTION_STOP) }
            waitFor("stop") { !controller.state.value.active }
            waitFor("overlay removed") { !overlayPresent() }
        }
    }

    /**
     * Opt-in: the real fused location provider. Run with `-e liveGps true` while moving the phone,
     * or while feeding an emulator with `adb emu geo fix`.
     */
    @Test
    fun realLocationProviderProducesDistance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveGps") == "true")
        val pkg = app.packageName
        shell("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION")
        shell("pm grant $pkg android.permission.ACCESS_FINE_LOCATION")
        shell("settings put secure location_mode 3")
        app.locationSourceFactory = { FusedLocationSource(it) }
        app.playServicesCheck = Platform::hasPlayServices
        val controller = app.controller
        waitFor("stored data") { controller.state.value.loaded }
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.Main) { controller.reset() }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { TrackingService.start(it) }
            waitFor("tracking") { controller.state.value.active }
            var last = ""
            val end = SystemClock.elapsedRealtime() + 150_000
            while (SystemClock.elapsedRealtime() < end && controller.state.value.totals.movingMillis < 20_000) {
                SystemClock.sleep(5_000)
                val state = controller.state.value
                last = "${state.trackingState} ${state.totals} " +
                    "total=${state.totals.averageKmh(AverageMode.TOTAL)} " +
                    "moving=${state.totals.averageKmh(AverageMode.MOVING)} problem=${state.problem}"
                Log.i("LiveGps", last)
            }
            instrumentation.runOnMainSync { TrackingService.command(app, TrackingService.ACTION_STOP) }
            waitFor("stop") { !controller.state.value.active }
            assertTrue("no distance measured: $last", controller.state.value.totals.distanceMeters > 0)
        }
    }
}
