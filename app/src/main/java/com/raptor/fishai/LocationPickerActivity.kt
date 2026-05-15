package com.raptor.fishai

import android.content.Intent
import android.location.Geocoder
import android.os.Bundle
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.MapPosition
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.download.TileDownloadLayer
import org.mapsforge.map.layer.download.tilesource.OpenStreetMapMapnik
import java.util.Locale

class LocationPickerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_LATITUDE = "extra_initial_latitude"
        const val EXTRA_INITIAL_LONGITUDE = "extra_initial_longitude"
        const val EXTRA_SELECTED_LATITUDE = "extra_selected_latitude"
        const val EXTRA_SELECTED_LONGITUDE = "extra_selected_longitude"
        const val EXTRA_SELECTED_LOCATION_NAME = "extra_selected_location_name"
    }

    private lateinit var mapView: MapView
    private lateinit var searchInput: EditText
    private lateinit var searchButton: MaterialButton
    private lateinit var saveButton: MaterialButton

    private var tileCache: TileCache? = null
    private var tileDownloadLayer: TileDownloadLayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidGraphicFactory.createInstance(application)
        enableEdgeToEdge()
        setContentView(R.layout.activity_location_picker)

        val root = findViewById<android.view.View>(R.id.location_picker_root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        mapView = findViewById(R.id.location_picker_map)
        searchInput = findViewById(R.id.input_location_search)
        searchButton = findViewById(R.id.button_search_location)
        saveButton = findViewById(R.id.button_save_manual_location)

        findViewById<ImageView>(R.id.center_pin).setColorFilter(ContextCompat.getColor(this, R.color.map_pin_red))

        setupMapView()
        bindSearch()
        bindSave()
    }

    override fun onDestroy() {
        tileDownloadLayer?.onDestroy()
        tileCache?.destroy()
        mapView.destroyAll()
        AndroidGraphicFactory.clearResourceMemoryCache()
        super.onDestroy()
    }

    private fun setupMapView() {
        mapView.setBuiltInZoomControls(true)
        mapView.isClickable = true
        mapView.mapScaleBar.isVisible = true

        OpenStreetMapMapnik.INSTANCE.userAgent = BuildConfig.OSM_USER_AGENT

        tileCache = AndroidUtil.createTileCache(
            this,
            "mapsforge_picker_cache",
            mapView.model.displayModel.tileSize,
            1f,
            mapView.model.frameBufferModel.overdrawFactor
        )

        tileDownloadLayer = TileDownloadLayer(
            tileCache,
            mapView.model.mapViewPosition,
            OpenStreetMapMapnik.INSTANCE,
            AndroidGraphicFactory.INSTANCE
        )

        mapView.layerManager.layers.add(tileDownloadLayer)
        tileDownloadLayer?.start()

        val initialLat = intent.getDoubleExtra(EXTRA_INITIAL_LATITUDE, Double.NaN)
        val initialLon = intent.getDoubleExtra(EXTRA_INITIAL_LONGITUDE, Double.NaN)
        val initialPosition = if (!initialLat.isNaN() && !initialLon.isNaN()) {
            MapPosition(LatLong(initialLat, initialLon), 14.toByte())
        } else {
            MapPosition(LatLong(20.5937, 78.9629), 5.toByte())
        }
        mapView.model.mapViewPosition.mapPosition = initialPosition
    }

    private fun bindSearch() {
        searchButton.setOnClickListener {
            val query = searchInput.text?.toString()?.trim().orEmpty()
            if (query.isBlank()) {
                Toast.makeText(this, R.string.location_search_hint, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            Thread {
                val coordinates = geocodeLocationName(query)
                runOnUiThread {
                    if (coordinates == null) {
                        Toast.makeText(this, R.string.location_search_not_found, Toast.LENGTH_SHORT).show()
                    } else {
                        mapView.model.mapViewPosition.mapPosition = MapPosition(
                            LatLong(coordinates.first, coordinates.second),
                            15.toByte()
                        )
                    }
                }
            }.start()
        }
    }

    private fun bindSave() {
        saveButton.setOnClickListener {
            val center = mapView.model.mapViewPosition.mapPosition.latLong
            saveButton.isEnabled = false

            Thread {
                val locationName = resolvePlaceName(center.latitude, center.longitude)
                runOnUiThread {
                    saveButton.isEnabled = true
                    setResult(
                        RESULT_OK,
                        Intent().apply {
                            putExtra(EXTRA_SELECTED_LATITUDE, center.latitude)
                            putExtra(EXTRA_SELECTED_LONGITUDE, center.longitude)
                            putExtra(EXTRA_SELECTED_LOCATION_NAME, locationName)
                        }
                    )
                    finish()
                }
            }.start()
        }
    }

    private fun geocodeLocationName(query: String): Pair<Double, Double>? {
        if (!Geocoder.isPresent()) return null
        return try {
            val geocoder = Geocoder(this, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocationName(query, 1)
            val first = addresses?.firstOrNull() ?: return null
            first.latitude to first.longitude
        } catch (_: Exception) {
            null
        }
    }

    private fun resolvePlaceName(latitude: Double, longitude: Double): String {
        if (!Geocoder.isPresent()) {
            return getString(R.string.coordinates_format, latitude, longitude)
        }

        return try {
            val geocoder = Geocoder(this, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocation(latitude, longitude, 1)
            val address = addresses?.firstOrNull()
            address?.locality
                ?: address?.subAdminArea
                ?: address?.adminArea
                ?: address?.countryName
                ?: getString(R.string.coordinates_format, latitude, longitude)
        } catch (_: Exception) {
            getString(R.string.coordinates_format, latitude, longitude)
        }
    }
}

