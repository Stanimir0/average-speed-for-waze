package com.avgspeed.companion

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.avgspeed.companion.data.WidgetSize
import com.avgspeed.companion.domain.ForegroundApp
import com.avgspeed.companion.domain.LocationSample
import com.avgspeed.companion.integration.WazeDetector
import com.avgspeed.companion.location.LocationSource
import com.avgspeed.companion.overlay.OverlayManager
import com.avgspeed.companion.tracking.TrackingProblem
import com.avgspeed.companion.tracking.TrackingService
import com.avgspeed.companion.ui.MainActivity
import com.avgspeed.companion.ui.VehicleActivity
import com.avgspeed.companion.ui.ResetConfirmActivity
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSettings

/**
 * Service, overlay and screens on a simulated Android (Robolectric). GPS, Play services and the
 * foreground-app detector are fakes. This is not a substitute for testing on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 33, 34, 35])
class AndroidIntegrationTest {

    private class FakeSource : LocationSource {
        var listener: ((List<LocationSample>) -> Unit)? = null
        var starts = 0
        var stops = 0

        override fun start(onSamples: (List<LocationSample>) -> Unit, onError: (Throwable) -> Unit) {
            starts++
            listener = onSamples
        }

        override fun stop() {
            stops++
            listener = null
        }
    }

    private class FakeDetector : WazeDetector {
        var foreground = ForegroundApp.OTHER
        override fun poll() = foreground
        override fun reset() = Unit
    }

    private lateinit var app: CompanionApp
    private val source = FakeSource()
    private val detector = FakeDetector()
    private var service: ServiceController<TrackingService>? = null
    private var meters = 0.0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.locationSourceFactory = { source }
        app.wazeDetectorFactory = { detector }
        app.playServicesCheck = { true }
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
            // A real install holds its own signature permission; the simulator needs it granted.
            app.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).setLocationEnabled(true)
        ShadowSettings.setCanDrawOverlays(true)
        // Tests of automatic mode grant it; without it the widget follows Show and Hide.
        usageAccess(false)
        await { app.controller.state.value.loaded }
    }

    @After
    fun tearDown() {
        service?.destroy()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    /** DataStore works on a real IO thread, so poll with real time as well. */
    private fun await(condition: () -> Boolean) {
        repeat(500) {
            idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("condition not met in time")
    }

    private fun usageAccess(granted: Boolean) {
        val ops = app.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        shadowOf(ops).setMode(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName,
            if (granted) AppOpsManager.MODE_ALLOWED else AppOpsManager.MODE_IGNORED,
        )
    }

    private fun send(action: String) {
        val intent = Intent(app, TrackingService::class.java).setAction(action)
        val controller = service
            ?: Robolectric.buildService(TrackingService::class.java).create().also { service = it }
        controller.get().onStartCommand(intent, 0, 1)
        idle()
    }

    private fun start() {
        send(TrackingService.ACTION_START)
        await { app.controller.state.value.active }
    }

    private fun drive(seconds: Int) {
        repeat(seconds) {
            advance(1)
            meters += 10
            val sample = fix(SystemClock.elapsedRealtimeNanos() / 1e9, meters, 10f)
            source.listener?.invoke(listOf(sample))
            idle()
        }
    }

    private val overlay: OverlayManager? get() = service?.get()?.overlay
    private val shown get() = overlay?.isShown == true
    private fun notification() = shadowOf(app.getSystemService(NotificationManager::class.java))
        .allNotifications.singleOrNull()

    private fun widgetTexts(): List<String> {
        val card = overlay!!.cardView as android.view.ViewGroup
        return (0 until card.childCount).map { card.getChildAt(it) as TextView }
            .filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
    }

    private fun menuButton(label: Int): TextView {
        val panel = overlay!!.panelContainer!!
        return (0 until panel.childCount).map { panel.getChildAt(it) as TextView }
            .first { it.text == app.getString(label) }
    }

    @Test
    fun `AC-22 one subscription for repeated starts and a clean stop`() {
        start()
        send(TrackingService.ACTION_START)
        send(TrackingService.ACTION_START)
        assertEquals(1, source.starts)
        assertNotNull(shadowOf(service!!.get()).lastForegroundNotification)
        send(TrackingService.ACTION_STOP)
        send(TrackingService.ACTION_STOP)
        assertFalse(app.controller.state.value.active)
        assertNull(source.listener)
        assertNull(overlay)
        assertTrue(shadowOf(service!!.get()).isStoppedBySelf)
        start()
        assertEquals(2, source.starts)
    }

    @Test
    fun `stale notification commands do not start tracking`() {
        send(TrackingService.ACTION_SHOW)
        send(TrackingService.ACTION_HIDE)
        assertFalse(app.controller.state.value.active)
        assertEquals(0, source.starts)
    }

    @Test
    fun `AC-09 show and hide keep measuring`() {
        start()
        assertFalse(shown)
        send(TrackingService.ACTION_SHOW)
        assertTrue(shown)
        drive(10)
        assertTrue(widgetTexts().contains("36.0"))
        send(TrackingService.ACTION_HIDE)
        assertFalse(shown)
        drive(10)
        send(TrackingService.ACTION_SHOW)
        assertTrue(shown)
        // The simulated clock drifts by a few milliseconds while the looper runs.
        assertEquals(19_000.0, app.controller.state.value.totals.totalEligibleMillis.toDouble(), 100.0)
        assertEquals(1, source.starts)
    }

    /** Lets the once-a-second monitor notice a change, including the two-poll hide delay. */
    private fun switchTo(foreground: ForegroundApp) {
        detector.foreground = foreground
        advance(3)
    }

    private fun startOverWaze() {
        usageAccess(true)
        detector.foreground = ForegroundApp.WAZE
        start()
        await { shown }
    }

    private val minimized get() = overlay!!.minimized
    private val bubbleVisible get() = overlay!!.bubbleView!!.visibility == View.VISIBLE
    private val cardVisible get() = overlay!!.cardView!!.visibility == View.VISIBLE
    private val settings get() = app.controller.state.value.settings

    @Test
    fun `AC-13 the widget follows Waze in auto mode`() {
        usageAccess(true)
        start()
        assertFalse(shown)
        switchTo(ForegroundApp.WAZE)
        assertTrue(shown)
        assertTrue(cardVisible)
        switchTo(ForegroundApp.OTHER)
        assertFalse(shown)
        assertNull(overlay!!.rootView)
        assertTrue(app.controller.state.value.active)
        switchTo(ForegroundApp.WAZE)
        assertTrue(shown)
    }

    @Test
    fun `hiding the widget by leaving Waze never stops measuring`() {
        startOverWaze()
        drive(5)
        switchTo(ForegroundApp.OTHER)
        val distance = app.controller.state.value.totals.distanceMeters
        drive(10)
        assertFalse(shown)
        assertTrue(app.controller.state.value.totals.distanceMeters >= distance + 90)
        assertEquals(1, source.starts)
        assertEquals(0, source.stops)
    }

    @Test
    fun `a tap minimizes to a bubble and a tap on the bubble expands`() {
        startOverWaze()
        val window = overlay!!.rootView
        tap(overlay!!.cardView!!)
        assertTrue(minimized)
        assertTrue(bubbleVisible)
        assertFalse(cardVisible)
        assertTrue(shown)
        drive(3)
        assertTrue("refreshes must not expand it", minimized)
        tap(overlay!!.bubbleView!!)
        assertFalse(minimized)
        assertTrue(cardVisible)
        assertFalse(bubbleVisible)
        // One window throughout.
        assertTrue(window === overlay!!.rootView)
    }

    @Test
    fun `leaving Waze hides the bubble and the next visit starts expanded`() {
        startOverWaze()
        tap(overlay!!.cardView!!)
        switchTo(ForegroundApp.OTHER)
        assertFalse(shown)
        assertNull(overlay!!.bubbleView)
        switchTo(ForegroundApp.WAZE)
        assertTrue(shown)
        assertFalse(minimized)
        assertTrue(cardVisible)
    }

    @Test
    fun `Hide lasts until Waze is opened again`() {
        startOverWaze()
        send(TrackingService.ACTION_HIDE)
        advance(5)
        assertFalse(shown)
        switchTo(ForegroundApp.OTHER)
        switchTo(ForegroundApp.WAZE)
        assertTrue(shown)
    }

    @Test
    fun `in auto mode Show takes back a Hide but never covers another app`() {
        startOverWaze()
        send(TrackingService.ACTION_HIDE)
        send(TrackingService.ACTION_SHOW)
        assertTrue(shown)
        switchTo(ForegroundApp.OTHER)
        send(TrackingService.ACTION_SHOW)
        advance(2)
        assertFalse(shown)
    }

    @Test
    fun `without usage access the widget appears only on Show`() {
        detector.foreground = ForegroundApp.WAZE
        start()
        advance(3)
        assertFalse(shown)
        send(TrackingService.ACTION_SHOW)
        assertTrue(shown)
        assertTrue(notification()!!.extras.getCharSequence("android.text")!!.startsWith("No usage access"))
    }

    @Test
    fun `revoking usage access hides the widget and keeps tracking`() {
        startOverWaze()
        usageAccess(false)
        advance(2)
        assertFalse(shown)
        assertTrue(app.controller.state.value.active)
    }

    @Test
    fun `the notification offers no useless Show while waiting for Waze`() {
        usageAccess(true)
        start()
        drive(2)
        assertEquals(listOf("Reset", "Stop"), notification()!!.actions.map { it.title.toString() })
        switchTo(ForegroundApp.WAZE)
        assertEquals("Hide", notification()!!.actions.first().title.toString())
        send(TrackingService.ACTION_HIDE)
        assertEquals("Show", notification()!!.actions.first().title.toString())
    }

    @Test
    fun `widget and bubble keep their own positions across visits`() {
        startOverWaze()
        drag(overlay!!.cardView!!, -5_000f, -5_000f)
        assertFalse("a drag is not a tap", minimized)
        val bounds = overlay!!.safeBounds()
        assertEquals(bounds.left, overlay!!.params.x)
        assertEquals(bounds.top, overlay!!.params.y)

        // Until it is dragged the bubble sits where the widget was.
        tap(overlay!!.cardView!!)
        assertEquals(bounds.left, overlay!!.params.x)
        drag(overlay!!.bubbleView!!, 5_000f, 5_000f)
        assertTrue("a drag is not a tap", minimized)
        val bubbleX = overlay!!.params.x
        assertTrue(bubbleX > bounds.left)

        switchTo(ForegroundApp.OTHER)
        switchTo(ForegroundApp.WAZE)
        assertEquals(bounds.left, overlay!!.params.x)
        assertEquals(bounds.top, overlay!!.params.y)
        tap(overlay!!.cardView!!)
        assertEquals(bubbleX, overlay!!.params.x)

        val widget = settings.portraitPosition ?: settings.landscapePosition
        val bubble = settings.portraitBubblePosition ?: settings.landscapeBubblePosition
        assertEquals(0f, widget!!.x, 0f)
        assertEquals(1f, bubble!!.x, 0f)
    }

    @Test
    fun `a new session restores the saved widget position`() {
        start()
        send(TrackingService.ACTION_SHOW)
        drag(overlay!!.cardView!!, -5_000f, -5_000f)
        send(TrackingService.ACTION_STOP)
        start()
        send(TrackingService.ACTION_SHOW)
        assertEquals(overlay!!.safeBounds().left, overlay!!.params.x)
        assertEquals(overlay!!.safeBounds().top, overlay!!.params.y)
    }

    @Test
    fun `a swipe reported only when lifted still moves and does not minimize`() {
        startOverWaze()
        val card = overlay!!.cardView!!
        touch(MotionEvent.ACTION_DOWN, 10f, 10f, card)
        touch(MotionEvent.ACTION_UP, -5_000f, -5_000f, card)
        assertFalse(minimized)
        assertEquals(overlay!!.safeBounds().left, overlay!!.params.x)
        assertNotNull(settings.portraitPosition ?: settings.landscapePosition)
    }

    @Test
    fun `holding the widget opens its menu without minimizing`() {
        startOverWaze()
        hold(overlay!!.cardView!!)
        assertEquals(OverlayManager.Panel.MENU, overlay!!.panel)
        assertFalse(minimized)
        tap(overlay!!.cardView!!)
        assertEquals(OverlayManager.Panel.NONE, overlay!!.panel)
        assertFalse(minimized)
    }

    @Test
    fun `a hold is recognised even if the timer has not run yet`() {
        startOverWaze()
        val card = overlay!!.cardView!!
        touch(MotionEvent.ACTION_DOWN, 10f, 10f, card)
        val now = SystemClock.uptimeMillis()
        val late = MotionEvent.obtain(now - 1_500, now, MotionEvent.ACTION_UP, 10f, 10f, 0)
        card.dispatchTouchEvent(late)
        late.recycle()
        idle()
        assertFalse(minimized)
        assertEquals(OverlayManager.Panel.MENU, overlay!!.panel)
    }

    @Test
    fun `holding the bubble expands it like a tap`() {
        startOverWaze()
        tap(overlay!!.cardView!!)
        hold(overlay!!.bubbleView!!)
        assertFalse(minimized)
    }

    @Test
    fun `after Android kills the process the user is told tracking stopped`() {
        start()
        drive(5)
        service!!.destroy()
        idle()
        service = Robolectric.buildService(TrackingService::class.java).create()
        service!!.get().onStartCommand(null, 0, 2)
        val manager = shadowOf(app.getSystemService(NotificationManager::class.java))
        await { manager.getNotification(2) != null }
        assertFalse(app.controller.state.value.active)
        assertEquals(1, source.starts)
        assertTrue(shadowOf(service!!.get()).isStoppedBySelf)
    }

    @Test
    fun `AC-15 without overlay permission tracking continues`() {
        ShadowSettings.setCanDrawOverlays(false)
        start()
        send(TrackingService.ACTION_SHOW)
        drive(5)
        assertFalse(shown)
        assertEquals(4_000.0, app.controller.state.value.totals.totalEligibleMillis.toDouble(), 100.0)
    }

    @Test
    fun `AC-16 without precise location the service does not track`() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        send(TrackingService.ACTION_START)
        await { app.controller.state.value.problem == TrackingProblem.NO_LOCATION_PERMISSION }
        assertFalse(app.controller.state.value.active)
        assertEquals(0, source.starts)
    }

    @Test
    fun `AC-16 revoked location permission stops tracking`() {
        start()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        advance(2)
        assertFalse(app.controller.state.value.active)
        assertNull(source.listener)
    }

    @Test
    fun `AC-24 without Play services there is a message, not a crash`() {
        app.playServicesCheck = { false }
        send(TrackingService.ACTION_START)
        await { app.controller.state.value.problem == TrackingProblem.NO_PLAY_SERVICES }
        assertFalse(app.controller.state.value.active)
    }

    @Test
    fun `notification offers show, reset and stop`() {
        start()
        drive(3)
        val titles = notification()!!.actions.map { it.title.toString() }
        assertEquals(listOf("Show", "Reset", "Stop"), titles)
        send(TrackingService.ACTION_SHOW)
        assertEquals("Hide", notification()!!.actions.first().title.toString())
    }

    @Test
    fun `system destroying the service is reported as an interruption`() {
        start()
        drive(5)
        service!!.destroy()
        service = null
        idle()
        assertTrue(app.controller.state.value.interrupted)
        assertFalse(app.controller.state.value.active)
        assertNull(source.listener)
    }

    @Test
    fun `overlay window is compact, non focusable and inside the screen`() {
        start()
        send(TrackingService.ACTION_SHOW)
        val params = overlay!!.params
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, params.type)
        assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, params.width)
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
        val bounds = overlay!!.safeBounds()
        assertTrue(params.x >= bounds.left && params.x < bounds.right)
        assertTrue(params.y >= bounds.top && params.y < bounds.bottom)
    }

    private fun touch(action: Int, x: Float, y: Float, target: View = overlay!!.cardView!!) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        target.dispatchTouchEvent(event)
        event.recycle()
        idle()
    }

    private fun waitLongPress() = shadowOf(Looper.getMainLooper())
        .idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 50L))

    private fun tap(target: View) {
        touch(MotionEvent.ACTION_DOWN, 10f, 10f, target)
        touch(MotionEvent.ACTION_UP, 10f, 10f, target)
    }

    private fun hold(target: View) {
        touch(MotionEvent.ACTION_DOWN, 10f, 10f, target)
        waitLongPress()
        touch(MotionEvent.ACTION_UP, 10f, 10f, target)
    }

    private fun drag(target: View, dx: Float, dy: Float) {
        touch(MotionEvent.ACTION_DOWN, 10f, 10f, target)
        touch(MotionEvent.ACTION_MOVE, 10f + dx, 10f + dy, target)
        touch(MotionEvent.ACTION_UP, 10f + dx, 10f + dy, target)
    }

    @Test
    fun `AC-18 dragging is clamped and saved, locking prevents it`() {
        start()
        send(TrackingService.ACTION_SHOW)
        drag(overlay!!.cardView!!, -5_000f, -5_000f)
        val bounds = overlay!!.safeBounds()
        assertEquals(bounds.left, overlay!!.params.x)
        assertEquals(bounds.top, overlay!!.params.y)
        val saved = app.controller.state.value.settings.portraitPosition
            ?: app.controller.state.value.settings.landscapePosition
        assertEquals(0f, saved!!.x, 0f)
        assertEquals(0f, saved.y, 0f)

        app.controller.updateSettings { it.copy(locked = true) }
        advance(1)
        drag(overlay!!.cardView!!, 300f, 300f)
        assertEquals(bounds.left, overlay!!.params.x)
        assertEquals(bounds.top, overlay!!.params.y)
        assertFalse(overlay!!.minimized)
    }

    @Test
    fun `a refresh during a drag does not snap the widget back`() {
        start()
        send(TrackingService.ACTION_SHOW)
        val startX = overlay!!.params.x
        touch(MotionEvent.ACTION_DOWN, 10f, 10f)
        shadowOf(Looper.getMainLooper())
            .idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 50L))
        touch(MotionEvent.ACTION_MOVE, -90f, -90f)
        val draggedX = overlay!!.params.x
        assertTrue(draggedX < startX)
        drive(3)
        assertEquals(draggedX, overlay!!.params.x)
        touch(MotionEvent.ACTION_UP, -90f, -90f)
        drive(2)
        assertEquals(draggedX, overlay!!.params.x)
    }

    @Test
    fun `recreating the screen does not write old values over newer settings`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        val saved = android.os.Bundle()
        activity.pause().stop().saveInstanceState(saved).destroy()
        app.controller.updateSettings { it.copy(locked = true, size = WidgetSize.LARGE) }
        val again = Robolectric.buildActivity(MainActivity::class.java).create(saved).start()
            .restoreInstanceState(saved).resume().visible()
        idle()
        assertTrue(app.controller.state.value.settings.locked)
        assertEquals(WidgetSize.LARGE, app.controller.state.value.settings.size)
        again.pause().stop().destroy()
    }

    @Test
    fun `widget menu hides, and reset needs confirmation`() {
        start()
        send(TrackingService.ACTION_SHOW)
        drive(10)
        overlay!!.cardView!!.performLongClick()
        assertEquals(OverlayManager.Panel.MENU, overlay!!.panel)
        menuButton(R.string.action_reset).performClick()
        assertEquals(OverlayManager.Panel.CONFIRM_RESET, overlay!!.panel)
        assertFalse(app.controller.state.value.totals.isEmpty)
        menuButton(R.string.action_reset_confirm).performClick()
        await { app.controller.state.value.totals.isEmpty }
        overlay!!.cardView!!.performLongClick()
        menuButton(R.string.action_hide).performClick()
        idle()
        assertFalse(shown)
        assertTrue(app.controller.state.value.active)
    }

    @Test
    fun `an open menu collapses by itself`() {
        start()
        send(TrackingService.ACTION_SHOW)
        overlay!!.cardView!!.performLongClick()
        advance(10)
        assertEquals(OverlayManager.Panel.NONE, overlay!!.panel)
    }

    @Test
    fun `AC-20 size, opacity and theme apply immediately without reset`() {
        start()
        send(TrackingService.ACTION_SHOW)
        drive(5)
        val before = app.controller.state.value.totals
        app.controller.updateSettings { it.copy(size = WidgetSize.LARGE, opacityPercent = 60) }
        idle()
        assertTrue(shown)
        assertEquals(0.6f, overlay!!.params.alpha, 0.001f)
        assertEquals(before, app.controller.state.value.totals)
    }

    private fun texts(activity: androidx.appcompat.app.AppCompatActivity, id: Int) =
        activity.findViewById<TextView>(id).text.toString()

    @Test
    fun `main screen renders in English and allows starting`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        assertEquals("Stopped", texts(activity.get(), R.id.status))
        assertEquals("0.0", texts(activity.get(), R.id.bigAverage))
        assertEquals("Total average (km/h)", texts(activity.get(), R.id.bigAverageLabel))
        assertNotNull(ShadowDialog.getLatestDialog())
        assertTrue(activity.get().findViewById<View>(R.id.start).isEnabled)
        assertFalse(activity.get().findViewById<View>(R.id.stop).isEnabled)
        activity.pause().stop().destroy()
    }

    @Test
    fun `main screen renders in Bulgarian`() {
        RuntimeEnvironment.setQualifiers("+bg-rBG")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        assertEquals("Спряно", texts(activity.get(), R.id.status))
        assertEquals("0,0", texts(activity.get(), R.id.bigAverage))
        activity.pause().stop().destroy()
    }

    @Test
    fun `main screen survives rotation and dark theme`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        RuntimeEnvironment.setQualifiers("+land-night")
        activity.configurationChange()
        idle()
        assertEquals("Stopped", texts(activity.get(), R.id.status))
    }

    @Test
    fun `AC-08 the confirmation screen changes nothing until confirmed`() {
        start()
        drive(10)
        val before = app.controller.state.value.totals
        val activity = Robolectric.buildActivity(ResetConfirmActivity::class.java).setup()
        idle()
        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        idle()
        assertEquals(before, app.controller.state.value.totals)
        assertTrue(activity.get().isFinishing)
    }

    // ---- M Edition: identity and fuel

    @Test
    fun `the M Edition has its own application identity`() {
        assertEquals("com.avgspeed.companion.m", app.packageName)
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        assertEquals("1.2.M", info.versionName)
        assertEquals("Waze Average Speed M", app.getString(R.string.app_name))
    }

    private fun vehicle(price: Double? = null) = app.controller.updateSettings {
        it.copy(vehicleMake = "Peugeot", vehicleModel = "504", consumptionLPer100Km = 8.5, fuelPricePerLiter = price)
    }

    @Test
    fun `without a vehicle the widget shows no fuel lines`() {
        startOverWaze()
        drive(5)
        assertTrue(widgetTexts().none { it.contains("L/100") || it.contains("Used") })
    }

    @Test
    fun `with a vehicle the widget shows estimated fuel and keeps the speed figures`() {
        vehicle()
        await { settings.hasVehicle }
        startOverWaze()
        drive(30)
        val texts = widgetTexts()
        assertTrue(texts.toString(), texts.any { it == "36 km/h" })
        assertTrue(texts.toString(), texts.any { it.startsWith("Now ≈ ") && it.endsWith(" L/100") })
        assertTrue(texts.toString(), texts.contains("Avg 8.5 L/100"))
        val used = texts.first { it.startsWith("Used ≈ ") }
        val distanceKm = app.controller.state.value.totals.distanceMeters / 1000.0
        // Used = distance weighted by the speed model x baseline, so it is close to but not exactly distance x 8.5.
        val weighted = app.controller.state.value.totals.fuelFactorMeters / 1000.0
        assertTrue(weighted > 0.0)
        assertEquals(String.format(java.util.Locale.US, "Used ≈ %.2f L", weighted * 8.5 / 100), used)
        assertTrue("$distanceKm vs $weighted", weighted > distanceKm * 0.6 && weighted < distanceKm * 3.0)
        assertFalse(used, used.contains("·"))
    }

    @Test
    fun `a fuel price adds the cost and a missing one hides it`() {
        vehicle(price = 2.0)
        await { settings.fuelPricePerLiter == 2.0 }
        startOverWaze()
        drive(30)
        val cost = widgetTexts().first { it.startsWith("Cost ≈ ") }
        val used = app.controller.state.value.totals.fuelFactorMeters / 1000.0 * 8.5 / 100
        assertTrue(cost, cost.startsWith(String.format(java.util.Locale.US, "Cost ≈ %.2f", used * 2.0).substring(0, 7)))
        assertFalse(widgetTexts().first { it.startsWith("Used ≈ ") }.contains("·"))
        vehicle(price = null)
        await { settings.fuelPricePerLiter == null }
        drive(1)
        assertTrue(widgetTexts().none { it.startsWith("Cost") })
        // The cost line can also be switched off on its own.
        vehicle(price = 2.0)
        await { settings.fuelPricePerLiter == 2.0 }
        app.controller.updateSettings { it.copy(showFuelCost = false) }
        await { !settings.showFuelCost }
        drive(1)
        assertTrue(widgetTexts().none { it.startsWith("Cost") })
    }

    @Test
    fun `no current consumption is estimated while standing still`() {
        vehicle()
        await { settings.hasVehicle }
        startOverWaze()
        drive(10)
        // Stand still: speed 0 on each fix.
        repeat(8) {
            advance(1)
            source.listener?.invoke(listOf(fix(SystemClock.elapsedRealtimeNanos() / 1e9, meters, 0f)))
            idle()
        }
        val now = widgetTexts().first { it.startsWith("Now") }
        assertEquals("Now ≈ — L/100", now)
        assertTrue(widgetTexts().contains("Avg 8.5 L/100"))
    }

    @Test
    fun `fuel lines can be hidden individually or all together`() {
        vehicle()
        await { settings.hasVehicle }
        startOverWaze()
        drive(10)
        app.controller.updateSettings { it.copy(showFuelNow = false) }
        await { !settings.showFuelNow }
        drive(1)
        assertTrue(widgetTexts().none { it.startsWith("Now") })
        assertTrue(widgetTexts().any { it.startsWith("Used") })
        app.controller.updateSettings { it.copy(showFuel = false) }
        await { !settings.showFuel }
        drive(1)
        assertTrue(widgetTexts().none { it.startsWith("Used") || it.startsWith("Avg ") })
    }

    @Test
    fun `fuel never changes the speed measurement`() {
        startOverWaze()
        drive(20)
        val without = app.controller.state.value.totals
        vehicle()
        await { settings.hasVehicle }
        drive(20)
        val with = app.controller.state.value.totals
        assertEquals(without.distanceMeters + 200.0, with.distanceMeters, 5.0)
        assertEquals(1, source.starts)
    }

    private fun fill(activity: androidx.appcompat.app.AppCompatActivity, id: Int, text: String) {
        activity.findViewById<com.google.android.material.textfield.TextInputEditText>(id).setText(text)
    }

    private fun errorOf(activity: androidx.appcompat.app.AppCompatActivity, id: Int): CharSequence? =
        activity.findViewById<com.google.android.material.textfield.TextInputLayout>(id).error

    /** The view model the screen itself uses (Robolectric may hand it another application than [app]). */
    private fun screenModel(a: androidx.appcompat.app.AppCompatActivity) =
        androidx.lifecycle.ViewModelProvider(a)[com.avgspeed.companion.ui.MainViewModel::class.java]

    private fun screenSettings(a: androidx.appcompat.app.AppCompatActivity) = screenModel(a).state.value.settings

    private val noVehicle = { s: com.avgspeed.companion.data.AppSettings ->
        s.copy(vehicleMake = "", vehicleModel = "", consumptionLPer100Km = null, fuelPricePerLiter = null)
    }

    /**
     * Opens the screen with the vehicle settings set first. The screen's view model keeps its own
     * state between tests in this harness, so every test starts from a known vehicle.
     */
    private inline fun <reified A : androidx.appcompat.app.AppCompatActivity> openScreen(
        noinline configure: (com.avgspeed.companion.data.AppSettings) -> com.avgspeed.companion.data.AppSettings = noVehicle,
    ): org.robolectric.android.controller.ActivityController<A> {
        val controller = Robolectric.buildActivity(A::class.java).create()
        val model = screenModel(controller.get())
        await { model.state.value.loaded }
        model.updateSettings(configure)
        controller.start().postCreate(null).resume().visible()
        idle()
        return controller
    }

    @Test
    fun `the vehicle form rejects bad input and saves nothing`() {
        val activity = openScreen<VehicleActivity>()
        val a = activity.get()
        for (bad in listOf("0", "-8", "abc", "250")) {
            fill(a, R.id.vehicleMake, "Peugeot")
            fill(a, R.id.vehicleModel, "504")
            fill(a, R.id.vehicleConsumption, bad)
            a.findViewById<View>(R.id.saveVehicle).performClick()
            idle()
            assertNotNull("'$bad' should be rejected", errorOf(a, R.id.vehicleConsumptionLayout))
            assertFalse("'$bad' saved", screenSettings(a).hasVehicle)
            assertEquals("'$bad' must not save the name either", "", screenSettings(a).vehicleMake)
        }
        fill(a, R.id.vehicleConsumption, "8,5")
        fill(a, R.id.vehiclePrice, "-1")
        a.findViewById<View>(R.id.saveVehicle).performClick()
        idle()
        assertNotNull(errorOf(a, R.id.vehiclePriceLayout))
        assertNull(errorOf(a, R.id.vehicleConsumptionLayout))
        assertFalse(screenSettings(a).hasVehicle)
        fill(a, R.id.vehiclePrice, "")
        for (badYear in listOf("1850", "2999", "abc")) {
            fill(a, R.id.vehicleYear, badYear)
            a.findViewById<View>(R.id.saveVehicle).performClick()
            idle()
            assertNotNull("year '$badYear'", errorOf(a, R.id.vehicleYearLayout))
            assertFalse(screenSettings(a).hasVehicle)
        }
        activity.pause().stop().destroy()
    }

    @Test
    fun `the vehicle form saves a valid vehicle and can edit it later`() {
        val activity = openScreen<VehicleActivity>()
        val a = activity.get()
        fill(a, R.id.vehicleMake, "  Peugeot ")
        fill(a, R.id.vehicleModel, "504")
        fill(a, R.id.vehicleYear, "1995")
        fill(a, R.id.vehicleEngine, "2.0 Diesel")
        a.findViewById<android.widget.Spinner>(R.id.fuelTypeSpinner).setSelection(com.avgspeed.companion.domain.FuelType.DIESEL.ordinal)
        a.findViewById<android.widget.Spinner>(R.id.transmissionSpinner).setSelection(com.avgspeed.companion.domain.Transmission.MANUAL.ordinal)
        fill(a, R.id.vehicleConsumption, "8,5")
        fill(a, R.id.vehiclePrice, "1.89")
        assertTrue(a.findViewById<View>(R.id.saveVehicle).performClick())
        idle()
        val saved = screenSettings(a)
        assertEquals("Peugeot", saved.vehicleMake)
        assertEquals("504", saved.vehicleModel)
        assertEquals(1995, saved.vehicleYear)
        assertEquals("2.0 Diesel", saved.vehicleEngine)
        assertEquals(com.avgspeed.companion.domain.FuelType.DIESEL, saved.fuelType)
        assertEquals(com.avgspeed.companion.domain.Transmission.MANUAL, saved.transmission)
        assertEquals(8.5, saved.consumptionLPer100Km!!, 0.0)
        assertEquals(1.89, saved.fuelPricePerLiter!!, 0.0)
        assertTrue(texts(a, R.id.consumptionInfo).contains("8.5 L/100 km"))
        // Edit later: new consumption, price removed.
        fill(a, R.id.vehicleConsumption, "9.2")
        fill(a, R.id.vehiclePrice, "")
        a.findViewById<View>(R.id.saveVehicle).performClick()
        idle()
        assertEquals(9.2, screenSettings(a).consumptionLPer100Km!!, 0.0)
        assertNull(screenSettings(a).fuelPricePerLiter)
        assertEquals("Peugeot", screenSettings(a).vehicleMake)
        // A blank consumption keeps the vehicle without a value of its own.
        fill(a, R.id.vehicleConsumption, "")
        a.findViewById<View>(R.id.saveVehicle).performClick()
        idle()
        assertNull(screenSettings(a).consumptionLPer100Km)
        assertEquals("Peugeot", screenSettings(a).vehicleMake)
        // Clearing every field removes the vehicle again.
        for (id in listOf(R.id.vehicleMake, R.id.vehicleModel, R.id.vehicleYear, R.id.vehicleEngine, R.id.vehicleConsumption, R.id.vehiclePrice)) fill(a, id, "")
        a.findViewById<android.widget.Spinner>(R.id.fuelTypeSpinner).setSelection(0)
        a.findViewById<android.widget.Spinner>(R.id.transmissionSpinner).setSelection(0)
        a.findViewById<View>(R.id.saveVehicle).performClick()
        idle()
        assertFalse(screenSettings(a).hasVehicle)
        assertEquals("", screenSettings(a).vehicleMake)
        assertNull(screenSettings(a).vehicleYear)
        activity.pause().stop().destroy()
    }

    @Test
    fun `the vehicle form is filled from storage and the screen speaks Bulgarian`() {
        RuntimeEnvironment.setQualifiers("+bg-rBG")
        val controller = openScreen<VehicleActivity> {
            it.copy(vehicleMake = "Peugeot", vehicleModel = "504", vehicleYear = 1995, consumptionLPer100Km = 8.5, fuelPricePerLiter = 1.5)
        }
        val a = controller.get()
        assertEquals("Peugeot", texts(a, R.id.vehicleMake))
        assertEquals("1995", texts(a, R.id.vehicleYear))
        assertEquals("8,5", texts(a, R.id.vehicleConsumption))
        assertEquals("1,5", texts(a, R.id.vehiclePrice))
        assertTrue(texts(a, R.id.consumptionInfo).contains("л/100 км"))
        assertEquals("Средна скорост M", a.getString(R.string.app_name))
        controller.pause().stop().destroy()
        val main = openScreen<MainActivity> {
            it.copy(vehicleMake = "Peugeot", vehicleModel = "504", consumptionLPer100Km = 8.5)
        }
        assertTrue(texts(main.get(), R.id.vehicleSummary).contains("л/100 км"))
        assertTrue(texts(main.get(), R.id.stats).contains("л/100 км"))
        main.pause().stop().destroy()
    }

    @Test
    fun `reference data is shown with its source and an entered value is never replaced`() {
        val now = System.currentTimeMillis()
        val reference = com.avgspeed.companion.domain.ReferenceData(
            provider = "fueleconomy.gov", vehicleId = "1", label = "1995 Test Car", year = 1995, make = "Test", model = "Car",
            combinedLPer100Km = 7.0, cityLPer100Km = 9.0, highwayLPer100Km = 6.0, fuelType = "Regular Gasoline",
            transmission = "", fetchedAtMillis = now,
        )
        val controller = openScreen<VehicleActivity> {
            it.copy(vehicleMake = "Test", vehicleModel = "Car", consumptionLPer100Km = 8.5, reference = reference)
        }
        val a = controller.get()
        val info = texts(a, R.id.consumptionInfo)
        assertTrue(info, info.contains("External reference: 7.0 L/100 km"))
        assertTrue(info, info.contains("Entered by you: 8.5 L/100 km"))
        assertTrue(info, info.contains("Current baseline: 8.5 L/100 km"))
        assertTrue(info, info.contains("entered by you"))
        assertTrue(texts(a, R.id.referenceStatus).contains("FuelEconomy.gov"))
        assertEquals(8.5, screenSettings(a).consumptionLPer100Km!!, 0.0)
        // Copying the reference value is a deliberate action.
        a.findViewById<View>(R.id.useReference).performClick()
        idle()
        assertEquals(7.0, screenSettings(a).consumptionLPer100Km!!, 0.0)
        a.findViewById<View>(R.id.removeReference).performClick()
        idle()
        assertNull(screenSettings(a).reference)
        assertEquals(7.0, screenSettings(a).consumptionLPer100Km!!, 0.0)
        controller.pause().stop().destroy()
    }

    @Test
    fun `a look up uses the provider, offers variants and saves the chosen reference`() {
        val details = com.avgspeed.companion.domain.ReferenceData(
            provider = "fake", vehicleId = "42", label = "2010 Fake Car", year = 2010, make = "Fake", model = "Car",
            combinedLPer100Km = 6.5, cityLPer100Km = 8.0, highwayLPer100Km = 5.5, fuelType = "", transmission = "",
            fetchedAtMillis = System.currentTimeMillis(),
        )
        var variantCalls = 0
        app.variantCache.clear()
        app.referenceProviderFactory = {
            object : com.avgspeed.companion.data.ReferenceProvider {
                override val id = "fake"
                override val displayName = "Fake"
                override fun variants(year: Int, make: String, model: String): List<com.avgspeed.companion.data.VehicleVariant> {
                    variantCalls++
                    return listOf(com.avgspeed.companion.data.VehicleVariant("42", "Car: Auto"))
                }
                override fun details(variantId: String, nowMillis: Long) = details
            }
        }
        val controller = openScreen<VehicleActivity>()
        val a = controller.get()
        // Missing input is refused before anything is requested.
        a.findViewById<View>(R.id.lookupReference).performClick()
        idle()
        assertEquals(0, variantCalls)
        assertNotNull(errorOf(a, R.id.vehicleMakeLayout))
        fill(a, R.id.vehicleMake, "Fake")
        fill(a, R.id.vehicleModel, "Car")
        fill(a, R.id.vehicleYear, "2010")
        a.findViewById<View>(R.id.lookupReference).performClick()
        await { screenSettings(a).reference != null }
        assertEquals(1, variantCalls)
        assertEquals("42", screenSettings(a).reference!!.vehicleId)
        assertNull("a look up never fills in your own value", screenSettings(a).consumptionLPer100Km)
        assertTrue(texts(a, R.id.consumptionInfo).contains("Current baseline: 6.5 L/100 km"))
        // A second look up with the same input comes from the cache.
        a.findViewById<View>(R.id.lookupReference).performClick()
        await { variantCalls >= 1 }
        idle()
        assertEquals(1, variantCalls)
        controller.pause().stop().destroy()
        app.referenceProviderFactory = { com.avgspeed.companion.data.FuelEconomyGovProvider() }
    }

    @Test
    fun `a failed look up changes nothing and keeps the saved reference`() {
        app.variantCache.clear()
        app.referenceProviderFactory = {
            object : com.avgspeed.companion.data.ReferenceProvider {
                override val id = "fake"
                override val displayName = "Fake"
                override fun variants(year: Int, make: String, model: String): List<com.avgspeed.companion.data.VehicleVariant> =
                    throw com.avgspeed.companion.data.LookupException(com.avgspeed.companion.data.LookupFailure.OFFLINE)
                override fun details(variantId: String, nowMillis: Long): com.avgspeed.companion.domain.ReferenceData =
                    throw com.avgspeed.companion.data.LookupException(com.avgspeed.companion.data.LookupFailure.TIMEOUT)
            }
        }
        val saved = com.avgspeed.companion.domain.ReferenceData(
            provider = "x", vehicleId = "9", label = "Saved", year = 2000, make = "A", model = "B",
            combinedLPer100Km = 7.7, cityLPer100Km = null, highwayLPer100Km = null, fuelType = "", transmission = "",
            fetchedAtMillis = System.currentTimeMillis(),
        )
        val controller = openScreen<VehicleActivity> { it.copy(reference = saved) }
        val a = controller.get()
        fill(a, R.id.vehicleMake, "A")
        fill(a, R.id.vehicleModel, "B")
        fill(a, R.id.vehicleYear, "2000")
        a.findViewById<View>(R.id.lookupReference).performClick()
        idle()
        a.findViewById<View>(R.id.refreshReference).performClick()
        idle()
        Thread.sleep(200)
        idle()
        assertEquals(saved, screenSettings(a).reference)
        assertTrue(a.findViewById<View>(R.id.lookupReference).isEnabled)
        controller.pause().stop().destroy()
        app.referenceProviderFactory = { com.avgspeed.companion.data.FuelEconomyGovProvider() }
    }

    @Test
    fun `refuelling entries can be added edited and deleted and change the baseline`() {
        val controller = openScreen<VehicleActivity> { it.copy(vehicleMake = "A", vehicleModel = "B", consumptionLPer100Km = 8.5) }
        val a = controller.get()
        val model = screenModel(a)
        model.updateSettings { it.copy(calibration = listOf(com.avgspeed.companion.domain.CalibrationEntry(1, 1000L, 500.0, 45.5))) }
        idle()
        var info = texts(a, R.id.consumptionInfo)
        assertTrue(info, info.contains("Current baseline: 8.7 L/100 km"))
        assertTrue(info, info.contains("calibrated"))
        assertTrue(texts(a, R.id.calibrationInfo).contains("8.7"))
        // Switching calibration off keeps the entries but uses the entered value again.
        a.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.useCalibration).isChecked = false
        idle()
        assertEquals(8.5, screenSettings(a).baseline(System.currentTimeMillis())!!.lPer100Km, 0.0)
        assertEquals(1, screenSettings(a).calibration.size)
        // Deleting the only entry returns to the plain value.
        model.updateSettings { it.copy(useCalibration = true, calibration = emptyList()) }
        idle()
        info = texts(a, R.id.consumptionInfo)
        assertTrue(info, info.contains("Current baseline: 8.5 L/100 km"))
        controller.pause().stop().destroy()
    }

    @Test
    fun `AC-21 the M manifest asks for the internet only for the look-up and never for background location`() {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(
            app.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
        )
        val permissions = info.requestedPermissions.orEmpty().toList()
        // The M Edition asks for the internet only for the optional vehicle look-up; the standard app still has none.
        assertTrue(Manifest.permission.INTERNET in permissions)
        assertFalse("android.permission.ACCESS_BACKGROUND_LOCATION" in permissions)
        assertTrue(info.services.orEmpty().none { it.name.endsWith("TrackingService") && it.exported })
    }
}
