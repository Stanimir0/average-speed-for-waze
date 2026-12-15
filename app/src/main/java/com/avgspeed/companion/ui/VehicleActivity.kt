package com.avgspeed.companion.ui

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.avgspeed.companion.CompanionApp
import com.avgspeed.companion.R
import com.avgspeed.companion.data.AppSettings
import com.avgspeed.companion.data.LookupException
import com.avgspeed.companion.data.LookupFailure
import com.avgspeed.companion.data.VehicleVariant
import com.avgspeed.companion.databinding.ActivityVehicleBinding
import com.avgspeed.companion.domain.Calibration
import com.avgspeed.companion.domain.CalibrationEntry
import com.avgspeed.companion.domain.EntryProblem
import com.avgspeed.companion.domain.FuelInput
import com.avgspeed.companion.domain.FuelInputError
import com.avgspeed.companion.domain.FuelType
import com.avgspeed.companion.domain.FuelValidation
import com.avgspeed.companion.domain.ReferenceData
import com.avgspeed.companion.domain.ReferenceFreshness
import com.avgspeed.companion.domain.ReferencePolicy
import com.avgspeed.companion.domain.Transmission
import com.avgspeed.companion.domain.VehicleValidation
import com.avgspeed.companion.tracking.TrackingUiState
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Vehicle profile, external reference data, calibration and the widget's fuel lines. The only place
 * with network use, and only on the user's button presses.
 */
