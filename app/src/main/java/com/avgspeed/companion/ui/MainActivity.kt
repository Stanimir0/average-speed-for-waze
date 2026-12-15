package com.avgspeed.companion.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.avgspeed.companion.CompanionApp
import com.avgspeed.companion.R
import com.avgspeed.companion.data.ThemeChoice
import com.avgspeed.companion.data.WidgetSize
import com.avgspeed.companion.databinding.ActivityMainBinding
import com.avgspeed.companion.databinding.RowAccessBinding
import com.avgspeed.companion.domain.AverageMode
import com.avgspeed.companion.integration.Platform
import com.avgspeed.companion.tracking.TrackingProblem
import com.avgspeed.companion.tracking.TrackingService
import com.avgspeed.companion.tracking.TrackingUiState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Onboarding, permissions, dashboard, controls and settings. Renders the shared state only. */
class MainActivity : AppCompatActivity() {
    private val model: MainViewModel by viewModels()
    private lateinit var views: ActivityMainBinding
    private var rendering = false
    private var onboarding: AlertDialog? = null

    private val locationRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            renderAccess()
        }

    private val notificationRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            // After a permanent denial Android no longer shows the dialog.
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                Platform.startSafely(this, Platform.appSettings(this))
            }
            renderAccess()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        ViewCompat.setOnApplyWindowInsetsListener(views.scroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        bindControls()
        bindSettings()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::render) }
        }
    }

    /** Restored view state is stale; the stored settings are the source of truth. */
    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        rendering = true
        super.onRestoreInstanceState(savedInstanceState)
        rendering = false
        render(model.state.value)
    }

    override fun onResume() {
        super.onResume()
        // Special access is granted in system settings, so recheck on every return.
        renderAccess()
        render(model.state.value)
    }

    override fun onDestroy() {
        onboarding?.dismiss()
        super.onDestroy()
    }

    private fun bindControls() {
        views.start.setOnClickListener { startTracking(openWaze = false) }
        views.stop.setOnClickListener { model.command(TrackingService.ACTION_STOP) }
        views.show.setOnClickListener {
            if (!Platform.canDrawOverlays(this)) openSettings(Platform.overlaySettings(this))
            else {
                model.command(TrackingService.ACTION_SHOW)
                val auto = model.state.value.settings.autoShow && Platform.hasUsageAccess(this)
                if (auto) Toast.makeText(this, R.string.widget_follows_waze, Toast.LENGTH_SHORT).show()
            }
        }
        views.hide.setOnClickListener { model.command(TrackingService.ACTION_HIDE) }
        views.auto.setOnClickListener {
            if (!Platform.hasUsageAccess(this)) openSettings(Platform.usageAccessSettings())
            else {
                model.updateSettings { it.copy(autoShow = true) }
                model.command(TrackingService.ACTION_AUTO)
            }
        }
        views.reset.setOnClickListener { confirmReset() }
    }

    private fun bindSettings() {
        views.modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked || rendering) return@addOnButtonCheckedListener
            val mode = if (id == R.id.modeMoving) AverageMode.MOVING else AverageMode.TOTAL
            model.updateSettings { it.copy(mode = mode) }
        }
        views.autoShow.setOnCheckedChangeListener { _, checked ->
            if (!rendering) model.updateSettings { it.copy(autoShow = checked) }
        }
        views.locked.setOnCheckedChangeListener { _, checked ->
            if (!rendering) model.updateSettings { it.copy(locked = checked) }
        }
        views.sizeGroup.setOnCheckedChangeListener { _, id ->
            if (rendering) return@setOnCheckedChangeListener
            val size = when (id) {
                R.id.sizeSmall -> WidgetSize.SMALL
                R.id.sizeLarge -> WidgetSize.LARGE
                else -> WidgetSize.MEDIUM
            }
            model.updateSettings { it.copy(size = size) }
        }
        views.themeGroup.setOnCheckedChangeListener { _, id ->
            if (rendering) return@setOnCheckedChangeListener
            val theme = when (id) {
                R.id.themeLight -> ThemeChoice.LIGHT
                R.id.themeDark -> ThemeChoice.DARK
                else -> ThemeChoice.SYSTEM
            }
            model.updateSettings { it.copy(theme = theme) }
        }
        views.opacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) model.updateSettings { it.copy(opacityPercent = 50 + progress) }
            }

            override fun onStartTrackingTouch(bar: SeekBar) = Unit

            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        })
        views.openVehicle.setOnClickListener {
            startActivity(android.content.Intent(this, VehicleActivity::class.java))
        }
        views.restorePosition.setOnClickListener {
            model.updateSettings {
                it.copy(
                    portraitPosition = null,
                    landscapePosition = null,
                    portraitBubblePosition = null,
                    landscapeBubblePosition = null,
                )
            }
            Toast.makeText(this, R.string.position_restored, Toast.LENGTH_SHORT).show()
        }

        val language = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        views.languageGroup.check(
            when {
                language.startsWith("bg") -> R.id.languageBulgarian
                language.startsWith("en") -> R.id.languageEnglish
                else -> R.id.languageSystem
            },
        )
        views.languageGroup.setOnCheckedChangeListener { _, id ->
            if (rendering) return@setOnCheckedChangeListener
            val tags = when (id) {
                R.id.languageBulgarian -> "bg"
                R.id.languageEnglish -> "en"
                else -> ""
            }
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tags))
        }
    }

    private fun startTracking(openWaze: Boolean) {
        if (!Platform.hasFineLocation(this)) {
            if (Platform.hasCoarseLocation(this)) model.reportProblem(TrackingProblem.NO_LOCATION_PERMISSION)
            requestLocation()
            return
        }
        if (!Platform.isLocationEnabled(this)) {
            Toast.makeText(this, R.string.problem_location_off, Toast.LENGTH_LONG).show()
            openSettings(Platform.locationSettings())
            return
        }
        if (!(application as CompanionApp).playServicesCheck(this)) {
            model.reportProblem(TrackingProblem.NO_PLAY_SERVICES)
            return
        }
        model.start()
        if (openWaze) {
            lifecycleScope.launch {
                // Open Waze only once tracking is really running, while this screen is visible.
                val started = withTimeoutOrNull(5_000) {
                    model.state.first { it.active || it.problem != null }
                }
                if (started?.active == true && !Platform.openWaze(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, R.string.waze_open_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun requestLocation() = locationRequest.launch(
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
    )

    private fun openSettings(intent: Intent) {
        if (!Platform.startSafely(this, intent)) Platform.startSafely(this, Platform.appSettings(this))
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reset_question)
            .setMessage(R.string.reset_explanation)
            .setPositiveButton(R.string.action_reset_confirm) { _, _ ->
                val result = model.reset()
                lifecycleScope.launch {
                    val message = if (result.await()) R.string.reset_done else R.string.reset_failed
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showOnboardingOnce(state: TrackingUiState) {
        if (!state.loaded || state.settings.onboardingSeen || onboarding != null) return
        onboarding = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.onboarding_title)
            .setMessage(R.string.onboarding_text)
            .setCancelable(false)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                model.updateSettings { it.copy(onboardingSeen = true) }
                if (!Platform.hasFineLocation(this)) requestLocation()
            }
            .show()
    }

    private fun render(state: TrackingUiState) {
        showOnboardingOnce(state)
        rendering = true
        val settings = state.settings
        views.status.text = Formats.status(this, state)
        views.bigAverage.text = Formats.average(this, state)
        val modeName = getString(
            if (settings.mode == AverageMode.TOTAL) R.string.label_total_average
            else R.string.label_moving_average,
        )
        views.bigAverageLabel.text = getString(R.string.label_with_unit, modeName, getString(R.string.unit_kmh))

        val totals = state.totals
        fun speed(mode: AverageMode) = getString(R.string.speed_value, Formats.average(this, state, mode))
        views.stats.text = listOf(
            getString(R.string.label_total_average) to speed(AverageMode.TOTAL),
            getString(R.string.label_moving_average) to speed(AverageMode.MOVING),
            getString(R.string.label_distance) to Formats.distance(this, totals.distanceMeters),
            getString(R.string.label_total_time) to Formats.duration(totals.totalEligibleMillis),
            getString(R.string.label_moving_time) to Formats.duration(totals.movingMillis),
        ).plus(fuelStats(state)).joinToString("\n") { (name, value) -> "$name: $value" }

        views.vehicleSummary.text = vehicleSummary(state)

        val warnings = listOfNotNull(
            state.problem?.let(::problemText),
            getString(R.string.warning_no_usage).takeIf { settings.autoShow && !Platform.hasUsageAccess(this) },
            getString(R.string.warning_no_overlay).takeIf { !Platform.canDrawOverlays(this) },
            getString(R.string.warning_corrupted).takeIf { state.corrupted },
            getString(R.string.warning_interrupted).takeIf { state.interrupted },
            getString(R.string.warning_coverage).takeIf { totals.hasCoverageGap },
            getString(R.string.warning_save_failed).takeIf { state.saveFailed },
        )
        views.warnings.text = warnings.joinToString("\n\n")
        views.warnings.visibility = if (warnings.isEmpty()) View.GONE else View.VISIBLE

        views.modeGroup.check(if (settings.mode == AverageMode.TOTAL) R.id.modeTotal else R.id.modeMoving)
        views.start.isEnabled = state.loaded && !state.active && !state.corrupted
        views.startWaze.isEnabled = state.loaded && !state.corrupted
        views.startWaze.setText(if (state.active) R.string.action_open_waze else R.string.action_start_waze)
        if (state.active) {
            views.startWaze.setOnClickListener {
                if (!Platform.openWaze(this)) {
                    Toast.makeText(this, R.string.waze_open_failed, Toast.LENGTH_LONG).show()
                }
            }
        } else {
            views.startWaze.setOnClickListener { startTracking(openWaze = true) }
        }
        views.stop.isEnabled = state.active
        views.show.isEnabled = state.active
        views.hide.isEnabled = state.active
        views.auto.isEnabled = state.active
        views.reset.isEnabled = state.loaded

        views.autoShow.isChecked = settings.autoShow
        views.locked.isChecked = settings.locked
        views.sizeGroup.check(
            when (settings.size) {
                WidgetSize.SMALL -> R.id.sizeSmall
                WidgetSize.MEDIUM -> R.id.sizeMedium
                WidgetSize.LARGE -> R.id.sizeLarge
            },
        )
        views.themeGroup.check(
            when (settings.theme) {
                ThemeChoice.SYSTEM -> R.id.themeSystem
                ThemeChoice.LIGHT -> R.id.themeLight
                ThemeChoice.DARK -> R.id.themeDark
            },
        )
        views.opacity.progress = settings.opacityPercent - 50
        views.opacityLabel.text = getString(R.string.setting_opacity, settings.opacityPercent)
        rendering = false
    }

    private fun vehicleSummary(state: TrackingUiState): String {
        val settings = state.settings
        val baseline = settings.baseline(System.currentTimeMillis())
        if (baseline == null) return getString(R.string.vehicle_none)
        return getString(
            R.string.vehicle_summary,
            Formats.vehicleName(settings).ifEmpty { getString(R.string.vehicle_unnamed) },
            Formats.inputNumber(this, Math.round(baseline.lPer100Km * 10.0) / 10.0),
            Formats.sourceLabel(this, baseline),
        )
    }

    /** Extra dashboard lines; empty without a baseline. Everything here is an estimate. */
    private fun fuelStats(state: TrackingUiState): List<Pair<String, String>> {
        val fuel = Formats.fuel(state) ?: return emptyList()
        val locale = resources.configuration.locales[0]
        fun l100(value: Double?) = value?.let {
            getString(R.string.fuel_value_l100, String.format(locale, "%.1f", it))
        } ?: Formats.NO_VALUE
        return listOfNotNull(
            getString(R.string.label_speed_now) to
                (fuel.speedKmh?.let { getString(R.string.speed_value, String.format(locale, "%.0f", it)) } ?: Formats.NO_VALUE),
            getString(R.string.label_fuel_now) to l100(fuel.nowLPer100),
            getString(R.string.label_fuel_average) to l100(fuel.averageLPer100),
            getString(R.string.label_fuel_used) to getString(R.string.fuel_value_l, String.format(locale, "%.2f", fuel.usedLiters)),
            fuel.cost?.let { getString(R.string.label_fuel_cost) to String.format(locale, "%.2f", it) },
            getString(R.string.label_driving) to Formats.contextLabel(this, fuel.context),
            getString(R.string.label_fuel_source) to
                "${Formats.sourceLabel(this, fuel.baseline)}; ${Formats.confidenceLabel(this, fuel.baseline.confidence)}",
        )
    }

    private fun problemText(problem: TrackingProblem) = getString(
        when (problem) {
            TrackingProblem.NO_LOCATION_PERMISSION ->
                if (Platform.hasCoarseLocation(this) && !Platform.hasFineLocation(this)) R.string.problem_approximate
                else R.string.problem_no_location
            TrackingProblem.NO_PLAY_SERVICES -> R.string.problem_no_play
            TrackingProblem.LOCATION_UPDATES_FAILED -> R.string.problem_updates_failed
            TrackingProblem.SERVICE_START_FAILED -> R.string.problem_start_failed
        },
    )

    private fun renderAccess() {
        row(
            views.accessLocation, R.string.access_location, R.string.access_location_why,
            Platform.hasFineLocation(this),
        ) {
            // Once only "approximate" is granted or the dialog is blocked, settings is the way.
            if (Platform.hasCoarseLocation(this) && !Platform.hasFineLocation(this)) {
                openSettings(Platform.appSettings(this))
            } else {
                requestLocation()
            }
        }
        if (Platform.hasCoarseLocation(this) && !Platform.hasFineLocation(this)) {
            views.accessLocation.accessWhy.setText(R.string.problem_approximate)
        }
        row(
            views.accessOverlay, R.string.access_overlay, R.string.access_overlay_why,
            Platform.canDrawOverlays(this),
        ) { openSettings(Platform.overlaySettings(this)) }

        val notifications = Platform.notificationsEnabled(this)
        row(
            views.accessNotifications, R.string.access_notifications,
            if (notifications) R.string.access_notifications_why else R.string.access_notifications_off,
            notifications,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openSettings(Platform.appSettings(this))
            }
        }

        val usage = Platform.hasUsageAccess(this)
        row(views.accessUsage, R.string.access_usage, R.string.access_usage_why, usage) {
            openSettings(Platform.usageAccessSettings())
        }
        views.autoUnavailable.visibility = if (usage) View.GONE else View.VISIBLE
        views.wazeMissing.visibility = if (Platform.isWazeInstalled(this)) View.GONE else View.VISIBLE
    }

    private fun row(
        row: RowAccessBinding,
        name: Int,
        why: Int,
        granted: Boolean,
        onClick: () -> Unit,
    ) {
        row.accessName.setText(name)
        row.accessWhy.setText(why)
        row.accessState.setText(if (granted) R.string.access_granted else R.string.access_missing)
        row.accessButton.setText(if (granted) R.string.action_open_settings else R.string.action_grant)
        row.accessButton.setOnClickListener {
            if (granted) openSettings(Platform.appSettings(this)) else onClick()
        }
    }
}
