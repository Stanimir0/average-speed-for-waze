package com.avgspeed.companion.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.avgspeed.companion.R
import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.ThemeChoice
import com.avgspeed.companion.data.WidgetSize
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.domain.Bounds
import com.avgspeed.companion.domain.GestureResult
import com.avgspeed.companion.domain.OverlayGeometry
import com.avgspeed.companion.domain.TouchGesture
import com.avgspeed.companion.tracking.TrackingUiState
import com.avgspeed.companion.ui.Formats

/**
 * The compact floating window, shown either as the full widget or minimized to a bubble. It only
 * covers its own bounds, never takes focus and lets every touch outside it reach the app
 * underneath. Main thread only; show and hide are idempotent.
 */
class OverlayManager(private val serviceContext: Context, private val listener: Listener) {

    interface Listener {
        fun onHide()
        fun onResetConfirmed()
        fun onSettingsRequested()
        fun onSettingsChanged(transform: (AppSettings) -> AppSettings)
    }

    enum class Panel { NONE, MENU, CONFIRM_RESET }

    private val windowContext: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val display = serviceContext.getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        serviceContext.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else {
        serviceContext
    }
    private val windowManager = windowContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val collapse = Runnable { setPanel(Panel.NONE) }

    private var root: LinearLayout? = null
    private var state = TrackingUiState()
    private var builtFor: Any? = null
    var panel = Panel.NONE
        private set

    /** Survives [hide], so that a locked screen does not undo it; [expand] clears it. */
    var minimized = false
        private set

    /** The pending long press, so that removing the window also cancels it. */
    private var pendingHold: Runnable? = null

    /** While true, refreshes must not move the window back to its saved position. */
    private var dragging = false

    private lateinit var title: TextView
    private lateinit var value: TextView
    private lateinit var unit: TextView
    private lateinit var indicator: TextView
    private lateinit var fuelSpeed: TextView
    private lateinit var fuelNow: TextView
    private lateinit var fuelAverage: TextView
    private lateinit var fuelUsed: TextView
    private lateinit var fuelCost: TextView
    private lateinit var card: LinearLayout
    private lateinit var panelView: LinearLayout
    private lateinit var bubble: ImageView

    val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Coordinates are physical screen pixels; the safe area is applied by clamping.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    val isShown get() = root != null

    val rootView: View? get() = root

    /** The tappable and draggable part of the widget. */
    val cardView: View? get() = if (root == null) null else card

    /** The minimized icon; visible only while [minimized]. */
    val bubbleView: View? get() = if (root == null) null else bubble

    val panelContainer: LinearLayout? get() = if (root == null) null else panelView

    /** Attaches the widget if needed and renders [newState]. */
    fun show(newState: TrackingUiState) {
        state = newState
        if (root != null && appearanceKey() != builtFor) detach()
        val existing = root
        if (existing == null) {
            val view = build()
            builtFor = appearanceKey()
            render()
            position(view)
            try {
                windowManager.addView(view, params)
                root = view
            } catch (e: RuntimeException) {
                // Permission revoked or blocked by the system.
                root = null
            }
        } else {
            val before = measure(existing)
            val alphaChanged = render()
            val resized = measure(existing) != before
            val savedPositionMoved = !dragging && position(existing)
            if (alphaChanged || resized || savedPositionMoved) update(existing)
        }
    }

    fun hide() = detach()

    /** Back to the full widget, the state every new visit to Waze starts in. */
    fun expand() = setMinimized(false)

    fun setMinimized(value: Boolean) {
        if (minimized == value) return
        setPanel(Panel.NONE)
        minimized = value
        val view = root ?: return
        applyShape(view)
        position(view)
        update(view)
    }

    private fun applyShape(view: LinearLayout) {
        card.visibility = if (minimized) View.GONE else View.VISIBLE
        panelView.visibility = card.visibility
        bubble.visibility = if (minimized) View.VISIBLE else View.GONE
        view.background = GradientDrawable().apply {
            if (minimized) shape = GradientDrawable.OVAL else cornerRadius = dp(14f).toFloat()
            setColor(backgroundColor)
            setStroke(dp(1f), foregroundColor and 0x40FFFFFF)
        }
    }

