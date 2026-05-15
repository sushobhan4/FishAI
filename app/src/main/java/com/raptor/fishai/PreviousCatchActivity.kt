package com.raptor.fishai

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.raptor.fishai.data.local.FishAiDatabase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PreviousCatchActivity : AppCompatActivity() {

    companion object {
        private const val PREFS_FILE = "fish_ai_prefs"
        private const val KEY_LENGTH_UNIT = "length_unit"
        private const val KEY_WEIGHT_UNIT = "weight_unit"
    }

    private lateinit var listPreviousCatch: RecyclerView
    private lateinit var textEmpty: TextView
    private lateinit var searchInput: EditText
    private lateinit var adapter: PreviousCatchAdapter
    private var allRows: List<PreviousCatchUiModel> = emptyList()

    private val db by lazy { FishAiDatabase.getInstance(applicationContext) }
    private val prefs by lazy { getSharedPreferences(PREFS_FILE, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_previous_catch)

        val rootView = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        listPreviousCatch = findViewById(R.id.list_previous_catch)
        textEmpty = findViewById(R.id.text_previous_catch_empty)
        searchInput = findViewById(R.id.input_previous_catch_search)

        adapter = PreviousCatchAdapter(
            items = emptyList(),
            onCardClick = { item -> openPreview(item.catchId) },
            onEditClick = { item -> openEdit(item.catchId) },
            onDeleteClick = { item -> deleteCatch(item.catchId) },
            onNavigateClick = { item -> openNavigation(item) }
        )
        listPreviousCatch.layoutManager = LinearLayoutManager(this)
        listPreviousCatch.adapter = adapter

        findViewById<View>(R.id.button_previous_catch_search).setOnClickListener { applyFilter() }
        searchInput.setOnEditorActionListener { _, _, _ ->
            applyFilter()
            true
        }

        bindBottomNavigation()
    }

    private fun bindBottomNavigation() {
        BottomNavUi.applySelection(this, R.id.nav_history)
        BottomNavUi.bindAskAiComingSoon(this)

        findViewById<View>(R.id.nav_analyze)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_analyze)
            startActivity(Intent(this, AnalyzeActivity::class.java))
            finish()
        }

        findViewById<View>(R.id.nav_map)?.setOnClickListener {
            BottomNavUi.applySelection(this, R.id.nav_map)
            startActivity(Intent(this, MapActivity::class.java))
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        loadPreviousCatch()
    }

    private fun loadPreviousCatch() {
        Thread {
            val catches = db.previousCatchDao().getAll()
            val fishById = db.allFishDao().getAll().associateBy { it.fishId }
            val lengthUnit = readLengthUnit()
            val weightUnit = readWeightUnit()

            val rows = catches.map { entry ->
                val fish = fishById[entry.fishId]
                val displayName = fish?.commonName?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.fish_name_placeholder)
                val scientificName = fish?.scientificName?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.scientific_name_placeholder)

                val captureTime = formatDate(entry.timeDateCreated)
                val location = entry.locationName
                    ?.takeIf { it.isNotBlank() }
                    ?: entry.folderLocation
                    ?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.location_unavailable)

                PreviousCatchUiModel(
                    catchId = entry.catchId,
                    imageUri = entry.classificationImageLocation,
                    fishName = displayName,
                    scientificName = scientificName,
                    weightValue = formatWeight(entry.weight, weightUnit),
                    lengthValue = formatLength(entry.length, lengthUnit),
                    captureDate = captureTime,
                    locationLabel = location,
                    hasNavigableLocation = entry.latitude != null && entry.longitude != null,
                    latitude = entry.latitude?.toDouble(),
                    longitude = entry.longitude?.toDouble()
                )
            }

            runOnUiThread {
                allRows = rows
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val query = searchInput.text?.toString()?.trim().orEmpty()
        val filteredRows = if (query.isBlank()) {
            allRows
        } else {
            allRows.filter { it.fishName.contains(query, ignoreCase = true) }
        }

        adapter.submitList(filteredRows)
        val hasItems = filteredRows.isNotEmpty()
        textEmpty.text = if (allRows.isEmpty()) {
            getString(R.string.previous_catch_empty)
        } else {
            getString(R.string.previous_catch_no_match)
        }
        textEmpty.visibility = if (hasItems) View.GONE else View.VISIBLE
        listPreviousCatch.visibility = if (hasItems) View.VISIBLE else View.GONE
    }

    private fun deleteCatch(catchId: Int) {
        Thread {
            val deletedRows = try {
                db.previousCatchDao().deleteByCatchId(catchId)
            } catch (_: Exception) {
                0
            }

            runOnUiThread {
                if (deletedRows > 0) {
                    Toast.makeText(this, R.string.delete_catch_success, Toast.LENGTH_SHORT).show()
                    loadPreviousCatch()
                } else {
                    Toast.makeText(this, R.string.delete_catch_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun openEdit(catchId: Int) {
        startActivity(
            Intent(this, EditCatchActivity::class.java).apply {
                putExtra(EditCatchActivity.EXTRA_CATCH_ID, catchId)
                putExtra(EditCatchActivity.EXTRA_PREVIEW_MODE, false)
            }
        )
    }

    private fun openPreview(catchId: Int) {
        startActivity(
            Intent(this, EditCatchActivity::class.java).apply {
                putExtra(EditCatchActivity.EXTRA_CATCH_ID, catchId)
                putExtra(EditCatchActivity.EXTRA_PREVIEW_MODE, true)
            }
        )
    }

    private fun openNavigation(item: PreviousCatchUiModel) {
        val latitude = item.latitude ?: return
        val longitude = item.longitude ?: return

        startActivity(
            Intent(this, MapActivity::class.java).apply {
                putExtra(MapActivity.EXTRA_NAVIGATE_TO_LATITUDE, latitude)
                putExtra(MapActivity.EXTRA_NAVIGATE_TO_LONGITUDE, longitude)
                putExtra(MapActivity.EXTRA_NAVIGATE_TO_LABEL, item.locationLabel)
            }
        )
    }

    private fun formatDate(timeMillis: Long): String {
        if (timeMillis <= 0L) return getString(R.string.capture_time_placeholder)
        val formatter = SimpleDateFormat(getString(R.string.capture_time_format), Locale.getDefault())
        return formatter.format(Date(timeMillis))
    }

    private fun formatWeight(storedWeightKg: Float?, unit: String): String {
        val unitLabel = weightUnitLabel(unit)
        if (storedWeightKg == null) return "-- $unitLabel"
        val converted = fromStoredWeightKg(storedWeightKg, unit)
        return String.format(Locale.getDefault(), "%.2f %s", converted, unitLabel)
    }

    private fun formatLength(storedLengthMm: Float?, unit: String): String {
        val unitLabel = lengthUnitLabel(unit)
        if (storedLengthMm == null) return "-- $unitLabel"
        val converted = fromStoredLengthMm(storedLengthMm, unit)
        return String.format(Locale.getDefault(), "%.2f %s", converted, unitLabel)
    }

    private fun fromStoredLengthMm(lengthMm: Float, unit: String): Float {
        return when (unit) {
            "mm" -> lengthMm
            "inch" -> lengthMm / 25.4f
            else -> lengthMm / 10f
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
}
