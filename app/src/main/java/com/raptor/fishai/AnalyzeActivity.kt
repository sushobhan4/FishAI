package com.raptor.fishai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Surface
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.raptor.fishai.data.local.AllFishEntity
import com.raptor.fishai.data.local.FishAiDatabase
import com.google.android.material.button.MaterialButton
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

class AnalyzeActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_URI = "extra_source_uri"
        const val EXTRA_REANALYZE_COMPACT_MODE = "extra_reanalyze_compact_mode"
        const val EXTRA_RESULT_FISH_ID = "extra_result_fish_id"
        const val EXTRA_RESULT_FISH_NAME = "extra_result_fish_name"
        const val EXTRA_RESULT_SCIENTIFIC_NAME = "extra_result_scientific_name"
        const val EXTRA_RESULT_CONFIDENCE_PERCENT = "extra_result_confidence_percent"
        const val EXTRA_RESULT_IMAGE_URI = "extra_result_image_uri"
        private const val EXTRA_CROP_ERROR = "extra_crop_error"
    }

    private enum class UiState {
        CAPTURE,
        CAPTURING,
        READY_TO_ANALYZE,
        ANALYZING,
        ANALYZED
    }

    private lateinit var previewView: PreviewView
    private lateinit var selectedImageView: ImageView
    private lateinit var buttonGallery: View
    private lateinit var buttonShutter: View
    private lateinit var buttonAnalyze: MaterialButton
    private lateinit var buttonRetry: View
    private lateinit var buttonRetryDetail: View
    private lateinit var captureControls: View
    private lateinit var analyzeControls: LinearLayout
    private lateinit var resultText: TextView
    private lateinit var fishDetailSection: View
    private lateinit var buttonEditCorrect: View
    private lateinit var buttonConfirmSpecies: View
    private lateinit var fishNameText: TextView
    private lateinit var scientificNameText: TextView
    private lateinit var factsText: TextView
    private lateinit var confidenceText: TextView
    private lateinit var locationNameText: TextView
    private lateinit var captureTimeText: TextView
    private lateinit var buttonEditLocation: ImageButton
    private lateinit var confidenceSection: View
    private lateinit var factsLabel: TextView
    private lateinit var speciesActionsSection: View
    private lateinit var geolocationSection: View
    private lateinit var captureTimeSection: View

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var isStartingCamera: Boolean = false
    private var isCaptureInProgress: Boolean = false
    private var selectedImageUri: Uri? = null
    private var uiState: UiState = UiState.CAPTURE
    private var classifier: TFLiteClassifier? = null
    private val fishDao by lazy { FishAiDatabase.getInstance(applicationContext).allFishDao() }
    private var modelInitError: String? = null
    @Volatile
    private var isModelInitializing: Boolean = true
    private var captureTimeMillis: Long = 0L
    private var capturePlaceName: String = ""
    private var captureLatitude: Double? = null
    private var captureLongitude: Double? = null
    private var isManualLocationOverride: Boolean = false
    private var currentPredictedFish: AllFishEntity? = null
    private var selectedFishOverride: AllFishEntity? = null
    private var currentPredictedCommonName: String = ""
    private var currentConfidencePercent: Float = 0f
    private var fishCatalogCache: List<AllFishEntity>? = null
    private var isReanalyzeCompactMode: Boolean = false
    private var isQuickClassifyMode: Boolean = false

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCameraPreview()
            } else {
                showToast(getString(R.string.camera_permission_required))
            }
        }

    private val galleryPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult

            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some providers do not allow persistable grants; reading can still work.
            }

            launchSquareCrop(uri)
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val locationAllowed = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (locationAllowed) {
                fetchCaptureLocationAsync()
            } else {
                capturePlaceName = getString(R.string.location_permission_denied)
                bindCaptureMetadata()
            }
        }

    private val cropLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val outputUri = result.data?.data ?: return@registerForActivityResult
                showSelectedImage(outputUri)
                return@registerForActivityResult
            }

            val cropError = result.data?.getStringExtra(EXTRA_CROP_ERROR)
            if (!cropError.isNullOrBlank()) {
                showToast(cropError)
            }
        }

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

            isManualLocationOverride = true
            captureLatitude = latitude
            captureLongitude = longitude
            capturePlaceName = locationName
            bindCaptureMetadata()
        }

    private val fishLabelById by lazy { loadFishLabelsFromSqlAsset() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_analyze)
        isReanalyzeCompactMode = intent.getBooleanExtra(EXTRA_REANALYZE_COMPACT_MODE, false)
        isQuickClassifyMode = intent.getBooleanExtra("extra_quick_classify_mode", false)

        val rootView = findViewById<View>(R.id.analyze_root)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        previewView = findViewById(R.id.camera_preview)
        selectedImageView = findViewById(R.id.captured_image)
        buttonGallery = findViewById(R.id.button_gallery)
        buttonShutter = findViewById(R.id.button_shutter)
        buttonAnalyze = findViewById(R.id.button_analyze_image)
        buttonRetry = findViewById(R.id.button_retry)
        buttonRetryDetail = findViewById(R.id.button_retry_detail)
        captureControls = findViewById(R.id.capture_controls)
        analyzeControls = findViewById(R.id.analyze_controls)
        resultText = findViewById(R.id.analysis_result)
        fishDetailSection = findViewById(R.id.fish_detail_section)
        buttonEditCorrect = findViewById(R.id.button_edit_correct)
        buttonConfirmSpecies = findViewById(R.id.button_confirm_species)
        fishNameText = findViewById(R.id.text_fish_name)
        scientificNameText = findViewById(R.id.text_scientific_name)
        factsText = findViewById(R.id.text_fish_facts)
        confidenceText = findViewById(R.id.text_ai_confidence)
        locationNameText = findViewById(R.id.text_location_name)
        captureTimeText = findViewById(R.id.text_capture_time)
        buttonEditLocation = findViewById(R.id.button_edit_location)
        confidenceSection = findViewById(R.id.section_ai_confidence)
        factsLabel = findViewById(R.id.label_fish_facts)
        speciesActionsSection = findViewById(R.id.section_species_actions)
        geolocationSection = findViewById(R.id.section_geolocation)
        captureTimeSection = findViewById(R.id.section_capture_time)

        buttonAnalyze.isEnabled = false
        resetFishDetailPlaceholders()
        bindBottomNavigation()
        initializeClassifierAsync()

        buttonGallery.setOnClickListener {
            galleryPickerLauncher.launch(arrayOf("image/*"))
        }

        buttonShutter.setOnClickListener {
            captureFromCamera()
        }

        buttonAnalyze.setOnClickListener {
            analyzeSelectedImage()
        }

        buttonRetry.setOnClickListener {
            resetToCaptureState()
        }

        buttonRetryDetail.setOnClickListener {
            resetToCaptureState()
        }

        buttonEditCorrect.setOnClickListener {
            onEditCorrectPressed()
        }

        buttonConfirmSpecies.setOnClickListener {
            onConfirmSpeciesPressed()
        }

        buttonEditLocation.setOnClickListener {
            openManualLocationPicker()
        }

        val sourceUri = intent.getParcelableExtra<Uri>(EXTRA_SOURCE_URI)
        applyReanalyzeCompactModeUi()

        if (sourceUri != null && isReanalyzeCompactMode) {
            showSelectedImage(sourceUri)
        } else {
            updateUi(UiState.CAPTURE)
            if (sourceUri != null) {
                launchSquareCrop(sourceUri)
            }
        }
    }

    private fun bindBottomNavigation() {
        BottomNavUi.applySelection(this, R.id.nav_analyze)
        BottomNavUi.bindAskAiComingSoon(this)

        findViewById<View>(R.id.nav_map)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_map)
            startActivity(Intent(this, MapActivity::class.java))
            finish()
        }

        findViewById<View>(R.id.nav_history)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_history)
            startActivity(Intent(this, PreviousCatchActivity::class.java))
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        if (uiState == UiState.CAPTURE) {
            ensureCameraReady()
        }
    }

    override fun onStop() {
        super.onStop()
        cameraProvider?.unbindAll()
        imageCapture = null
        isStartingCamera = false
    }

    override fun onDestroy() {
        classifier?.close()
        super.onDestroy()
    }


    private fun ensureCameraReady() {
        if (hasCameraPermission()) {
            startCameraPreview()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCameraPreview() {
        if (isStartingCamera || imageCapture != null) return
        isStartingCamera = true

        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener(
            {
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    this.cameraProvider = cameraProvider
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }

                    imageCapture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setTargetRotation(previewView.display?.rotation ?: Surface.ROTATION_0)
                        .setJpegQuality(90)
                        .build()

                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        this,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageCapture
                    )
                } catch (e: Exception) {
                    showToast(e.localizedMessage ?: getString(R.string.camera_initializing))
                } finally {
                    isStartingCamera = false
                }
            },
            ContextCompat.getMainExecutor(this)
        )
    }

    private fun captureFromCamera() {
        if (isCaptureInProgress) return

        val captureUseCase = imageCapture
        if (captureUseCase == null) {
            ensureCameraReady()
            showToast(getString(R.string.camera_initializing))
            return
        }

        isCaptureInProgress = true
        buttonShutter.isEnabled = false
        buttonShutter.animate().scaleX(0.9f).scaleY(0.9f).setDuration(70).withEndAction {
            buttonShutter.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
        }.start()

        showFrozenPreviewFrame()

        val captureStartMs = SystemClock.elapsedRealtime()

        val outputFile = createTempImageFile("capture")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(outputFile).build()

        captureUseCase.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    val elapsedMs = SystemClock.elapsedRealtime() - captureStartMs
                    Log.d("AnalyzeActivity", "Capture finished in ${elapsedMs}ms")

                    val capturedUri = FileProvider.getUriForFile(
                        this@AnalyzeActivity,
                        "$packageName.fileprovider",
                        outputFile
                    )
                    isCaptureInProgress = false
                    showSelectedImage(capturedUri)
                }

                override fun onError(exception: ImageCaptureException) {
                    isCaptureInProgress = false
                    buttonShutter.isEnabled = true
                    resetToCaptureState()
                    showToast(exception.localizedMessage ?: getString(R.string.capture_failed))
                }
            }
        )
    }

    private fun showFrozenPreviewFrame() {
        val snapshot = previewView.bitmap ?: return
        selectedImageUri = null
        selectedImageView.setImageBitmap(snapshot)
        resultText.text = ""
        updateUi(UiState.CAPTURING)
    }

    private fun launchSquareCrop(sourceUri: Uri) {
        val cropIntent = Intent().apply {
            setClassName(packageName, "$packageName.CropActivity")
            putExtra(EXTRA_SOURCE_URI, sourceUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }

        cropLauncher.launch(cropIntent)
    }

    private fun showSelectedImage(uri: Uri) {
        selectedImageUri = uri
        selectedImageView.setImageURI(uri)
        resultText.text = ""
        if (!isReanalyzeCompactMode && !isQuickClassifyMode) {
            primeCaptureMetadata()
        }
        updateUi(UiState.READY_TO_ANALYZE)
    }

    private fun updateUi(newState: UiState) {
        uiState = newState

        val isCaptureState = newState == UiState.CAPTURE
        val isCapturing = newState == UiState.CAPTURING
        val isAnalyzing = newState == UiState.ANALYZING
        val isAnalyzed = newState == UiState.ANALYZED
        val isReadyToAnalyze = newState == UiState.READY_TO_ANALYZE

        previewView.visibility = if (isCaptureState) View.VISIBLE else View.GONE
        selectedImageView.visibility = if (isCaptureState) View.GONE else View.VISIBLE

        captureControls.visibility = if (isCaptureState) View.VISIBLE else View.GONE
        analyzeControls.visibility = if (isReadyToAnalyze || isAnalyzing || isAnalyzed) View.VISIBLE else View.GONE
        fishDetailSection.visibility = if (isAnalyzed) View.VISIBLE else View.GONE

        resultText.visibility = if (isAnalyzing || isAnalyzed || (isReadyToAnalyze && resultText.text.isNotEmpty())) View.VISIBLE else View.GONE

        // Show top retry only when NOT analyzed (e.g. before clicking Analyze)
        buttonRetry.visibility = if (isReadyToAnalyze || isAnalyzing) View.VISIBLE else View.GONE
        // Show detail retry ONLY when analyzed
        buttonRetryDetail.visibility = if (isAnalyzed) View.VISIBLE else View.GONE

        // Hide "Analyze" button once result is shown
        buttonAnalyze.visibility = if (isAnalyzed) View.GONE else View.VISIBLE

        buttonAnalyze.isEnabled =
            !isAnalyzing && !isCapturing && !isModelInitializing && classifier != null && selectedImageUri != null
        buttonRetry.isEnabled = !isAnalyzing && !isCapturing
        buttonGallery.isEnabled = !isAnalyzing && !isCapturing
        buttonShutter.isEnabled = !isAnalyzing && !isCapturing && !isCaptureInProgress

        if (isCaptureState) {
            ensureCameraReady()
        }
    }

    private fun resolvePredictedFish(predictedClassIndex: Int): AllFishEntity? {
        fishDao.getByFishId(predictedClassIndex)?.let { return it }

        // Some exported models use 1-based class IDs while our DB is 0-based.
        if (predictedClassIndex > 0) {
            fishDao.getByFishId(predictedClassIndex - 1)?.let { return it }
        }

        val allFish = fishDao.getAll()
        if (allFish.isEmpty()) return null

        return when {
            predictedClassIndex in allFish.indices -> allFish[predictedClassIndex]
            predictedClassIndex - 1 in allFish.indices -> allFish[predictedClassIndex - 1]
            else -> null
        }
    }

    private fun loadFishLabelsFromSqlAsset(): Map<Int, String> {
        val pattern = Pattern.compile("VALUES \\((\\d+), '([^']*)'")
        return try {
            assets.open("allFish.sql").bufferedReader().useLines { lines ->
                buildMap {
                    lines.forEach { line ->
                        val matcher = pattern.matcher(line)
                        if (matcher.find()) {
                            val id = matcher.group(1)?.toIntOrNull() ?: return@forEach
                            val commonName = matcher.group(2).orEmpty()
                            if (commonName.isNotBlank()) {
                                put(id, commonName)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("AnalyzeActivity", "Failed to load labels from allFish.sql", e)
            emptyMap()
        }
    }

    private fun resolveFishCommonName(predictedClassIndex: Int, fish: AllFishEntity?): String {
        fish?.commonName?.takeIf { it.isNotBlank() }?.let { return it }

        fishLabelById[predictedClassIndex]?.let { return it }
        if (predictedClassIndex > 0) {
            fishLabelById[predictedClassIndex - 1]?.let { return it }
        }

        return "Unknown fish"
    }

    private fun analyzeSelectedImage() {
        if (isModelInitializing) {
            showToast("Model is still initializing. Please wait.")
            return
        }

        val imageUri = selectedImageUri
        if (imageUri == null) {
            showToast(getString(R.string.select_image_first))
            return
        }

        val modelClassifier = classifier
        if (modelClassifier == null) {
            val error = modelInitError ?: getString(R.string.model_not_initialized)
            showToast(error)
            return
        }

        resultText.text = getString(R.string.analysis_in_progress)
        updateUi(UiState.ANALYZING)

        Thread {
            val result = modelClassifier.classifyImageFromUri(imageUri)
            val fish = result?.let { resolvePredictedFish(it.first) }
            runOnUiThread {
                if (result == null) {
                    val reason = modelClassifier.lastInferenceError
                    val isNotFish = reason?.contains("Not a fish", ignoreCase = true) == true
                    
                    if (isNotFish) {
                        currentPredictedCommonName = "Not a fish"
                        currentPredictedFish = null
                        currentConfidencePercent = 0f
                        bindFishDetail(
                            commonName = currentPredictedCommonName,
                            scientificName = getString(R.string.previous_catch_value_unknown),
                            confidencePercent = 0f,
                            facts = getString(R.string.previous_catch_value_unknown)
                        )
                        resultText.text = buildString {
                            append(getString(R.string.analysis_in_progress))
                            append(" ")
                            append(modelClassifier.lastInferenceTimeMs)
                            append(" ms")
                        }
                        updateUi(UiState.ANALYZED)
                    } else {
                        resultText.text = "Inference failed"
                        updateUi(UiState.READY_TO_ANALYZE)
                        showToast(
                            if (reason.isNullOrBlank()) getString(R.string.inference_failed)
                            else "Inference failed: $reason"
                        )
                    }
                    return@runOnUiThread
                }

                resultText.text = buildString {
                    append(getString(R.string.analysis_in_progress))
                    append(" ")
                    append(modelClassifier.lastInferenceTimeMs)
                    append(" ms")
                }
                currentPredictedFish = fish
                selectedFishOverride = null
                currentPredictedCommonName = resolveFishCommonName(result.first, fish)
                currentConfidencePercent = result.second * 100f
                bindFishDetail(
                    commonName = currentPredictedCommonName,
                    scientificName = fish?.scientificName,
                    confidencePercent = currentConfidencePercent,
                    facts = fish?.facts
                )
                updateUi(UiState.ANALYZED)
            }
        }.start()
    }

    private fun resetToCaptureState() {
        selectedImageUri = null
        selectedImageView.setImageDrawable(null)
        resultText.text = ""
        currentPredictedFish = null
        selectedFishOverride = null
        currentPredictedCommonName = ""
        currentConfidencePercent = 0f
        resetFishDetailPlaceholders()
        updateUi(UiState.CAPTURE)
    }

    private fun onEditCorrectPressed() {
        if (uiState != UiState.ANALYZED) {
            showToast(getString(R.string.analyze_before_edit))
            return
        }

        val cachedCatalog = fishCatalogCache
        if (!cachedCatalog.isNullOrEmpty()) {
            showFishPickerDialog(cachedCatalog)
            return
        }

        Thread {
            val catalog = loadCatalogForPicker()
            runOnUiThread {
                if (catalog.isEmpty()) {
                    showToast(getString(R.string.fish_catalog_unavailable))
                    return@runOnUiThread
                }
                fishCatalogCache = catalog
                showFishPickerDialog(catalog)
            }
        }.start()
    }

    private fun loadCatalogForPicker(): List<AllFishEntity> {
        val daoCatalog = fishDao.getAll()
        if (daoCatalog.isNotEmpty()) return daoCatalog

        // Fallback to labels parsed from assets when DB seed has not completed yet.
        return fishLabelById.entries
            .sortedBy { it.key }
            .map { (id, commonName) ->
                AllFishEntity(
                    fishId = id,
                    commonName = commonName,
                    scientificName = "",
                    a = null,
                    b = null,
                    facts = null
                )
            }
    }

    private fun showFishPickerDialog(catalog: List<AllFishEntity>) {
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
            .setTitle(R.string.edit_correct)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            val selectedFish = filtered.getOrNull(position) ?: return@setOnItemClickListener
            selectedFishOverride = selectedFish
            bindFishDetail(
                commonName = selectedFish.commonName,
                scientificName = selectedFish.scientificName.takeIf { it.isNotBlank() },
                confidencePercent = currentConfidencePercent,
                facts = selectedFish.facts
            )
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

    private fun onConfirmSpeciesPressed() {
        if (uiState != UiState.ANALYZED) {
            showToast(getString(R.string.analyze_before_confirm))
            return
        }

        if (isQuickClassifyMode) {
            resetToCaptureState()
            showToast("Quick classify complete")
            return
        }

        val imageUri = selectedImageUri
        if (imageUri == null) {
            showToast(getString(R.string.select_image_first))
            return
        }

        val finalFish = selectedFishOverride ?: currentPredictedFish
        val finalCommonName = finalFish?.commonName
            ?: currentPredictedCommonName
                .takeIf { it.isNotBlank() }
            ?: getString(R.string.fish_name_placeholder)

        val finalScientificName = finalFish?.scientificName
            ?: scientificNameText.text.toString()
                .takeIf { it.isNotBlank() }
            ?: getString(R.string.scientific_name_placeholder)

        if (isReanalyzeCompactMode) {
            val resultIntent = Intent().apply {
                putExtra(EXTRA_RESULT_FISH_ID, finalFish?.fishId ?: -1)
                putExtra(EXTRA_RESULT_FISH_NAME, finalCommonName)
                putExtra(EXTRA_RESULT_SCIENTIFIC_NAME, finalScientificName)
                putExtra(EXTRA_RESULT_CONFIDENCE_PERCENT, currentConfidencePercent)
                putExtra(EXTRA_RESULT_IMAGE_URI, imageUri.toString())
            }
            setResult(RESULT_OK, resultIntent)
            finish()
            return
        }

        val detailIntent = Intent(this, DetailAnalyzeActivity::class.java).apply {
            putExtra(DetailAnalyzeActivity.EXTRA_IMAGE_URI, imageUri.toString())
            putExtra(DetailAnalyzeActivity.EXTRA_FISH_ID, finalFish?.fishId ?: -1)
            putExtra(DetailAnalyzeActivity.EXTRA_FISH_NAME, finalCommonName)
            putExtra(DetailAnalyzeActivity.EXTRA_SCIENTIFIC_NAME, finalScientificName)
            putExtra(DetailAnalyzeActivity.EXTRA_CONFIDENCE_PERCENT, currentConfidencePercent)
            putExtra(DetailAnalyzeActivity.EXTRA_CAPTURE_TIME_MILLIS, captureTimeMillis)
            putExtra(DetailAnalyzeActivity.EXTRA_LOCATION_NAME, capturePlaceName)
            putExtra(DetailAnalyzeActivity.EXTRA_CAPTURE_TIME_TEXT, captureTimeText.text.toString())
            putExtra(DetailAnalyzeActivity.EXTRA_LOCATION_TEXT, locationNameText.text.toString())
            putExtra(DetailAnalyzeActivity.EXTRA_LENGTH, Float.NaN)
            putExtra(DetailAnalyzeActivity.EXTRA_WEIGHT, Float.NaN)
            putExtra(DetailAnalyzeActivity.EXTRA_FRESHNESS_SCORE, Float.NaN)
            captureLatitude?.let { putExtra(DetailAnalyzeActivity.EXTRA_LATITUDE, it) }
            captureLongitude?.let { putExtra(DetailAnalyzeActivity.EXTRA_LONGITUDE, it) }
        }

        startActivity(detailIntent)
    }

    private fun bindFishDetail(
        commonName: String,
        scientificName: String?,
        confidencePercent: Float,
        facts: String?
    ) {
        fishNameText.text = commonName.uppercase(Locale.getDefault())
        scientificNameText.text = scientificName?.takeIf { it.isNotBlank() }
            ?: getString(R.string.scientific_name_placeholder)
        factsText.text = facts?.takeIf { it.isNotBlank() }
            ?: getString(R.string.fish_facts_placeholder)
        confidenceText.text = getString(R.string.ai_confidence_format, confidencePercent)
        updateSpeciesActionButtons(commonName)
        if (!isQuickClassifyMode) {
            bindCaptureMetadata()
        }
    }

    private fun resetFishDetailPlaceholders() {
        fishNameText.text = getString(R.string.fish_name_placeholder)
        scientificNameText.text = getString(R.string.scientific_name_placeholder)
        factsText.text = getString(R.string.fish_facts_placeholder)
        confidenceText.text = getString(R.string.ai_confidence_placeholder)
        updateSpeciesActionButtons(null)
        captureTimeMillis = 0L
        capturePlaceName = getString(R.string.location_placeholder)
        captureLatitude = null
        captureLongitude = null
        isManualLocationOverride = false
        if (!isQuickClassifyMode) {
            bindCaptureMetadata()
        }
    }

    private fun isNoFishSpecies(commonName: String?): Boolean {
        val normalized = commonName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalized == "no fish" || normalized == "nofish" || normalized == "no_fish" || normalized == "no-fish" || normalized == "not a fish"
    }

    private fun updateSpeciesActionButtons(commonName: String?) {
        val noFish = isNoFishSpecies(commonName)
        buttonConfirmSpecies.visibility = if (noFish) View.GONE else View.VISIBLE

        val params = buttonEditCorrect.layoutParams as? LinearLayout.LayoutParams ?: return
        val defaultEndMarginPx = (resources.displayMetrics.density * 8f + 0.5f).toInt()
        params.marginEnd = if (noFish) 0 else defaultEndMarginPx
        buttonEditCorrect.layoutParams = params
    }

    private fun applyReanalyzeCompactModeUi() {
        if (isQuickClassifyMode) {
            confidenceSection.visibility = View.VISIBLE
            scientificNameText.visibility = View.VISIBLE
            factsLabel.visibility = View.VISIBLE
            factsText.visibility = View.VISIBLE
            geolocationSection.visibility = View.GONE
            captureTimeSection.visibility = View.GONE
            buttonEditCorrect.visibility = View.GONE
            buttonConfirmSpecies.visibility = View.GONE
            return
        }

        if (!isReanalyzeCompactMode) return

        confidenceSection.visibility = View.GONE
        scientificNameText.visibility = View.GONE
        factsLabel.visibility = View.GONE
        factsText.visibility = View.GONE
        geolocationSection.visibility = View.GONE
        captureTimeSection.visibility = View.GONE
    }

    private fun primeCaptureMetadata() {
        captureTimeMillis = System.currentTimeMillis()
        capturePlaceName = getString(R.string.location_placeholder)
        captureLatitude = null
        captureLongitude = null
        isManualLocationOverride = false
        bindCaptureMetadata()
        requestCaptureLocationIfNeeded()
    }

    private fun openManualLocationPicker() {
        val pickerIntent = Intent(this, LocationPickerActivity::class.java).apply {
            captureLatitude?.let { putExtra(LocationPickerActivity.EXTRA_INITIAL_LATITUDE, it) }
            captureLongitude?.let { putExtra(LocationPickerActivity.EXTRA_INITIAL_LONGITUDE, it) }
        }
        manualLocationPickerLauncher.launch(pickerIntent)
    }

    private fun bindCaptureMetadata() {
        captureTimeText.text = if (captureTimeMillis <= 0L) {
            getString(R.string.capture_time_placeholder)
        } else {
            val formatter = SimpleDateFormat(getString(R.string.capture_time_format), Locale.getDefault())
            formatter.format(Date(captureTimeMillis))
        }

        locationNameText.text = capturePlaceName.ifBlank { getString(R.string.location_unavailable) }
        
        // Always try to show coordinates if they exist (added back as requested for fish detail section)
        val coordinatesText = findViewById<TextView>(R.id.text_coordinates)
        if (coordinatesText != null) {
            coordinatesText.text = if (captureLatitude != null && captureLongitude != null) {
                getString(R.string.coordinates_format, captureLatitude, captureLongitude)
            } else {
                getString(R.string.coordinates_placeholder)
            }
        }
    }

    private fun requestCaptureLocationIfNeeded() {
        if (hasAnyLocationPermission()) {
            fetchCaptureLocationAsync()
            return
        }

        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun fetchCaptureLocationAsync() {
        Thread {
            val location = getBestLastKnownLocation()
            val placeName = if (location == null) {
                getString(R.string.location_unavailable)
            } else {
                resolvePlaceName(location.latitude, location.longitude)
            }

            runOnUiThread {
                if (isManualLocationOverride) return@runOnUiThread
                capturePlaceName = placeName
                captureLatitude = location?.latitude
                captureLongitude = location?.longitude
                bindCaptureMetadata()
            }
        }.start()
    }

    private fun getBestLastKnownLocation(): Location? {
        val locationManager = getSystemService(LocationManager::class.java) ?: return null
        val providers = try {
            locationManager.getProviders(true)
        } catch (_: Exception) {
            emptyList()
        }

        var bestLocation: Location? = null
        providers.forEach { provider ->
            val lastKnown = try {
                locationManager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            }

            if (lastKnown != null && (bestLocation == null || lastKnown.accuracy < bestLocation.accuracy)) {
                bestLocation = lastKnown
            }
        }
        return bestLocation
    }

    private fun resolvePlaceName(latitude: Double, longitude: Double): String {
        if (!Geocoder.isPresent()) return getString(R.string.location_unavailable)

        return try {
            val geocoder = Geocoder(this, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(latitude, longitude, 1)
            val address = addresses?.firstOrNull()
            address?.locality
                ?: address?.subAdminArea
                ?: address?.adminArea
                ?: address?.countryName
                ?: getString(R.string.location_unavailable)
        } catch (e: Exception) {
            Log.w("AnalyzeActivity", "Unable to resolve place name", e)
            getString(R.string.location_unavailable)
        }
    }

    private fun createTempImageFile(prefix: String): File {
        val imageDir = File(filesDir, "analysis_images")
        if (!imageDir.exists()) {
            imageDir.mkdirs()
        }

        return File.createTempFile("${prefix}_", ".jpg", imageDir)
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasAnyLocationPermission(): Boolean {
        val fineGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val coarseGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        return fineGranted || coarseGranted
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun initializeClassifierAsync() {
        isModelInitializing = true
        Thread {
            val loadedClassifier = try {
                TFLiteClassifier(this).also {
                    modelInitError = it.initializationError
                }
            } catch (e: Exception) {
                modelInitError = e.localizedMessage ?: e.javaClass.simpleName
                Log.e("AnalyzeActivity", "Failed to initialize TFLite classifier", e)
                null
            }

            runOnUiThread {
                classifier = loadedClassifier
                isModelInitializing = false
                updateUi(uiState)

                if (classifier == null || modelInitError != null) {
                    showToast("Model init failed: ${modelInitError ?: "unknown error"}")
                }
            }
        }.start()
    }
}
