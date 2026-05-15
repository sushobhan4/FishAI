package com.raptor.fishai

import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ListView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.raptor.fishai.data.local.AllFishEntity
import com.raptor.fishai.data.local.FishAiDatabase
import com.raptor.fishai.data.local.PreviousCatchEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class EditCatchActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CATCH_ID = "extra_catch_id"
        const val EXTRA_PREVIEW_MODE = "extra_preview_mode"
    }

    private val db by lazy { FishAiDatabase.getInstance(applicationContext) }
    private val prefs by lazy { getSharedPreferences(AppPrefs.PREFS_FILE, MODE_PRIVATE) }

    private lateinit var modeLabel: TextView
    private lateinit var imageCatch: ImageView
    private lateinit var fishNameInput: TextView
    private var fishNameAutoComplete: AutoCompleteTextView? = null
    private lateinit var scientificNameText: TextView
    private lateinit var captureTimeInput: TextView
    private lateinit var locationInput: TextView
    private lateinit var latitudeInput: TextView
    private lateinit var longitudeInput: TextView
    private lateinit var weightInput: TextView
    private lateinit var lengthInput: TextView
    private lateinit var aiConfidenceInput: TextView
    private lateinit var freshnessScoreInput: TextView
    private lateinit var noteInput: TextView
    private var weightUnitText: TextView? = null
    private var lengthUnitText: TextView? = null
    private var saveButton: MaterialButton? = null
    private var freshnessImagePreview: ImageView? = null
    private var reanalyzeImageAction: View? = null
    private var reanalyzeFreshnessAction: View? = null
    private var locationSection: View? = null
    private var speciesSection: View? = null
    private var weightLengthSection: View? = null
    private var captureTimeSection: View? = null
    private var freshnessSection: View? = null
    private var fishEditAction: View? = null
    private var isPreviewMode: Boolean = false

    private var currentCatch: PreviousCatchEntity? = null
    private var selectedFishId: Int? = null
    private var allFish: List<AllFishEntity> = emptyList()
    private var currentClassificationImageUri: String? = null
    private var currentFreshnessImageUri: String? = null
    private var currentWeightKg: Float? = null
    private var currentLengthMm: Float? = null

    private val manualLocationPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult

            val latitude = data.getDoubleExtra(LocationPickerActivity.EXTRA_SELECTED_LATITUDE, Double.NaN)
            val longitude = data.getDoubleExtra(LocationPickerActivity.EXTRA_SELECTED_LONGITUDE, Double.NaN)
            if (latitude.isNaN() || longitude.isNaN()) return@registerForActivityResult

            val locationName = data.getStringExtra(LocationPickerActivity.EXTRA_SELECTED_LOCATION_NAME)
                .orEmpty()
                .ifBlank { getString(R.string.location_unavailable) }

            locationInput.setText(locationName)
            latitudeInput.setText(latitude.toString())
            longitudeInput.setText(longitude.toString())
        }

    private val freshnessCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult

            val score = result.data?.getFloatExtra(
                FreshnessCaptureActivity.EXTRA_FRESHNESS_SCORE,
                Float.NaN
            ) ?: Float.NaN
            if (score.isNaN()) return@registerForActivityResult

            freshnessScoreInput.setText(score.toString())
            currentFreshnessImageUri = result.data?.getStringExtra(
                FreshnessCaptureActivity.EXTRA_FRESHNESS_IMAGE_URI
            )
            if (!currentFreshnessImageUri.isNullOrBlank()) {
                freshnessImagePreview?.setImageURI(Uri.parse(currentFreshnessImageUri))
            }
        }

    private val reanalyzeSpeciesLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult

            val returnedFishId = data.getIntExtra(AnalyzeActivity.EXTRA_RESULT_FISH_ID, -1)
                .takeIf { it >= 0 }
            val returnedFishName = data.getStringExtra(AnalyzeActivity.EXTRA_RESULT_FISH_NAME).orEmpty().trim()
            val returnedScientificName =
                data.getStringExtra(AnalyzeActivity.EXTRA_RESULT_SCIENTIFIC_NAME).orEmpty().trim()
            val returnedConfidence =
                data.getFloatExtra(AnalyzeActivity.EXTRA_RESULT_CONFIDENCE_PERCENT, Float.NaN)
            val returnedImageUri = data.getStringExtra(AnalyzeActivity.EXTRA_RESULT_IMAGE_URI).orEmpty().trim()

            returnedFishId?.let { selectedFishId = it }
            if (returnedFishName.isNotBlank()) {
                fishNameAutoComplete?.setText(returnedFishName, false) ?: run {
                    fishNameInput.text = returnedFishName
                }
            }

            val scientificName = when {
                returnedScientificName.isNotBlank() -> returnedScientificName
                returnedFishId != null -> allFish
                    .firstOrNull { it.fishId == returnedFishId }
                    ?.scientificName
                    .orEmpty()
                    .ifBlank { getString(R.string.scientific_name_placeholder) }
                else -> getString(R.string.scientific_name_placeholder)
            }
            scientificNameText.text = scientificName

            if (!returnedConfidence.isNaN()) {
                aiConfidenceInput.text = String.format(Locale.getDefault(), "%.1f", returnedConfidence)
            }

            if (returnedImageUri.isNotBlank()) {
                currentClassificationImageUri = returnedImageUri
                imageCatch.setImageURI(Uri.parse(returnedImageUri))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        isPreviewMode = intent.getBooleanExtra(EXTRA_PREVIEW_MODE, false)
        setContentView(if (isPreviewMode) R.layout.activity_preview_catch else R.layout.activity_edit_catch)

        val rootView = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        bindViews()
        loadCatch()
    }

    private fun bindViews() {
        modeLabel = findViewById(R.id.text_edit_catch_mode)
        imageCatch = findViewById(R.id.image_edit_catch)
        fishNameInput = findViewById(R.id.input_edit_fish_name)
        fishNameAutoComplete = fishNameInput as? AutoCompleteTextView
        scientificNameText = findViewById(R.id.text_edit_scientific_name)
        captureTimeInput = findViewById(R.id.input_edit_capture_time)
        locationInput = findViewById(R.id.input_edit_location)
        latitudeInput = findViewById(R.id.input_edit_latitude)
        longitudeInput = findViewById(R.id.input_edit_longitude)
        weightInput = findViewById(R.id.input_edit_weight)
        lengthInput = findViewById(R.id.input_edit_length)
        aiConfidenceInput = findViewById(R.id.input_edit_ai_confidence)
        freshnessScoreInput = findViewById(R.id.input_edit_freshness_score)
        noteInput = findViewById(R.id.input_edit_note)
        weightUnitText = findViewById(R.id.input_edit_weight_unit)
        lengthUnitText = findViewById(R.id.input_edit_length_unit)
        saveButton = findViewById(R.id.button_save_catch_changes)
        freshnessImagePreview = findViewById(R.id.image_edit_freshness)
        reanalyzeImageAction = findViewById(R.id.button_edit_reanalyze_image)
        reanalyzeFreshnessAction = findViewById(R.id.button_edit_reanalyze_freshness)
        locationSection = findViewById(R.id.section_edit_location)
        speciesSection = findViewById(R.id.section_edit_species)
        weightLengthSection = findViewById(R.id.section_edit_weight_length)
        captureTimeSection = findViewById(R.id.section_edit_capture_time)
        freshnessSection = findViewById(R.id.section_edit_freshness)
        fishEditAction = findViewById(R.id.button_edit_fish_species)

        saveButton?.setOnClickListener { saveCatch() }
        bindUserActions()
    }

    private fun bindUserActions() {
        // Capture time is read-only in both modes.
        captureTimeInput.isFocusable = false
        captureTimeInput.isFocusableInTouchMode = false
        captureTimeInput.isClickable = false

        fishNameInput.isFocusable = false
        fishNameInput.isFocusableInTouchMode = false
        fishNameInput.setOnClickListener {
            if (!isPreviewMode) showFishPickerDialog()
        }
        fishEditAction?.setOnClickListener {
            if (!isPreviewMode) showFishPickerDialog()
        }
        speciesSection?.setOnClickListener {
            if (!isPreviewMode) showFishPickerDialog()
        }

        locationInput.isFocusable = false
        locationInput.isFocusableInTouchMode = false
        locationInput.setOnClickListener {
            if (!isPreviewMode) openManualLocationPicker()
        }
        locationSection?.setOnClickListener {
            if (!isPreviewMode) openManualLocationPicker()
        }

        latitudeInput.isFocusable = false
        latitudeInput.isFocusableInTouchMode = false
        longitudeInput.isFocusable = false
        longitudeInput.isFocusableInTouchMode = false

        weightInput.isFocusable = false
        weightInput.isFocusableInTouchMode = false
        lengthInput.isFocusable = false
        lengthInput.isFocusableInTouchMode = false
        weightInput.setOnClickListener {
            if (!isPreviewMode) showLengthWeightDialog()
        }
        lengthInput.setOnClickListener {
            if (!isPreviewMode) showLengthWeightDialog()
        }
        weightLengthSection?.setOnClickListener {
            if (!isPreviewMode) showLengthWeightDialog()
        }
        captureTimeSection?.setOnClickListener {
            if (!isPreviewMode) {
                Toast.makeText(this, R.string.edit_catch_capture_time_read_only, Toast.LENGTH_SHORT).show()
            }
        }

        aiConfidenceInput.isFocusable = false
        aiConfidenceInput.isFocusableInTouchMode = false
        freshnessScoreInput.isFocusable = false
        freshnessScoreInput.isFocusableInTouchMode = false
        freshnessScoreInput.setOnClickListener {
            if (!isPreviewMode) openFreshnessReanalyze()
        }
        reanalyzeFreshnessAction?.setOnClickListener {
            if (!isPreviewMode) openFreshnessReanalyze()
        }
        freshnessSection?.setOnClickListener {
            if (!isPreviewMode) openFreshnessReanalyze()
        }

        imageCatch.setOnClickListener {
            if (!isPreviewMode) openImageReanalyzeDialog()
        }
        reanalyzeImageAction?.setOnClickListener {
            if (!isPreviewMode) openImageReanalyzeDialog()
        }
    }

    private fun loadCatch() {
        val catchId = intent.getIntExtra(EXTRA_CATCH_ID, -1)
        if (catchId < 0) {
            Toast.makeText(this, R.string.edit_catch_not_found, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        Thread {
            val catch = db.previousCatchDao().getByCatchId(catchId)
            val fishEntries = db.allFishDao().getAll()

            runOnUiThread {
                if (catch == null) {
                    Toast.makeText(this, R.string.edit_catch_not_found, Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }

                currentCatch = catch
                allFish = fishEntries
                bindCatch(catch)
            }
        }.start()
    }

    private fun bindCatch(entry: PreviousCatchEntity) {
        val fishMap = allFish.associateBy { it.fishId }
        val selectedFish = fishMap[entry.fishId]
        selectedFishId = selectedFish?.fishId ?: entry.fishId

        val fishCatalog = allFish.filterNot { isNoFishSpecies(it.commonName) }
        val fishNames = fishCatalog.map { it.commonName }.distinct().sorted()
        val fishAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, fishNames)
        fishNameAutoComplete?.setAdapter(fishAdapter)
        val fishName = selectedFish?.commonName.orEmpty()
        fishNameAutoComplete?.setText(fishName, false) ?: run {
            fishNameInput.text = fishName
        }
        scientificNameText.text = selectedFish?.scientificName?.ifBlank {
            getString(R.string.scientific_name_placeholder)
        } ?: getString(R.string.scientific_name_placeholder)

        fishNameAutoComplete?.setOnItemClickListener { _, _, position, _ ->
            val selectedName = fishAdapter.getItem(position).orEmpty()
            val selected = fishCatalog.firstOrNull { it.commonName == selectedName }
            selectedFishId = selected?.fishId
            scientificNameText.text = selected?.scientificName?.ifBlank {
                getString(R.string.scientific_name_placeholder)
            } ?: getString(R.string.scientific_name_placeholder)
        }

        captureTimeInput.setText(formatCaptureTime(entry.timeDateCreated))
        locationInput.setText(entry.locationName ?: entry.folderLocation.orEmpty())
        latitudeInput.setText(entry.latitude?.toString().orEmpty())
        longitudeInput.setText(entry.longitude?.toString().orEmpty())
        currentWeightKg = entry.weight
        currentLengthMm = entry.length
        bindWeightLengthState()
        aiConfidenceInput.setText(entry.aiConfidence?.toString().orEmpty())
        freshnessScoreInput.setText(entry.freshnessScore?.toString().orEmpty())
        noteInput.setText(entry.note.orEmpty())
        currentClassificationImageUri = entry.classificationImageLocation
        currentFreshnessImageUri = entry.freshnessImageLocation

        if (entry.classificationImageLocation.isNullOrBlank()) {
            imageCatch.setImageResource(R.drawable.pfp)
        } else {
            imageCatch.setImageURI(Uri.parse(entry.classificationImageLocation))
        }

        freshnessImagePreview?.let { freshnessImage ->
            if (entry.freshnessImageLocation.isNullOrBlank()) {
                freshnessImage.setImageResource(R.color.beige_on_dark)
            } else {
                freshnessImage.setImageURI(Uri.parse(entry.freshnessImageLocation))
            }
        }

        bindMode(isPreviewMode)
    }

    private fun bindMode(isPreviewMode: Boolean) {
        if (isPreviewMode) {
            modeLabel.text = getString(R.string.preview_catch_title)
            saveButton?.visibility = View.GONE
            setInputsEnabled(false)
        } else {
            modeLabel.text = getString(R.string.edit_catch_title)
            saveButton?.visibility = View.VISIBLE
            setInputsEnabled(true)
        }
    }

    private fun setInputsEnabled(isEnabled: Boolean) {
        fishNameInput.isEnabled = true
        fishNameInput.isClickable = isEnabled
        captureTimeInput.isEnabled = false
        locationInput.isEnabled = true
        locationInput.isClickable = isEnabled
        latitudeInput.isEnabled = false
        longitudeInput.isEnabled = false
        weightInput.isEnabled = true
        weightInput.isClickable = isEnabled
        lengthInput.isEnabled = true
        lengthInput.isClickable = isEnabled
        aiConfidenceInput.isEnabled = false
        freshnessScoreInput.isEnabled = true
        freshnessScoreInput.isClickable = isEnabled
        noteInput.isEnabled = isEnabled
    }

    private fun saveCatch() {
        val original = currentCatch ?: return
        val catchId = original.catchId

        val updatedEntry = original.copy(
            catchId = catchId,
            fishId = selectedFishId ?: original.fishId,
            timeDateCreated = original.timeDateCreated,
            timeDateModified = System.currentTimeMillis(),
            locationName = locationInput.text?.toString()?.trim().orEmpty().ifBlank { null },
            folderLocation = locationInput.text?.toString()?.trim().orEmpty().ifBlank { null },
            classificationImageLocation = currentClassificationImageUri,
            latitude = parseNullableFloat(latitudeInput),
            longitude = parseNullableFloat(longitudeInput),
            weight = currentWeightKg,
            length = currentLengthMm,
            aiConfidence = parseNullableFloat(aiConfidenceInput),
            freshnessScore = parseNullableFloat(freshnessScoreInput),
            freshnessImageLocation = currentFreshnessImageUri,
            note = noteInput.text?.toString()?.trim().orEmpty().ifBlank { null }
        )

        saveButton?.isEnabled = false
        Thread {
            val updatedCount = try {
                db.previousCatchDao().update(updatedEntry)
            } catch (_: Exception) {
                0
            }

            runOnUiThread {
                saveButton?.isEnabled = true
                if (updatedCount > 0) {
                    Toast.makeText(this, R.string.edit_catch_save_success, Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    Toast.makeText(this, R.string.edit_catch_save_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun parseNullableFloat(input: TextView): Float? {
        val value = input.text?.toString()?.trim().orEmpty()
        if (value.isBlank()) return null
        return value.toFloatOrNull()
    }

    private fun formatCaptureTime(timeMillis: Long): String {
        if (timeMillis <= 0L) return ""
        val formatter = SimpleDateFormat(getString(R.string.capture_time_format), Locale.getDefault())
        return formatter.format(Date(timeMillis))
    }

    private fun openManualLocationPicker() {
        val latitude = latitudeInput.text?.toString()?.trim()?.toDoubleOrNull()
        val longitude = longitudeInput.text?.toString()?.trim()?.toDoubleOrNull()

        manualLocationPickerLauncher.launch(
            android.content.Intent(this, LocationPickerActivity::class.java).apply {
                latitude?.let { putExtra(LocationPickerActivity.EXTRA_INITIAL_LATITUDE, it) }
                longitude?.let { putExtra(LocationPickerActivity.EXTRA_INITIAL_LONGITUDE, it) }
            }
        )
    }

    private fun showFishPickerDialog() {
        if (allFish.isEmpty()) {
            Toast.makeText(this, R.string.fish_catalog_unavailable, Toast.LENGTH_SHORT).show()
            return
        }

        val catalog = allFish
            .asSequence()
            .filterNot { isNoFishSpecies(it.commonName) }
            .distinctBy { it.fishId }
            .sortedBy { it.commonName }
            .toList()
        if (catalog.isEmpty()) {
            Toast.makeText(this, R.string.fish_catalog_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val dialogView = layoutInflater.inflate(R.layout.dialog_fish_picker, null)
        val searchInput = dialogView.findViewById<EditText>(R.id.edit_search_fish)
        val listView = dialogView.findViewById<ListView>(R.id.list_fish_names)
        val noResultsText = dialogView.findViewById<TextView>(R.id.text_no_fish_results)

        val filtered = catalog.toMutableList()
        val labels = filtered.map { it.commonName }.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        listView.adapter = adapter

        fun refreshList(query: String) {
            val next = if (query.isBlank()) {
                catalog
            } else {
                catalog.filter { it.commonName.contains(query, ignoreCase = true) }
            }

            filtered.clear()
            filtered.addAll(next)
            labels.clear()
            labels.addAll(next.map { it.commonName })
            adapter.notifyDataSetChanged()
            noResultsText.visibility = if (next.isEmpty()) View.VISIBLE else View.GONE
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.edit_catch_fish_name)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            val selected = filtered.getOrNull(position) ?: return@setOnItemClickListener
            selectedFishId = selected.fishId
            fishNameAutoComplete?.setText(selected.commonName, false) ?: run {
                fishNameInput.text = selected.commonName
            }
            scientificNameText.text = selected.scientificName.ifBlank {
                getString(R.string.scientific_name_placeholder)
            }
            dialog.dismiss()
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                refreshList(s?.toString().orEmpty().trim())
            }
        })

        dialog.show()
    }

    private fun showLengthWeightDialog() {
        val lengthUnit = readLengthUnit()
        val weightUnit = readWeightUnit()
        val dialogView = layoutInflater.inflate(R.layout.dialog_estimate_weight, null)
        val helper = dialogView.findViewById<TextView>(R.id.text_weight_dialog_note)
        val lengthLayout = dialogView.findViewById<TextInputLayout>(R.id.input_layout_length)
        val weightLayout = dialogView.findViewById<TextInputLayout>(R.id.input_layout_weight)
        val lengthDialogInput = dialogView.findViewById<TextInputEditText>(R.id.input_length)
        val weightDialogInput = dialogView.findViewById<TextInputEditText>(R.id.input_weight)

        helper.text = getString(
            R.string.detail_weight_input_note_format,
            lengthUnitLabel(lengthUnit),
            weightUnitLabel(weightUnit)
        )
        lengthLayout.hint = "${getString(R.string.edit_catch_length)} (${lengthUnitLabel(lengthUnit)})"
        weightLayout.hint = "${getString(R.string.edit_catch_weight)} (${weightUnitLabel(weightUnit)})"

        lengthDialogInput.setText(
            currentLengthMm
                ?.let { fromStoredLengthMm(it, lengthUnit) }
                ?.let { formatMetricValue(it) }
                .orEmpty()
        )
        weightDialogInput.setText(
            currentWeightKg
                ?.let { fromStoredWeightKg(it, weightUnit) }
                ?.let { formatMetricValue(it) }
                .orEmpty()
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.detail_weight_input_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val nextLength = lengthDialogInput.text?.toString()?.trim().orEmpty()
                val nextWeight = weightDialogInput.text?.toString()?.trim().orEmpty()

                if (nextLength.isNotBlank() && nextLength.toFloatOrNull() == null) {
                    Toast.makeText(this, R.string.detail_weight_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (nextWeight.isNotBlank() && nextWeight.toFloatOrNull() == null) {
                    Toast.makeText(this, R.string.detail_weight_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                currentLengthMm = nextLength.toFloatOrNull()?.let { toStoredLengthMm(it, lengthUnit) }
                currentWeightKg = nextWeight.toFloatOrNull()?.let { toStoredWeightKg(it, weightUnit) }
                bindWeightLengthState()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun openImageReanalyzeDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.edit_catch_reanalyze_image_title)
            .setMessage(R.string.edit_catch_reanalyze_image_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.edit_catch_reanalyze_now) { _, _ ->
                val imageUri = currentCatch?.classificationImageLocation
                val intent = android.content.Intent(this, AnalyzeActivity::class.java)
                intent.putExtra(AnalyzeActivity.EXTRA_REANALYZE_COMPACT_MODE, true)
                if (!imageUri.isNullOrBlank()) {
                    intent.putExtra(AnalyzeActivity.EXTRA_SOURCE_URI, Uri.parse(imageUri))
                }
                reanalyzeSpeciesLauncher.launch(intent)
            }
            .show()
    }

    private fun openFreshnessReanalyze() {
        freshnessCaptureLauncher.launch(android.content.Intent(this, FreshnessCaptureActivity::class.java))
    }

    private fun isNoFishSpecies(commonName: String?): Boolean {
        val normalized = commonName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalized == "no fish" || normalized == "nofish" || normalized == "no_fish" || normalized == "no-fish" || normalized == "not a fish"
    }

    private fun bindWeightLengthState() {
        val lengthUnit = readLengthUnit()
        val weightUnit = readWeightUnit()
        val lengthLabel = lengthUnitLabel(lengthUnit)
        val weightLabel = weightUnitLabel(weightUnit)

        val displayWeight = currentWeightKg
            ?.let { fromStoredWeightKg(it, weightUnit) }
            ?.let { formatMetricValue(it) }
            .orEmpty()
        val displayLength = currentLengthMm
            ?.let { fromStoredLengthMm(it, lengthUnit) }
            ?.let { formatMetricValue(it) }
            .orEmpty()

        weightInput.text = if (weightUnitText != null) displayWeight else {
            if (displayWeight.isBlank()) "" else "$displayWeight $weightLabel"
        }
        lengthInput.text = if (lengthUnitText != null) displayLength else {
            if (displayLength.isBlank()) "" else "$displayLength $lengthLabel"
        }

        weightUnitText?.text = weightLabel.uppercase(Locale.getDefault())
        lengthUnitText?.text = lengthLabel.uppercase(Locale.getDefault())
    }

    private fun readLengthUnit(): String {
        return prefs.getString(AppPrefs.KEY_LENGTH_UNIT, "cm") ?: "cm"
    }

    private fun readWeightUnit(): String {
        return prefs.getString(AppPrefs.KEY_WEIGHT_UNIT, "kg") ?: "kg"
    }

    private fun lengthUnitLabel(unit: String): String {
        return when (unit) {
            "mm" -> getString(R.string.unit_mm)
            "inch" -> getString(R.string.unit_inch)
            else -> getString(R.string.unit_cm)
        }
    }

    private fun weightUnitLabel(unit: String): String {
        return when (unit) {
            "lbs" -> getString(R.string.unit_lbs)
            else -> getString(R.string.unit_kg)
        }
    }

    private fun toStoredLengthMm(lengthValue: Float, unit: String): Float {
        return when (unit) {
            "mm" -> lengthValue
            "inch" -> lengthValue * 25.4f
            else -> lengthValue * 10f
        }
    }

    private fun fromStoredLengthMm(lengthMm: Float, unit: String): Float {
        return when (unit) {
            "mm" -> lengthMm
            "inch" -> lengthMm / 25.4f
            else -> lengthMm / 10f
        }
    }

    private fun toStoredWeightKg(weightValue: Float, unit: String): Float {
        return when (unit) {
            "lbs" -> weightValue * 0.45359237f
            else -> weightValue
        }
    }

    private fun fromStoredWeightKg(weightKg: Float, unit: String): Float {
        return when (unit) {
            "lbs" -> weightKg / 0.45359237f
            else -> weightKg
        }
    }

    private fun formatMetricValue(value: Float): String {
        return String.format(Locale.getDefault(), "%.2f", value)
            .trimEnd('0')
            .trimEnd('.')
    }
}