    fun onConfigurationChanged() {
        val wasShown = isShown
        detach()
        if (wasShown) show(state)
    }

    private fun detach() {
        handler.removeCallbacks(collapse)
        cancelHold()
        panel = Panel.NONE
        dragging = false
        val view = root ?: return
        root = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            // Already detached by the system.
        }
    }

    private fun appearanceKey() = listOf(state.settings.size, state.settings.theme, isDark(), locale())

    private fun locale() = strings().resources.configuration.locales[0]

    /** Strings follow the per-app language on every API level. */
    private fun strings(): Context = ContextCompat.getContextForLanguage(serviceContext)

    private fun isDark() = when (state.settings.theme) {
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
        ThemeChoice.SYSTEM -> serviceContext.applicationContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    private fun dp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, windowContext.resources.displayMetrics).toInt()

    private val foregroundColor get() = if (isDark()) 0xFFFFFFFF.toInt() else 0xFF111111.toInt()
    private val backgroundColor get() = if (isDark()) 0xFF1D2127.toInt() else 0xFFFFFFFF.toInt()
    private val accentColor get() = if (isDark()) 0xFFFFCC66.toInt() else 0xFF8A4B00.toInt()

    private fun label(sizeSp: Float) = TextView(windowContext).apply {
        textSize = sizeSp
        setTextColor(foregroundColor)
        gravity = Gravity.CENTER
        includeFontPadding = false
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun build(): LinearLayout {
        val scale = when (state.settings.size) {
            WidgetSize.SMALL -> 0.8f
            WidgetSize.MEDIUM -> 1f
            WidgetSize.LARGE -> 1.35f
        }
        title = label(11f * scale)
        value = label(32f * scale).apply { setTypeface(typeface, Typeface.BOLD) }
        unit = label(11f * scale)
        indicator = label(11f * scale).apply { setTextColor(accentColor) }
        // Smaller than the main figures so that the widget stays compact.
        fuelSpeed = label(10.5f * scale)
        fuelNow = label(10.5f * scale)
        fuelAverage = label(10.5f * scale)
        fuelUsed = label(10.5f * scale)
        fuelCost = label(10.5f * scale)
        panelView = LinearLayout(windowContext).apply { orientation = LinearLayout.VERTICAL }

        card = LinearLayout(windowContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(96f * scale)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            addView(title)
            addView(value)
            addView(unit)
            addView(indicator)
            for (line in listOf(fuelSpeed, fuelNow, fuelAverage, fuelUsed, fuelCost)) addView(line)
            isClickable = true
            // A tap closes an open menu, otherwise it minimizes.
            setOnClickListener { if (panel == Panel.NONE) setMinimized(true) else setPanel(Panel.NONE) }
            setOnLongClickListener { setPanel(Panel.MENU); true }
            setOnTouchListener(DragListener())
        }
        // At least 48dp: it has to be hit by a finger in a car.
        val bubbleSize = dp(maxOf(48f, 52f * scale))
        bubble = ImageView(windowContext).apply {
            setImageResource(R.drawable.ic_speed)
            setColorFilter(foregroundColor)
            val inset = bubbleSize / 5
            setPadding(inset, inset, inset, inset)
            isClickable = true
            setOnClickListener { setMinimized(false) }
            setOnTouchListener(DragListener())
        }
        return object : LinearLayout(windowContext) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    setPanel(Panel.NONE)
                    return false
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(card, LinearLayout.LayoutParams(-2, -2))
            addView(panelView, LinearLayout.LayoutParams(-2, -2))
            addView(bubble, LinearLayout.LayoutParams(bubbleSize, bubbleSize))
            applyShape(this)
        }
    }

    /** Returns true if the window parameters changed. */
    private fun render(): Boolean {
        val s = strings()
        val titleId = if (state.settings.mode == AverageMode.TOTAL) {
            R.string.widget_title_total
        } else {
            R.string.widget_title_moving
        }
        title.text = s.getString(titleId)
        value.text = Formats.average(s, state)
        unit.text = s.getString(R.string.unit_kmh)
        val note = Formats.widgetIndicator(s, state)
        indicator.text = note.orEmpty()
        indicator.visibility = if (note == null) View.GONE else View.VISIBLE
        val fuel = if (state.settings.showFuel) Formats.fuel(state) else null
        fun line(view: TextView, enabled: Boolean, text: (Formats.Fuel) -> String?) {
            val content = if (fuel != null && enabled) text(fuel) else null
            val show = content != null
            view.text = content ?: ""
            view.visibility = if (show) View.VISIBLE else View.GONE
        }
        line(fuelSpeed, state.settings.showFuelSpeed) { Formats.fuelSpeed(s, it) }
        line(fuelNow, state.settings.showFuelNow) { Formats.fuelNow(s, it) }
        line(fuelAverage, state.settings.showFuelAverage) { Formats.fuelAverage(s, it) }
        line(fuelUsed, state.settings.showFuelUsed) { Formats.fuelUsed(s, it) }
        line(fuelCost, state.settings.showFuelCost) { Formats.fuelCost(s, it) }
        val fuelText = listOf(fuelSpeed, fuelNow, fuelAverage, fuelUsed, fuelCost).filter { it.isVisible }
            .map { it.text }
        card.contentDescription = (listOfNotNull(title.text, value.text, unit.text, note) + fuelText)
            .joinToString(" ")
        bubble.contentDescription = card.contentDescription
        val alpha = state.settings.opacityPercent / 100f
        val changed = params.alpha != alpha
        params.alpha = alpha
        return changed
    }

    fun setPanel(next: Panel) {
        handler.removeCallbacks(collapse)
        val view = root ?: return
        if (next != Panel.NONE) handler.postDelayed(collapse, MENU_TIMEOUT_MILLIS)
        if (next == panel) return
        panel = next
        panelView.removeAllViews()
        val s = strings()
        when (next) {
            Panel.NONE -> Unit
            Panel.MENU -> {
                button(s.getString(R.string.action_hide)) { setPanel(Panel.NONE); listener.onHide() }
                button(s.getString(R.string.action_reset)) { setPanel(Panel.CONFIRM_RESET) }
                val lockLabel = if (state.settings.locked) R.string.action_unlock else R.string.action_lock
                button(s.getString(lockLabel)) {
                    setPanel(Panel.NONE)
                    listener.onSettingsChanged { it.copy(locked = !it.locked) }
                }
                button(s.getString(R.string.action_settings)) { setPanel(Panel.NONE); listener.onSettingsRequested() }
            }
            Panel.CONFIRM_RESET -> {
                panelView.addView(
                    label(14f).apply {
                        text = s.getString(R.string.reset_question)
                        setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                    },
                )
                button(s.getString(R.string.action_reset_confirm)) { setPanel(Panel.NONE); listener.onResetConfirmed() }
                button(s.getString(android.R.string.cancel)) { setPanel(Panel.NONE) }
            }
        }
        // Keep the enlarged window on screen; the saved position is not changed.
        position(view)
        update(view)
    }

    private fun button(caption: String, onClick: () -> Unit) {
        val button = label(14f).apply {
            text = caption
            minHeight = dp(48f)
            minWidth = dp(120f)
            setPadding(dp(12f), 0, dp(12f), 0)
            isClickable = true
            setOnClickListener { onClick() }
        }
        panelView.addView(button, LinearLayout.LayoutParams(-1, -2))
    }

    private fun update(view: View) {
        if (!view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: IllegalArgumentException) {
            root = null
        }
    }

    private fun measure(view: View): Pair<Int, Int> {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(spec, spec)
        return view.measuredWidth to view.measuredHeight
    }

    private fun isPortrait(): Boolean {
        val size = screenSize()
        return size.y >= size.x
    }

    /** Places the window from the saved normalized position; true if it moved. */
    private fun position(view: View): Boolean {
        val (width, height) = measure(view)
        val bounds = safeBounds()
        val settings = state.settings
        val widget = if (isPortrait()) settings.portraitPosition else settings.landscapePosition
        val ownBubble = if (isPortrait()) settings.portraitBubblePosition else settings.landscapeBubblePosition
        val saved = if (minimized) ownBubble ?: widget else widget
        val (x, y) = if (saved != null) {
            OverlayGeometry.denormalize(saved, width, height, bounds)
        } else {
            OverlayGeometry.defaultPosition(width, height, bounds, dp(8f), dp(120f))
        }
        val moved = x != params.x || y != params.y
        params.x = x
        params.y = y
        return moved
    }

    private fun screenSize(): Point {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            return Point(b.width(), b.height())
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return Point(metrics.widthPixels, metrics.heightPixels)
    }

    fun safeBounds(): Bounds {
        val size = screenSize()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return Bounds(insets.left, insets.top, size.x - insets.right, size.y - insets.bottom)
        }
        // API 26-29: status and navigation bar heights from the framework resources.
        val status = systemDimension("status_bar_height")
        val navigation = systemDimension("navigation_bar_height")
        return if (size.y >= size.x) {
            Bounds(0, status, size.x, size.y - navigation)
        } else {
            Bounds(navigation, status, size.x - navigation, size.y)
        }
    }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemDimension(name: String): Int {
        val resources = windowContext.resources
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id == 0) 0 else resources.getDimensionPixelSize(id)
    }

    private fun cancelHold() {
        pendingHold?.let(handler::removeCallbacks)
        pendingHold = null
    }

    /** A tap clicks, a drag moves, pressing and holding long-clicks. Locking only blocks dragging. */
    private inner class DragListener : View.OnTouchListener {
        private var startX = 0
        private var startY = 0

        // Above the platform slop: a finger in a moving car is never quite still.
        private val gesture = TouchGesture(
            maxOf(ViewConfiguration.get(windowContext).scaledTouchSlop, dp(10f)).toFloat(),
        )

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val window = root ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    dragging = false
                    gesture.down(event.rawX, event.rawY)
                    cancelHold()
                    pendingHold = Runnable {
                        if (gesture.hold()) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }.also { handler.postDelayed(it, ViewConfiguration.getLongPressTimeout().toLong()) }
                }
                MotionEvent.ACTION_MOVE -> follow(window, event)
                MotionEvent.ACTION_UP -> {
                    // The lift can be further on than the last move, or be the only report of it.
                    follow(window, event)
                    cancelHold()
                    // On a busy phone the timer can run late; the touch's own times are exact.
                    if (event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) gesture.hold()
                    when (gesture.up()) {
                        GestureResult.TAP -> view.performClick()
                        // A bubble has no menu, so holding it is just a slow tap.
                        GestureResult.LONG_PRESS -> if (!view.performLongClick()) view.performClick()
                        GestureResult.DRAG_END -> savePosition(window)
                        GestureResult.NONE -> Unit
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelHold()
                    gesture.cancel()
                    dragging = false
                }
            }
            return true
        }

        private fun follow(window: View, event: MotionEvent) {
            val offset = gesture.move(event.rawX, event.rawY, state.settings.locked) ?: return
            cancelHold()
            dragging = true
            val (width, height) = measure(window)
            val (x, y) = OverlayGeometry.clamp(
                startX + offset.first.toInt(), startY + offset.second.toInt(), width, height, safeBounds(),
            )
            params.x = x
            params.y = y
            update(window)
        }

        private fun savePosition(window: View) {
            val (width, height) = measure(window)
            val position = OverlayGeometry.normalize(params.x, params.y, width, height, safeBounds())
            val portrait = isPortrait()
            val bubbleMoved = minimized
            val apply: (AppSettings) -> AppSettings = {
                when {
                    bubbleMoved && portrait -> it.copy(portraitBubblePosition = position)
                    bubbleMoved -> it.copy(landscapeBubblePosition = position)
                    portrait -> it.copy(portraitPosition = position)
                    else -> it.copy(landscapePosition = position)
                }
            }
            state = state.copy(settings = apply(state.settings))
            listener.onSettingsChanged(apply)
        }
    }

    private companion object {
        const val MENU_TIMEOUT_MILLIS = 8_000L
    }
}