class VehicleActivity : AppCompatActivity() {
    private lateinit var views: ActivityVehicleBinding
    private val model: MainViewModel by viewModels()
    private val app get() = application as CompanionApp
    private var rendering = false
    private var filled = false
    private var busy: Job? = null
    private var chooser: AlertDialog? = null
    private var entryDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        views = ActivityVehicleBinding.inflate(layoutInflater)
        setContentView(views.root)
        views.fuelTypeSpinner.adapter = ArrayAdapter.createFromResource(
            this, R.array.fuel_type_names, android.R.layout.simple_spinner_dropdown_item,
        )
        views.transmissionSpinner.adapter = ArrayAdapter.createFromResource(
            this, R.array.transmission_names, android.R.layout.simple_spinner_dropdown_item,
        )
        views.saveVehicle.setOnClickListener { saveVehicle() }
        views.lookupReference.setOnClickListener { lookup() }
        views.refreshReference.setOnClickListener { refresh() }
        views.useReference.setOnClickListener { useReference() }
        views.removeReference.setOnClickListener {
            model.updateSettings { it.copy(reference = null) }
            toast(R.string.reference_removed)
        }
        views.addCalibration.setOnClickListener { showEntryDialog(null) }
        bindSwitches()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::render) }
        }
    }

    override fun onDestroy() {
        chooser?.dismiss()
        entryDialog?.dismiss()
        super.onDestroy()
    }

    private fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_LONG).show()

    private fun bindSwitches() {
        fun toggle(view: com.google.android.material.materialswitch.MaterialSwitch, apply: (AppSettings, Boolean) -> AppSettings) {
            view.setOnCheckedChangeListener { _, checked ->
                if (!rendering) model.updateSettings { apply(it, checked) }
            }
        }
        toggle(views.useCalibration) { s, v -> s.copy(useCalibration = v) }
        toggle(views.fuelShow) { s, v -> s.copy(showFuel = v) }
        toggle(views.fuelShowSpeed) { s, v -> s.copy(showFuelSpeed = v) }
        toggle(views.fuelShowNow) { s, v -> s.copy(showFuelNow = v) }
        toggle(views.fuelShowAverage) { s, v -> s.copy(showFuelAverage = v) }
        toggle(views.fuelShowUsed) { s, v -> s.copy(showFuelUsed = v) }
        toggle(views.fuelShowCost) { s, v -> s.copy(showFuelCost = v) }
    }

    // ---- profile

    private fun fuelError(error: FuelInputError) = getString(
        when (error) {
            FuelInputError.EMPTY -> R.string.fuel_error_required
            FuelInputError.NOT_A_NUMBER -> R.string.fuel_error_number
            FuelInputError.NOT_POSITIVE -> R.string.fuel_error_positive
            FuelInputError.TOO_LARGE -> R.string.fuel_error_too_large
            FuelInputError.OUT_OF_RANGE -> R.string.fuel_error_range
            FuelInputError.TOO_LONG, FuelInputError.INVALID_TEXT -> R.string.fuel_error_name
        },
    )

    private fun clearErrors() = listOf(
        views.vehicleMakeLayout, views.vehicleModelLayout, views.vehicleYearLayout,
        views.vehicleEngineLayout, views.vehicleConsumptionLayout, views.vehiclePriceLayout,
    ).forEach { it.error = null }

    private fun check(input: FuelInput<*>, layout: TextInputLayout): Boolean {
        if (input is FuelInput.Invalid) {
            layout.error = fuelError(input.error)
            return false
        }
        return true
    }

    private fun currentYear() = Calendar.getInstance().get(Calendar.YEAR)

    /** Checks every field; nothing is stored unless all of them are valid. */
    private fun saveVehicle() {
        clearErrors()
        val texts = listOf(
            views.vehicleMake, views.vehicleModel, views.vehicleYear, views.vehicleEngine,
            views.vehicleConsumption, views.vehiclePrice,
        ).map { it.text.toString() }
        val fuelType = FuelType.entries[views.fuelTypeSpinner.selectedItemPosition]
        val transmission = Transmission.entries[views.transmissionSpinner.selectedItemPosition]
        if (texts.all { it.isBlank() } && fuelType == FuelType.UNSET && transmission == Transmission.UNSET) {
            model.updateSettings {
                it.copy(
                    vehicleMake = "", vehicleModel = "", vehicleYear = null, vehicleEngine = "",
                    consumptionLPer100Km = null, fuelPricePerLiter = null,
                    fuelType = FuelType.UNSET, transmission = Transmission.UNSET,
                )
            }
            toast(R.string.vehicle_cleared)
            return
        }
        val make = FuelValidation.cleanName(texts[0])
        val vehicleModel = FuelValidation.cleanName(texts[1])
        val year = VehicleValidation.parseYear(texts[2], currentYear())
        val engine = VehicleValidation.cleanEngine(texts[3])
        // Your own consumption is optional now: blank means "use reference data if there is any".
        val consumption: FuelInput<Double?> = if (texts[4].isBlank()) {
            FuelInput.Valid(null)
        } else {
            when (val parsed = FuelValidation.parseConsumption(texts[4])) {
                is FuelInput.Valid -> FuelInput.Valid(parsed.value)
                is FuelInput.Invalid -> parsed
            }
        }
        val price = FuelValidation.parsePrice(texts[5])
        val results = listOf(
            check(make, views.vehicleMakeLayout), check(vehicleModel, views.vehicleModelLayout),
            check(year, views.vehicleYearLayout), check(engine, views.vehicleEngineLayout),
            check(consumption, views.vehicleConsumptionLayout), check(price, views.vehiclePriceLayout),
        )
        if (!results.all { it }) return
        val newMake = (make as FuelInput.Valid).value
        val newModel = (vehicleModel as FuelInput.Valid).value
        val newYear = (year as FuelInput.Valid).value
        val newEngine = (engine as FuelInput.Valid).value
        val newConsumption = (consumption as FuelInput.Valid).value
        val newPrice = (price as FuelInput.Valid).value
        model.updateSettings {
            it.copy(
                vehicleMake = newMake, vehicleModel = newModel, vehicleYear = newYear, vehicleEngine = newEngine,
                fuelType = fuelType, transmission = transmission,
                consumptionLPer100Km = newConsumption, fuelPricePerLiter = newPrice,
            )
        }
        fillFields(model.state.value.settings.copy(
            vehicleMake = newMake, vehicleModel = newModel, vehicleYear = newYear, vehicleEngine = newEngine,
            consumptionLPer100Km = newConsumption, fuelPricePerLiter = newPrice, fuelType = fuelType, transmission = transmission,
        ))
        toast(R.string.vehicle_saved)
    }

    private fun fillFields(s: AppSettings) {
        views.vehicleMake.setText(s.vehicleMake)
        views.vehicleModel.setText(s.vehicleModel)
        views.vehicleYear.setText(s.vehicleYear?.let { String.format(java.util.Locale.ROOT, "%d", it) }.orEmpty())
        views.vehicleEngine.setText(s.vehicleEngine)
        views.vehicleConsumption.setText(s.consumptionLPer100Km?.let { Formats.inputNumber(this, it) }.orEmpty())
        views.vehiclePrice.setText(s.fuelPricePerLiter?.let { Formats.inputNumber(this, it) }.orEmpty())
        views.fuelTypeSpinner.setSelection(s.fuelType.ordinal)
        views.transmissionSpinner.setSelection(s.transmission.ordinal)
    }

    // ---- external reference data

    private fun failureText(failure: LookupFailure) = getString(
        when (failure) {
            LookupFailure.OFFLINE -> R.string.lookup_offline
            LookupFailure.TIMEOUT -> R.string.lookup_timeout
            LookupFailure.HTTP_ERROR -> R.string.lookup_http
            LookupFailure.BAD_RESPONSE -> R.string.lookup_bad
            LookupFailure.NOT_FOUND -> R.string.lookup_not_found
            LookupFailure.UNSUPPORTED -> R.string.lookup_unsupported
        },
    )

    private fun failureOf(e: Throwable): LookupFailure = (e as? LookupException)?.failure ?: LookupFailure.BAD_RESPONSE

    private fun setBusy(working: Boolean) {
        views.lookupReference.isEnabled = !working
        views.refreshReference.isEnabled = !working && model.state.value.settings.reference != null
        if (working) views.referenceStatus.setText(R.string.reference_working)
    }

    /** One request series per press; the button is off while it runs and results are cached for a day. */
    private fun lookup() {
        if (busy?.isActive == true) return
        clearErrors()
        val make = FuelValidation.cleanName(views.vehicleMake.text.toString())
        val vehicleModel = FuelValidation.cleanName(views.vehicleModel.text.toString())
        val year = VehicleValidation.parseYear(views.vehicleYear.text.toString(), currentYear())
        val ok = listOf(
            check(make, views.vehicleMakeLayout), check(vehicleModel, views.vehicleModelLayout), check(year, views.vehicleYearLayout),
        ).all { it }
        val makeText = (make as? FuelInput.Valid)?.value.orEmpty()
        val modelText = (vehicleModel as? FuelInput.Valid)?.value.orEmpty()
        val yearValue = (year as? FuelInput.Valid)?.value
        if (!ok || makeText.isEmpty() || modelText.isEmpty() || yearValue == null) {
            if (makeText.isEmpty()) views.vehicleMakeLayout.error = getString(R.string.fuel_error_required)
            if (modelText.isEmpty()) views.vehicleModelLayout.error = getString(R.string.fuel_error_required)
            if (yearValue == null) views.vehicleYearLayout.error = getString(R.string.fuel_error_required)
            Toast.makeText(this, R.string.reference_needs_input, Toast.LENGTH_LONG).show()
            return
        }
        val key = "$yearValue|${makeText.lowercase()}|${modelText.lowercase()}"
        busy = lifecycleScope.launch {
            setBusy(true)
            val now = System.currentTimeMillis()
            val cached = app.variantCache[key]?.takeIf { now - it.first < CACHE_MILLIS }?.second
            val result = if (cached != null) {
                Result.success(cached)
            } else {
                withContext(Dispatchers.IO) { runCatching { app.referenceProviderFactory().variants(yearValue, makeText, modelText) } }
            }
            setBusy(false)
            result.onSuccess { variants ->
                app.variantCache[key] = now to variants
                choose(variants)
            }.onFailure { e ->
                renderReference(model.state.value)
                Toast.makeText(this@VehicleActivity, failureText(failureOf(e)), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun choose(variants: List<VehicleVariant>) {
        if (variants.size == 1) {
            fetchDetails(variants[0].id)
            return
        }
        chooser?.dismiss()
        chooser = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reference_pick)
            .setItems(variants.map { it.text }.toTypedArray()) { _, which -> fetchDetails(variants[which].id) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Callers make sure no other request is running (a look-up hands over to this from its own job). */
    private fun fetchDetails(id: String) {
        busy = lifecycleScope.launch {
            setBusy(true)
            val result = withContext(Dispatchers.IO) {
                runCatching { app.referenceProviderFactory().details(id, System.currentTimeMillis()) }
            }
            setBusy(false)
            result.onSuccess { data ->
                model.updateSettings { it.copy(reference = data) }
                toast(R.string.reference_saved)
            }.onFailure { e ->
                renderReference(model.state.value)
                Toast.makeText(this@VehicleActivity, failureText(failureOf(e)), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Refreshing asks for one record by id; if it fails the saved data stays. */
    private fun refresh() {
        val saved = model.state.value.settings.reference ?: return
        if (busy?.isActive == true) return
        fetchDetails(saved.vehicleId)
    }

    private fun useReference() {
        val combined = model.state.value.settings.reference?.combinedLPer100Km
        if (combined == null) {
            toast(R.string.reference_no_combined)
            return
        }
        val rounded = Math.round(combined * 10.0) / 10.0
        model.updateSettings { it.copy(consumptionLPer100Km = rounded) }
        views.vehicleConsumption.setText(Formats.inputNumber(this, rounded))
        toast(R.string.reference_copied)
    }

    // ---- calibration

    private fun problemText(problem: EntryProblem) = getString(
        when (problem) {
            EntryProblem.DISTANCE_TOO_SHORT -> R.string.problem_short
            EntryProblem.DISTANCE_TOO_LONG -> R.string.problem_long
            EntryProblem.LITERS_TOO_MANY -> R.string.problem_liters
            EntryProblem.NOT_A_NUMBER -> R.string.problem_number
            EntryProblem.NOT_POSITIVE -> R.string.problem_positive
            EntryProblem.IMPLAUSIBLE -> R.string.problem_implausible
        },
    )

    private fun showEntryDialog(existing: CalibrationEntry?) {
        entryDialog?.dismiss()
        val content = layoutInflater.inflate(R.layout.dialog_calibration, null)
        val distance = content.findViewById<TextInputEditText>(R.id.calDistance)
        val liters = content.findViewById<TextInputEditText>(R.id.calLiters)
        val distanceLayout = content.findViewById<TextInputLayout>(R.id.calDistanceLayout)
        val litersLayout = content.findViewById<TextInputLayout>(R.id.calLitersLayout)
        val preview = content.findViewById<TextView>(R.id.calResult)
        if (existing != null) {
            distance.setText(Formats.inputNumber(this, existing.distanceKm))
            liters.setText(Formats.inputNumber(this, existing.liters))
        }
        fun parse(text: String, max: Double) = (FuelValidation.parseNumber(text, max) as? FuelInput.Valid)?.value
        fun refreshPreview() {
            val d = parse(distance.text.toString(), 100_000.0)
            val l = parse(liters.text.toString(), 100_000.0)
            preview.text = if (d != null && l != null) {
                getString(R.string.calibration_actual, Formats.lPer100(this, l / d * 100.0))
            } else {
                ""
            }
        }
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshPreview()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        }
        distance.addTextChangedListener(watcher)
        liters.addTextChangedListener(watcher)
        refreshPreview()
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.calibration_dialog_add)
            .setView(content)
            .setPositiveButton(R.string.calibration_save, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (existing != null) {
            builder.setNeutralButton(R.string.calibration_delete) { _, _ ->
                model.updateSettings { s -> s.copy(calibration = s.calibration.filter { it.id != existing.id }) }
                toast(R.string.calibration_deleted)
            }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                distanceLayout.error = null
                litersLayout.error = null
                val d = parse(distance.text.toString(), 1_000_000.0)
                val l = parse(liters.text.toString(), 1_000_000.0)
                val problem = Calibration.validate(d, l)
                if (problem != null) {
                    val message = problemText(problem)
                    if (problem == EntryProblem.LITERS_TOO_MANY || l == null) litersLayout.error = message
                    if (problem != EntryProblem.LITERS_TOO_MANY && d != null || d == null) distanceLayout.error = message
                    return@setOnClickListener
                }
                val now = System.currentTimeMillis()
                model.updateSettings { s ->
                    if (existing == null) {
                        val entry = CalibrationEntry(
                            id = Calibration.nextId(s.calibration), dateMillis = now,
                            distanceKm = d!!, liters = l!!, baselineAtEntry = s.baseline(now)?.lPer100Km,
                        )
                        s.copy(calibration = s.calibration + entry)
                    } else {
                        s.copy(calibration = s.calibration.map {
                            if (it.id == existing.id) it.copy(distanceKm = d!!, liters = l!!) else it
                        })
                    }
                }
                dialog.dismiss()
                toast(R.string.calibration_saved)
            }
        }
        entryDialog = dialog
        dialog.show()
    }

    // ---- rendering

    private fun dateText(millis: Long) = DateFormat.getDateInstance(DateFormat.MEDIUM, resources.configuration.locales[0]).format(Date(millis))

    private fun freshnessText(data: ReferenceData, now: Long) = getString(
        when (ReferencePolicy.freshness(data.fetchedAtMillis, now)) {
            ReferenceFreshness.FRESH -> R.string.fresh_fresh
            ReferenceFreshness.STALE -> R.string.fresh_stale
            ReferenceFreshness.EXPIRED -> R.string.fresh_expired
        },
    )

    private fun renderReference(state: TrackingUiState) {
        val reference = state.settings.reference
        val now = System.currentTimeMillis()
        views.referenceStatus.text = if (reference == null) {
            getString(R.string.reference_none)
        } else {
            getString(
                R.string.reference_status, reference.label,
                Formats.lPer100(this, reference.combinedLPer100Km), Formats.lPer100(this, reference.cityLPer100Km),
                Formats.lPer100(this, reference.highwayLPer100Km), "FuelEconomy.gov (US EPA)",
                dateText(reference.fetchedAtMillis), freshnessText(reference, now),
            )
        }
        val idle = busy?.isActive != true
        views.refreshReference.isEnabled = idle && reference != null
        views.useReference.isEnabled = reference?.combinedLPer100Km != null
        views.removeReference.isEnabled = reference != null
    }

    private fun render(state: TrackingUiState) {
        rendering = true
        val s = state.settings
        if (state.loaded && !filled) {
            filled = true
            fillFields(s)
        }
        renderReference(state)
        val now = System.currentTimeMillis()
        val baseline = s.baseline(now)
        val usableReference = s.reference?.takeIf { ReferencePolicy.isUsable(it, now) }
        views.consumptionInfo.text = buildString {
            if (!VehicleValidation.fuelFiguresApply(s.fuelType)) {
                appendLine(getString(R.string.info_electric))
            }
            appendLine(getString(R.string.info_reference, Formats.lPer100(this@VehicleActivity, usableReference?.combinedLPer100Km)))
            appendLine(getString(R.string.info_entered, Formats.lPer100(this@VehicleActivity, s.consumptionLPer100Km)))
            appendLine(getString(R.string.info_baseline, Formats.lPer100(this@VehicleActivity, baseline?.lPer100Km)))
            if (baseline != null) {
                appendLine(
                    getString(
                        R.string.info_source, Formats.sourceLabel(this@VehicleActivity, baseline),
                        Formats.confidenceLabel(this@VehicleActivity, baseline.confidence),
                    ),
                )
            }
            append(getString(R.string.info_legend))
        }
        views.useCalibration.isChecked = s.useCalibration
        views.fuelShow.isChecked = s.showFuel
        views.fuelShowSpeed.isChecked = s.showFuelSpeed
        views.fuelShowNow.isChecked = s.showFuelNow
        views.fuelShowAverage.isChecked = s.showFuelAverage
        views.fuelShowUsed.isChecked = s.showFuelUsed
        views.fuelShowCost.isChecked = s.showFuelCost
        renderCalibration(s, baseline)
        rendering = false
    }

    private fun renderCalibration(s: AppSettings, baseline: com.avgspeed.companion.domain.Baseline?) {
        views.calibrationList.removeAllViews()
        for (entry in s.calibration.sortedByDescending { it.dateMillis }) {
            val problem = Calibration.validate(entry.distanceKm, entry.liters)
            val row = TextView(this).apply {
                minimumHeight = (48 * resources.displayMetrics.density).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                text = if (problem == null) {
                    getString(
                        R.string.calibration_entry, dateText(entry.dateMillis),
                        Formats.inputNumber(context, entry.distanceKm), Formats.inputNumber(context, entry.liters),
                        Formats.lPer100(context, entry.actualLPer100Km),
                    )
                } else {
                    getString(
                        R.string.calibration_entry_ignored, dateText(entry.dateMillis),
                        Formats.inputNumber(context, entry.distanceKm), Formats.inputNumber(context, entry.liters),
                        problemText(problem),
                    )
                }
                isClickable = true
                setOnClickListener { showEntryDialog(entry) }
            }
            views.calibrationList.addView(row)
        }
        val calibration = baseline?.calibration
        views.calibrationInfo.text = when {
            s.calibration.isEmpty() -> ""
            !s.useCalibration -> getString(R.string.calibration_off)
            calibration == null -> getString(R.string.calibration_none)
            else -> getString(
                R.string.calibration_info, calibration.entriesUsed,
                String.format(resources.configuration.locales[0], "%.0f", calibration.totalKm),
                Formats.lPer100(this, calibration.baseline).removeSuffix(" ").substringBefore(" "),
                Formats.lPer100(this, calibration.original).substringBefore(" "),
                if (calibration.limited) getString(R.string.calibration_limited) else "",
            )
        }
    }

    private companion object {
        const val CACHE_MILLIS = 24L * 60 * 60 * 1000
    }
}
