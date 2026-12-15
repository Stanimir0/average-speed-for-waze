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
import com.avgspeed.companion.domain.FuelInput
import com.avgspeed.companion.domain.FuelInputError
import com.avgspeed.companion.domain.FuelValidation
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
    private var vehicleFilled = false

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
        bindVehicle()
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

    private fun bindVehicle() {
        views.saveVehicle.setOnClickListener { saveVehicle() }
        fun toggle(view: com.google.android.material.materialswitch.MaterialSwitch, apply: (com.avgspeed.companion.data.AppSettings, Boolean) -> com.avgspeed.companion.data.AppSettings) {
            view.setOnCheckedChangeListener { _, checked ->
                if (!rendering) model.updateSettings { apply(it, checked) }
            }
        }
        toggle(views.fuelShow) { s, v -> s.copy(showFuel = v) }
        toggle(views.fuelShowSpeed) { s, v -> s.copy(showFuelSpeed = v) }
        toggle(views.fuelShowNow) { s, v -> s.copy(showFuelNow = v) }
        toggle(views.fuelShowAverage) { s, v -> s.copy(showFuelAverage = v) }
        toggle(views.fuelShowUsed) { s, v -> s.copy(showFuelUsed = v) }
    }

    private fun fuelError(error: FuelInputError) = getString(
        when (error) {
            FuelInputError.EMPTY -> R.string.fuel_error_required
            FuelInputError.NOT_A_NUMBER -> R.string.fuel_error_number
            FuelInputError.NOT_POSITIVE -> R.string.fuel_error_positive
            FuelInputError.TOO_LARGE -> R.string.fuel_error_too_large
            FuelInputError.TOO_LONG, FuelInputError.INVALID_TEXT -> R.string.fuel_error_name
        },
    )

    /** Checks every field; nothing is stored unless all of them are valid. */
    private fun saveVehicle() {
        val makeText = views.vehicleMake.text.toString()
        val modelText = views.vehicleModel.text.toString()
        val consumptionText = views.vehicleConsumption.text.toString()
        val priceText = views.vehiclePrice.text.toString()
        listOf(
            views.vehicleMakeLayout, views.vehicleModelLayout,
            views.vehicleConsumptionLayout, views.vehiclePriceLayout,
        ).forEach { it.error = null }

        if (listOf(makeText, modelText, consumptionText, priceText).all { it.isBlank() }) {
            model.updateSettings {
                it.copy(vehicleMake = "", vehicleModel = "", consumptionLPer100Km = null, fuelPricePerLiter = null)
            }
            Toast.makeText(this, R.string.vehicle_cleared, Toast.LENGTH_SHORT).show()
            return
        }
        val make = FuelValidation.cleanName(makeText)
        val vehicleModel = FuelValidation.cleanName(modelText)
        val consumption = FuelValidation.parseConsumption(consumptionText)
        val price = FuelValidation.parsePrice(priceText)
        var valid = true
        fun check(input: FuelInput<*>, layout: com.google.android.material.textfield.TextInputLayout) {
            if (input is FuelInput.Invalid) {
                layout.error = fuelError(input.error)
                valid = false
            }
        }
        check(make, views.vehicleMakeLayout)
        check(vehicleModel, views.vehicleModelLayout)
        check(consumption, views.vehicleConsumptionLayout)
        check(price, views.vehiclePriceLayout)
        if (!valid) return
        val newMake = (make as FuelInput.Valid).value
        val newModel = (vehicleModel as FuelInput.Valid).value
        val newConsumption = (consumption as FuelInput.Valid).value
        val newPrice = (price as FuelInput.Valid).value
        model.updateSettings {
            it.copy(
                vehicleMake = newMake,
                vehicleModel = newModel,
                consumptionLPer100Km = newConsumption,
                fuelPricePerLiter = newPrice,
            )
        }
        fillVehicleFields(newMake, newModel, newConsumption, newPrice)
        Toast.makeText(this, R.string.vehicle_saved, Toast.LENGTH_SHORT).show()
    }

    private fun fillVehicleFields(make: String, vehicleModel: String, consumption: Double?, price: Double?) {
        views.vehicleMake.setText(make)
        views.vehicleModel.setText(vehicleModel)
        views.vehicleConsumption.setText(consumption?.let { Formats.inputNumber(this, it) }.orEmpty())
        views.vehiclePrice.setText(price?.let { Formats.inputNumber(this, it) }.orEmpty())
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

        if (state.loaded && !vehicleFilled) {
            vehicleFilled = true
            fillVehicleFields(
                settings.vehicleMake, settings.vehicleModel, settings.consumptionLPer100Km, settings.fuelPricePerLiter,
            )
        }
        views.vehicleSummary.text = if (settings.hasVehicle) {
            getString(
                R.string.vehicle_summary,
                Formats.vehicleName(settings).ifEmpty { getString(R.string.vehicle_unnamed) },
                Formats.inputNumber(this, settings.consumptionLPer100Km!!),
            )
        } else {
            getString(R.string.vehicle_none)
        }
        views.fuelShow.isChecked = settings.showFuel
        views.fuelShowSpeed.isChecked = settings.showFuelSpeed
        views.fuelShowNow.isChecked = settings.showFuelNow
        views.fuelShowAverage.isChecked = settings.showFuelAverage
        views.fuelShowUsed.isChecked = settings.showFuelUsed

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

    /** Extra dashboard lines; empty until a vehicle is saved. */
    private fun fuelStats(state: TrackingUiState): List<Pair<String, String>> {
        val fuel = Formats.fuel(state) ?: return emptyList()
        fun l100(value: Double?) = value?.let {
            getString(R.string.fuel_value_l100, String.format(resources.configuration.locales[0], "%.1f", it))
        } ?: Formats.NO_VALUE
        return listOfNotNull(
            getString(R.string.label_speed_now) to
                (fuel.speedKmh?.let { getString(R.string.speed_value, String.format(resources.configuration.locales[0], "%.0f", it)) }
                    ?: Formats.NO_VALUE),
            getString(R.string.label_fuel_now) to l100(fuel.nowLPer100),
            getString(R.string.label_fuel_average) to l100(fuel.averageLPer100),
            getString(R.string.label_fuel_used) to getString(
                R.string.fuel_value_l, String.format(resources.configuration.locales[0], "%.2f", fuel.usedLiters),
            ),
            fuel.cost?.let {
                getString(R.string.label_fuel_cost) to String.format(resources.configuration.locales[0], "%.2f", it)
            },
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
