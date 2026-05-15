package com.raptor.fishai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.raptor.fishai.data.local.FishAiDatabase
import com.raptor.fishai.data.local.PreviousCatchEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DetailAnalyzeActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_IMAGE_URI = "extra_image_uri"
        const val EXTRA_FISH_ID = "extra_fish_id"
        const val EXTRA_FISH_NAME = "extra_fish_name"
        const val EXTRA_SCIENTIFIC_NAME = "extra_scientific_name"
        const val EXTRA_CONFIDENCE_PERCENT = "extra_confidence_percent"
        const val EXTRA_CAPTURE_TIME_MILLIS = "extra_capture_time_millis"
        const val EXTRA_LOCATION_NAME = "extra_location_name"
        const val EXTRA_CAPTURE_TIME_TEXT = "extra_capture_time_text"
        const val EXTRA_LOCATION_TEXT = "extra_location_text"
        const val EXTRA_LATITUDE = "extra_latitude"
        const val EXTRA_LONGITUDE = "extra_longitude"
        const val EXTRA_LENGTH = "extra_length"
        const val EXTRA_WEIGHT = "extra_weight"
        const val EXTRA_FRESHNESS_SCORE = "extra_freshness_score"
        private const val PREFS_FILE = "fish_ai_prefs"
        private const val KEY_LENGTH_UNIT = "length_unit"
        private const val KEY_WEIGHT_UNIT = "weight_unit"
    }

    private val previousCatchDao by lazy { FishAiDatabase.getInstance(applicationContext).previousCatchDao() }
    private val allFishDao by lazy { FishAiDatabase.getInstance(applicationContext).allFishDao() }
    private val prefs by lazy { getSharedPreferences(PREFS_FILE, MODE_PRIVATE) }
    private var currentFreshnessScore: Float? = null
    private var currentFreshnessImageUri: String? = null
    private var currentWeightKg: Float? = null
    private var currentLengthMm: Float? = null
    private var currentFishA: Double? = null
    private var currentFishB: Double? = null

    private val freshnessCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult

            val score = result.data?.getFloatExtra(
                FreshnessCaptureActivity.EXTRA_FRESHNESS_SCORE,
                Float.NaN
            ) ?: Float.NaN
            if (score.isNaN()) return@registerForActivityResult

            currentFreshnessScore = score
            currentFreshnessImageUri = result.data?.getStringExtra(
                FreshnessCaptureActivity.EXTRA_FRESHNESS_IMAGE_URI
            )
            bindFreshnessState()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.detail_analyze)

        val rootView = findViewById<android.view.View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        bindDetailData()
        bindBottomNavigation()
    }

    private fun bindBottomNavigation() {
        BottomNavUi.applySelection(this, R.id.nav_analyze)
        BottomNavUi.bindAskAiComingSoon(this)

        findViewById<View>(R.id.nav_analyze)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_analyze)
            startActivity(Intent(this, AnalyzeActivity::class.java))
            finish()
        }

        findViewById<View>(R.id.nav_history)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_history)
            startActivity(Intent(this, PreviousCatchActivity::class.java))
            finish()
        }

        findViewById<View>(R.id.nav_map)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_map)
            startActivity(Intent(this, MapActivity::class.java))
            finish()
        }
    }

    private fun bindDetailData() {
        val fishImageView = findViewById<ImageView>(R.id.image_verified_fish)
        val fishNameText = findViewById<TextView>(R.id.text_detail_fish_name)
        val scientificNameText = findViewById<TextView>(R.id.text_detail_scientific_name)
        val fishMetaText = findViewById<TextView>(R.id.text_detail_fish_id_confidence)
        val captureDateText = findViewById<TextView>(R.id.text_detail_capture_date)
        val locationNameText = findViewById<TextView>(R.id.text_detail_location_name)
        val noteInput = findViewById<EditText>(R.id.edit_detail_note)
        val saveButton = findViewById<MaterialButton>(R.id.button_save_catch)
        val estimateFreshnessCard = findViewById<android.view.View>(R.id.card_estimate_freshness)
        val calculateWeightCard = findViewById<View>(R.id.card_add_more_pictures)
        val deleteFreshnessButton = findViewById<View>(R.id.button_delete_freshness)

        val imageUriString = intent.getStringExtra(EXTRA_IMAGE_URI)
        val fishId = intent.getIntExtra(EXTRA_FISH_ID, -1)
        val fishName = intent.getStringExtra(EXTRA_FISH_NAME).orEmpty()
        val scientificName = intent.getStringExtra(EXTRA_SCIENTIFIC_NAME).orEmpty()
        val confidencePercent = intent.getFloatExtra(EXTRA_CONFIDENCE_PERCENT, 0f)
        val captureTimeMillis = intent.getLongExtra(EXTRA_CAPTURE_TIME_MILLIS, 0L)
        val locationName = intent.getStringExtra(EXTRA_LOCATION_NAME).orEmpty()
        val captureTimeText = intent.getStringExtra(EXTRA_CAPTURE_TIME_TEXT).orEmpty()
        val locationText = intent.getStringExtra(EXTRA_LOCATION_TEXT).orEmpty()
        val latitude = intent.getDoubleExtra(EXTRA_LATITUDE, Double.NaN)
        val longitude = intent.getDoubleExtra(EXTRA_LONGITUDE, Double.NaN)
        val length = intent.getFloatExtra(EXTRA_LENGTH, Float.NaN)
        val weight = intent.getFloatExtra(EXTRA_WEIGHT, Float.NaN)
        val freshnessScore = intent.getFloatExtra(EXTRA_FRESHNESS_SCORE, Float.NaN)
        currentFreshnessScore = freshnessScore.takeIf { !it.isNaN() }
        currentFreshnessImageUri = null
        currentWeightKg = weight.takeIf { !it.isNaN() }
        currentLengthMm = length.takeIf { !it.isNaN() }

        if (fishId >= 0) {
            Thread {
                val fish = allFishDao.getByFishId(fishId)
                currentFishA = fish?.a?.toDouble()
                currentFishB = fish?.b?.toDouble()
            }.start()
        }

        bindFreshnessState()
        bindWeightState()

        estimateFreshnessCard.setOnClickListener {
            val intent = Intent(this, FreshnessCaptureActivity::class.java).apply {
                currentFreshnessScore?.let { putExtra(FreshnessCaptureActivity.EXTRA_FRESHNESS_SCORE, it) }
                currentFreshnessImageUri?.let { putExtra(FreshnessCaptureActivity.EXTRA_FRESHNESS_IMAGE_URI, it) }
            }
            freshnessCaptureLauncher.launch(intent)
        }

        deleteFreshnessButton.setOnClickListener {
            currentFreshnessScore = null
            currentFreshnessImageUri = null
            bindFreshnessState()
        }

        calculateWeightCard.setOnClickListener {
            showWeightInputDialog()
        }

        if (!imageUriString.isNullOrBlank()) {
            fishImageView.setImageURI(Uri.parse(imageUriString))
        }

        fishNameText.text = fishName.ifBlank { getString(R.string.fish_name_placeholder) }
        scientificNameText.text = scientificName.ifBlank { getString(R.string.scientific_name_placeholder) }

        fishMetaText.text = getString(
            R.string.detail_fish_meta_format,
            confidencePercent
        )

        val resolvedCaptureTime = if (captureTimeMillis > 0L) {
            formatCaptureTime(captureTimeMillis)
        } else {
            captureTimeText.ifBlank { getString(R.string.capture_time_placeholder) }
        }

        captureDateText.text = resolvedCaptureTime

        val locationPlaceholder = getString(R.string.location_placeholder)
        val resolvedLocationName = when {
            locationName.isNotBlank() && locationName != locationPlaceholder -> locationName
            locationText.isNotBlank() && locationText != locationPlaceholder -> locationText
            else -> getString(R.string.location_unavailable)
        }

        locationNameText.text = resolvedLocationName

        saveButton.setOnClickListener {
            if (fishId < 0) {
                Toast.makeText(this, R.string.detail_save_missing_fish, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val userNote = noteInput.text?.toString()?.trim().orEmpty().ifBlank { null }
            val now = System.currentTimeMillis()
            val entry = PreviousCatchEntity(
                fishId = fishId,
                timeDateCreated = if (captureTimeMillis > 0L) captureTimeMillis else now,
                timeDateModified = now,
                locationName = resolvedLocationName,
                folderLocation = resolvedLocationName,
                classificationImageLocation = imageUriString,
                latitude = latitude.takeIf { !it.isNaN() }?.toFloat(),
                longitude = longitude.takeIf { !it.isNaN() }?.toFloat(),
                freshnessImageLocation = currentFreshnessImageUri,
                freshnessScore = currentFreshnessScore,
                aiConfidence = confidencePercent,
                length = currentLengthMm,
                weight = currentWeightKg,
                note = userNote
            )

            saveButton.isEnabled = false
            Thread {
                val isSaved = try {
                    previousCatchDao.insert(entry)
                    true
                } catch (_: Exception) {
                    false
                }

                runOnUiThread {
                    saveButton.isEnabled = true
                    Toast.makeText(
                        this,
                        if (isSaved) R.string.detail_save_success else R.string.detail_save_failed,
                        Toast.LENGTH_SHORT
                    ).show()

                    if (isSaved) {
                        startActivity(
                            Intent(this, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                        )
                        finish()
                    }
                }
            }.start()
        }
    }

    private fun formatCaptureTime(captureTimeMillis: Long): String {
        if (captureTimeMillis <= 0L) return getString(R.string.capture_time_placeholder)
        val formatter = SimpleDateFormat(getString(R.string.capture_time_format), Locale.getDefault())
        return formatter.format(Date(captureTimeMillis))
    }

    private fun bindFreshnessState() {
        val freshnessScoreText = findViewById<TextView>(R.id.text_detail_freshness_score)
        val freshnessStatusText = findViewById<TextView>(R.id.text_detail_freshness_status)
        val freshnessImage = findViewById<ImageView>(R.id.image_detail_freshness)
        val deleteFreshnessButton = findViewById<View>(R.id.button_delete_freshness)
        val score = currentFreshnessScore
        val freshnessImageUri = currentFreshnessImageUri

        if (freshnessImageUri.isNullOrBlank()) {
            freshnessImage.setImageDrawable(null)
            deleteFreshnessButton.visibility = View.GONE
        } else {
            freshnessImage.setImageURI(Uri.parse(freshnessImageUri))
            deleteFreshnessButton.visibility = View.VISIBLE
        }

        if (score == null) {
            freshnessScoreText.text = getString(R.string.freshness_score_placeholder)
            freshnessStatusText.text = getString(R.string.freshness_tap_to_scan)
            return
        }

        freshnessScoreText.text = getString(R.string.freshness_score_value_format, score)
        freshnessStatusText.text = getString(
            R.string.freshness_score_status_format,
            interpretFreshnessScore(score)
        )
    }

    private fun bindWeightState() {
        val weightValueText = findViewById<TextView>(R.id.text_detail_weight_value)
        val lengthValueText = findViewById<TextView>(R.id.text_detail_length_value)
        val weightUnit = readWeightUnit()
        val lengthUnit = readLengthUnit()
        val weightUnitLabel = weightUnitLabel(weightUnit)
        val lengthUnitLabel = lengthUnitLabel(lengthUnit)

        weightValueText.text = if (currentWeightKg == null) {
            getString(R.string.detail_weight_placeholder_with_unit, weightUnitLabel)
        } else {
            getString(
                R.string.detail_weight_value_format,
                fromStoredWeightKg(currentWeightKg!!, weightUnit),
                weightUnitLabel
            )
        }

        lengthValueText.text = if (currentLengthMm == null) {
            getString(R.string.detail_length_placeholder_with_unit, lengthUnitLabel)
        } else {
            getString(
                R.string.detail_length_value_format,
                fromStoredLengthMm(currentLengthMm!!, lengthUnit),
                lengthUnitLabel
            )
        }
    }

    private fun showWeightInputDialog() {
        val lengthUnit = readLengthUnit()
        val weightUnit = readWeightUnit()
        val dialogView = layoutInflater.inflate(R.layout.dialog_estimate_weight, null)
        val helper = dialogView.findViewById<TextView>(R.id.text_weight_dialog_note)
        val lengthLayout = dialogView.findViewById<TextInputLayout>(R.id.input_layout_length)
        val weightLayout = dialogView.findViewById<TextInputLayout>(R.id.input_layout_weight)
        val lengthInput = dialogView.findViewById<TextInputEditText>(R.id.input_length)
        val weightInput = dialogView.findViewById<TextInputEditText>(R.id.input_weight)

        helper.text = getString(
            R.string.detail_weight_input_note_format,
            lengthUnitLabel(lengthUnit),
            weightUnitLabel(weightUnit)
        )
        lengthLayout.hint = "${getString(R.string.detail_length_input_hint)} (${lengthUnitLabel(lengthUnit)})"
        weightLayout.hint = "${getString(R.string.detail_weight_input_hint)} (${weightUnitLabel(weightUnit)})"

        lengthInput.setText(
            currentLengthMm
                ?.let { fromStoredLengthMm(it, lengthUnit) }
                ?.toString()
                .orEmpty()
        )
        weightInput.setText(
            currentWeightKg
                ?.let { fromStoredWeightKg(it, weightUnit) }
                ?.toString()
                .orEmpty()
        )
        lengthInput.setSelection(lengthInput.text?.length ?: 0)
        weightInput.setSelection(weightInput.text?.length ?: 0)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.detail_weight_input_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null)
            .create()

        dialog.setOnShowListener {
            applyDialogButtonColors(dialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val lengthValue = lengthInput.text?.toString()?.trim()?.toFloatOrNull()?.takeIf { it > 0f }
                val weightValue = weightInput.text?.toString()?.trim()?.toFloatOrNull()?.takeIf { it > 0f }

                if (lengthValue == null && weightValue == null) {
                    Toast.makeText(this, R.string.detail_weight_invalid, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                val resolvedLengthMm = lengthValue?.let { toStoredLengthMm(it, lengthUnit) }
                val resolvedWeightKg = when {
                    weightValue != null -> toStoredWeightKg(weightValue, weightUnit)
                    resolvedLengthMm != null -> estimateWeightKgFromLengthMm(resolvedLengthMm)
                    else -> null
                }

                if (weightValue == null && resolvedLengthMm != null && resolvedWeightKg == null) {
                    Toast.makeText(this, R.string.detail_formula_unavailable, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                resolvedLengthMm?.let { currentLengthMm = it }
                resolvedWeightKg?.let { currentWeightKg = it }
                bindWeightState()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun applyDialogButtonColors(dialog: AlertDialog) {
        val typedValue = TypedValue()
        val readableColor = if (theme.resolveAttribute(com.google.android.material.R.attr.colorPrimary, typedValue, true)) {
            if (typedValue.resourceId != 0) {
                ContextCompat.getColor(this, typedValue.resourceId)
            } else {
                typedValue.data
            }
        } else {
            ContextCompat.getColor(this, R.color.accent_orange)
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(readableColor)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(readableColor)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(readableColor)
    }

    private fun estimateWeightKgFromLengthMm(lengthMm: Float): Float? {
        val a = currentFishA ?: return null
        val b = currentFishB ?: return null

        // LWR constants typically use length in cm and output in grams.
        val lengthCm = lengthMm / 10.0
        val weightGrams = a * Math.pow(lengthCm, b)
        return (weightGrams / 1000.0).toFloat()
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

    private fun readLengthUnit(): String {
        return prefs.getString(KEY_LENGTH_UNIT, "cm") ?: "cm"
    }

    private fun readWeightUnit(): String {
        return prefs.getString(KEY_WEIGHT_UNIT, "kg") ?: "kg"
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


    private fun interpretFreshnessScore(score: Float): String {
        return when {
            score < 0.4f -> getString(R.string.freshness_level_low)
            score < 0.8f -> getString(R.string.freshness_level_medium)
            else -> getString(R.string.freshness_level_high)
        }
    }

}

