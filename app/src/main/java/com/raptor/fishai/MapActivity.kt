package com.raptor.fishai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.Geocoder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import com.google.android.material.button.MaterialButton
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.raptor.fishai.data.local.FishAiDatabase
import org.mapsforge.core.model.LatLong
import org.mapsforge.core.model.MapPosition
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.download.TileDownloadLayer
import org.mapsforge.map.layer.download.tilesource.OpenStreetMapMapnik
import org.mapsforge.map.layer.overlay.Marker
import org.mapsforge.map.layer.overlay.Polyline
import org.mapsforge.core.graphics.Style
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MapActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NAVIGATE_TO_LATITUDE = "extra_navigate_to_latitude"
        const val EXTRA_NAVIGATE_TO_LONGITUDE = "extra_navigate_to_longitude"
        const val EXTRA_NAVIGATE_TO_LABEL = "extra_navigate_to_label"
    }

    private data class PlaceSuggestion(
        val label: String,
        val latitude: Double,
        val longitude: Double
    )

    private lateinit var mapView: MapView
    private lateinit var mapSearchInput: EditText
    private lateinit var mapSearchButton: View
    private lateinit var suggestionsContainer: View
    private lateinit var suggestionsList: ListView
    private lateinit var suggestionsAdapter: ArrayAdapter<String>
    private val suggestionItems = mutableListOf<PlaceSuggestion>()
    private val suggestionLabels = mutableListOf<String>()
    private val db by lazy { FishAiDatabase.getInstance(applicationContext) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val searchExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mapDataExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val routeExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var tileCache: TileCache? = null
    private var tileDownloadLayer: TileDownloadLayer? = null
    private var hasCatchMarkers: Boolean = false
    private val catchMarkers = mutableListOf<Marker>()
    private var userMarker: Marker? = null
    private var destinationMarker: Marker? = null
    private var navigationPolyline: Polyline? = null
    private var destinationLatLong: LatLong? = null
    private var isNavigationMode: Boolean = false
    private var hasStartedRealtimeTracking: Boolean = false
    private var locationManager: LocationManager? = null
    private var isRouteRequestInFlight: Boolean = false
    private var lastRouteRequestTimeMs: Long = 0L
    private var lastRoutedOrigin: LatLong? = null
    private var pendingSuggestionRunnable: Runnable? = null
    private var latestSearchRequestId: Int = 0
    private var isMapScreenDestroyed: Boolean = false
    private lateinit var exitNavigationButton: MaterialButton
    private val arrivalThresholdMeters = 20f
    private val locationUpdateListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val userLatLong = LatLong(location.latitude, location.longitude)
            updateUserMarker(userLatLong, centerMap = false)
            updateNavigationPath(userLatLong)
        }
    }
    private val mapPinSizePx: Int by lazy {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 28f, resources.displayMetrics).toInt()
    }
    private val catchPinSizePx: Int by lazy {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 64f, resources.displayMetrics).toInt()
    }
    private val destinationPinSizePx: Int by lazy {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 52f, resources.displayMetrics).toInt()
    }
    private val destinationPinVerticalOffsetPx: Int by lazy {
        bottomPinAnchorOffset(destinationPinSizePx)
    }
    private val routeStrokeWidthPx: Float by lazy {
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 4f, resources.displayMetrics)
    }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val hasLocationPermission = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (hasLocationPermission) {
                addCurrentLocationMarkerIfAvailable(centerMap = true)
                startRealtimeLocationUpdatesIfNavigating()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidGraphicFactory.createInstance(application)
        enableEdgeToEdge()
        setContentView(R.layout.activity_map)

        val rootView = findViewById<View>(R.id.map_root)
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootView)

        mapView = findViewById(R.id.map_view)
        mapSearchInput = findViewById(R.id.input_map_search)
        mapSearchButton = findViewById(R.id.button_search_map)
        suggestionsContainer = findViewById(R.id.map_suggestions_container)
        suggestionsList = findViewById(R.id.list_map_suggestions)
        exitNavigationButton = findViewById(R.id.button_exit_navigation)

        resolveNavigationDestinationFromIntent()

        setupMapView()
        bindBottomNavigation()
        bindLocateMeButton()
        bindMapSearch()
        bindMapZoomControls()
        placeNavigationDestinationMarkerIfNeeded()
        bindExitNavigationButton()

        if (isNavigationMode) {
            enterNavigationMode()
        } else {
            loadCatchMarkers()
        }
    }

    override fun onDestroy() {
        isMapScreenDestroyed = true
        pendingSuggestionRunnable?.let(mainHandler::removeCallbacks)
        stopRealtimeLocationUpdates()
        tileDownloadLayer?.onDestroy()
        tileCache?.destroy()
        searchExecutor.shutdownNow()
        mapDataExecutor.shutdownNow()
        routeExecutor.shutdownNow()
        mapView.destroyAll()
        AndroidGraphicFactory.clearResourceMemoryCache()
        super.onDestroy()
    }

    private fun setupMapView() {
        mapView.setBuiltInZoomControls(false)
        mapView.isClickable = true
        mapView.mapScaleBar.isVisible = true

        configureTileSourceForPolicyCompliance()

        tileCache = AndroidUtil.createTileCache(
            this,
            "mapsforge_cache",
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
        maybeWarnIfKnownBlockedUserAgent()

        mapView.model.mapViewPosition.mapPosition = MapPosition(LatLong(20.5937, 78.9629), 5.toByte())
    }

    private fun configureTileSourceForPolicyCompliance() {
        OpenStreetMapMapnik.INSTANCE.userAgent = BuildConfig.OSM_USER_AGENT
    }

    private fun maybeWarnIfKnownBlockedUserAgent() {
        // Intentionally no-op: map screen avoids toast-based notifications.
    }

    private fun bindBottomNavigation() {
        BottomNavUi.applySelection(this, R.id.nav_map)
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
    }

    private fun bindLocateMeButton() {
        findViewById<View>(R.id.button_locate_me)?.setOnClickListener {
            if (!isLocationServiceEnabled()) {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        putExtra(MainActivity.EXTRA_FOCUS_LOCATION_ENABLE, true)
                    }
                )
                finish()
                return@setOnClickListener
            }

            if (hasLocationPermission()) {
                addCurrentLocationMarkerIfAvailable(centerMap = true)
                startRealtimeLocationUpdatesIfNavigating()
            } else {
                requestLocationAccessIfNeeded()
            }
        }
    }

    private fun bindMapZoomControls() {
        findViewById<View>(R.id.button_zoom_in)?.setOnClickListener {
            zoomMapBy(1)
        }
        findViewById<View>(R.id.button_zoom_out)?.setOnClickListener {
            zoomMapBy(-1)
        }
    }

    private fun zoomMapBy(delta: Int) {
        val currentPosition = mapView.model.mapViewPosition.mapPosition
        val nextZoom = (currentPosition.zoomLevel.toInt() + delta).coerceIn(3, 20).toByte()
        mapView.model.mapViewPosition.mapPosition = MapPosition(currentPosition.latLong, nextZoom)
    }

    private fun resolveNavigationDestinationFromIntent() {
        val latitude = intent.getDoubleExtra(EXTRA_NAVIGATE_TO_LATITUDE, Double.NaN)
        val longitude = intent.getDoubleExtra(EXTRA_NAVIGATE_TO_LONGITUDE, Double.NaN)
        if (!latitude.isNaN() && !longitude.isNaN()) {
            destinationLatLong = LatLong(latitude, longitude)
            isNavigationMode = true
        }
    }

    private fun bindExitNavigationButton() {
        exitNavigationButton.setOnClickListener {
            exitNavigationMode()
        }
    }

    private fun enterNavigationMode() {
        hideCatchMarkers()
        exitNavigationButton.visibility = View.VISIBLE
        requestLocationAccessIfNeeded()
    }

    private fun exitNavigationMode() {
        isNavigationMode = false
        stopRealtimeLocationUpdates()
        clearRouteLayers()
        exitNavigationButton.visibility = View.GONE
        loadCatchMarkers()
    }

    private fun clearRouteLayers() {
        navigationPolyline?.let { mapView.layerManager.layers.remove(it) }
        navigationPolyline = null
        destinationMarker?.let { mapView.layerManager.layers.remove(it) }
        destinationMarker = null
        destinationLatLong = null
        lastRoutedOrigin = null
        isRouteRequestInFlight = false
    }

    private fun hideCatchMarkers() {
        catchMarkers.forEach { mapView.layerManager.layers.remove(it) }
        hasCatchMarkers = false
    }

    private fun placeNavigationDestinationMarkerIfNeeded() {
        val destination = destinationLatLong ?: return
        destinationMarker?.let { mapView.layerManager.layers.remove(it) }

        destinationMarker = Marker(
            destination,
            markerBitmapForRes(
                R.drawable.destination_pin,
                targetSizePx = destinationPinSizePx
            ),
            0,
            destinationPinVerticalOffsetPx
        )
        mapView.layerManager.layers.add(destinationMarker)
    }

    private fun bindMapSearch() {
        suggestionsAdapter = ArrayAdapter(
            this,
            R.layout.item_map_suggestion,
            suggestionLabels
        )
        suggestionsList.adapter = suggestionsAdapter

        mapSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty().trim()
                if (query.length < 2) {
                    latestSearchRequestId++
                    pendingSuggestionRunnable?.let(mainHandler::removeCallbacks)
                    clearSuggestions()
                    return
                }
                schedulePlaceSuggestions(query)
            }
        })

        suggestionsList.setOnItemClickListener { _, _, position, _ ->
            val suggestion = suggestionItems.getOrNull(position) ?: return@setOnItemClickListener
            mapSearchInput.setText(suggestion.label)
            mapSearchInput.setSelection(suggestion.label.length)
            moveMapTo(suggestion.latitude, suggestion.longitude, 15.toByte())
            clearSuggestions()
            hideKeyboard()
        }

        mapSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submitMapSearch()
                true
            } else {
                false
            }
        }

        mapSearchButton.setOnClickListener {
            submitMapSearch()
        }
    }

    private fun schedulePlaceSuggestions(query: String) {
        pendingSuggestionRunnable?.let(mainHandler::removeCallbacks)
        val request = Runnable {
            fetchPlaceSuggestions(query, centerOnFirst = false)
        }
        pendingSuggestionRunnable = request
        mainHandler.postDelayed(request, 350L)
    }

    private fun submitMapSearch() {
        val query = mapSearchInput.text?.toString().orEmpty().trim()
        if (query.isBlank()) return

        pendingSuggestionRunnable?.let(mainHandler::removeCallbacks)
        hideKeyboard()
        fetchPlaceSuggestions(query, centerOnFirst = true)
    }

    private fun fetchPlaceSuggestions(query: String, centerOnFirst: Boolean) {
        val requestId = ++latestSearchRequestId
        mapSearchButton.isEnabled = false

        searchExecutor.execute {
            val results = searchLocationSuggestions(query)
            runOnUiThread {
                if (isMapScreenDestroyed || requestId != latestSearchRequestId) return@runOnUiThread
                if (!centerOnFirst && mapSearchInput.text?.toString().orEmpty().trim() != query) {
                    mapSearchButton.isEnabled = true
                    return@runOnUiThread
                }

                mapSearchButton.isEnabled = true
                suggestionItems.clear()
                suggestionItems.addAll(results)

                suggestionLabels.clear()
                suggestionLabels.addAll(results.map { it.label })
                suggestionsAdapter.notifyDataSetChanged()

                suggestionsContainer.visibility = if (results.isEmpty()) View.GONE else View.VISIBLE

                if (results.isNotEmpty() && centerOnFirst) {
                    val first = results.first()
                    moveMapTo(first.latitude, first.longitude, 15.toByte())
                }
            }
        }
    }

    private fun searchLocationSuggestions(query: String): List<PlaceSuggestion> {
        if (!Geocoder.isPresent()) return emptyList()
        return try {
            val geocoder = Geocoder(this, Locale.getDefault())
            @Suppress("DEPRECATION")
            val addresses = geocoder.getFromLocationName(query, 5).orEmpty()

            val unique = LinkedHashMap<String, PlaceSuggestion>()
            addresses.forEach { address ->
                val latitude = address.latitude
                val longitude = address.longitude
                val label = listOf(
                    address.featureName,
                    address.locality,
                    address.subAdminArea,
                    address.adminArea,
                    address.countryName
                )
                    .filterNot { it.isNullOrBlank() }
                    .joinToString(", ")
                    .ifBlank { getString(R.string.location_unavailable) }

                val key = "$label|$latitude|$longitude"
                unique.putIfAbsent(
                    key,
                    PlaceSuggestion(label, latitude, longitude)
                )
            }
            unique.values.take(5)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun moveMapTo(latitude: Double, longitude: Double, zoom: Byte) {
        mapView.model.mapViewPosition.mapPosition = MapPosition(LatLong(latitude, longitude), zoom)
    }

    private fun clearSuggestions() {
        suggestionItems.clear()
        suggestionLabels.clear()
        if (::suggestionsAdapter.isInitialized) {
            suggestionsAdapter.notifyDataSetChanged()
        }
        if (::suggestionsContainer.isInitialized) {
            suggestionsContainer.visibility = View.GONE
        }
    }

    private fun hideKeyboard() {
        val inputMethodManager = getSystemService(InputMethodManager::class.java) ?: return
        inputMethodManager.hideSoftInputFromWindow(mapSearchInput.windowToken, 0)
        mapSearchInput.clearFocus()
    }

    private fun requestLocationAccessIfNeeded() {
        if (hasLocationPermission()) {
            addCurrentLocationMarkerIfAvailable(centerMap = true)
            startRealtimeLocationUpdatesIfNavigating()
            return
        }

        locationPermissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun isLocationServiceEnabled(): Boolean {
        val manager = getSystemService(LocationManager::class.java) ?: return false
        return try {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) {
            false
        }
    }

    private fun addCurrentLocationMarkerIfAvailable(centerMap: Boolean) {
        val location = getBestLastKnownLocation() ?: return
        val latLong = LatLong(location.latitude, location.longitude)

        updateUserMarker(latLong, centerMap)
        updateNavigationPath(latLong)
    }

    private fun updateUserMarker(latLong: LatLong, centerMap: Boolean) {
        userMarker?.let { mapView.layerManager.layers.remove(it) }

        val marker = Marker(
            latLong,
            markerBitmapForRes(
                R.drawable.map_pin_user,
                targetSizePx = mapPinSizePx
            ),
            0,
            0
        )
        userMarker = marker
        mapView.layerManager.layers.add(marker)

        if (centerMap || (!hasCatchMarkers && !isNavigationMode)) {
            mapView.model.mapViewPosition.mapPosition = MapPosition(latLong, 14.toByte())
        }
    }

    @Suppress("MissingPermission")
    private fun startRealtimeLocationUpdatesIfNavigating() {
        if (destinationLatLong == null || hasStartedRealtimeTracking || !hasLocationPermission()) return

        val manager = getSystemService(LocationManager::class.java) ?: return
        locationManager = manager
        hasStartedRealtimeTracking = true

        try {
            manager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                2000L,
                3f,
                locationUpdateListener
            )
        } catch (_: Exception) {
            // Silent by design for map UI.
        }

        try {
            manager.requestLocationUpdates(
                LocationManager.NETWORK_PROVIDER,
                2000L,
                3f,
                locationUpdateListener
            )
        } catch (_: Exception) {
            // Silent by design for map UI.
        }
    }

    private fun stopRealtimeLocationUpdates() {
        val manager = locationManager ?: return
        try {
            manager.removeUpdates(locationUpdateListener)
        } catch (_: Exception) {
            // Silent by design for map UI.
        }
        hasStartedRealtimeTracking = false
        locationManager = null
    }

    private fun updateNavigationPath(userLatLong: LatLong) {
        val destination = destinationLatLong ?: return

        val distance = FloatArray(1)
        Location.distanceBetween(
            userLatLong.latitude,
            userLatLong.longitude,
            destination.latitude,
            destination.longitude,
            distance
        )
        if (distance[0] <= arrivalThresholdMeters) {
            exitNavigationMode()
            return
        }

        maybeFetchRoadRoute(userLatLong, destination)

        // Keep key navigation layers visible above catch markers.
        destinationMarker?.let {
            mapView.layerManager.layers.remove(it)
            mapView.layerManager.layers.add(it)
        }
        navigationPolyline?.let {
            mapView.layerManager.layers.remove(it)
            mapView.layerManager.layers.add(it)
        }
        bringUserMarkerToFront()
    }

    private fun maybeFetchRoadRoute(origin: LatLong, destination: LatLong) {
        val now = System.currentTimeMillis()
        if (isRouteRequestInFlight) return
        if (now - lastRouteRequestTimeMs < 2500L) return

        val lastOrigin = lastRoutedOrigin
        if (lastOrigin != null) {
            val movedMeters = FloatArray(1)
            Location.distanceBetween(
                lastOrigin.latitude,
                lastOrigin.longitude,
                origin.latitude,
                origin.longitude,
                movedMeters
            )
            if (movedMeters[0] < 8f) return
        }

        isRouteRequestInFlight = true
        lastRouteRequestTimeMs = now
        lastRoutedOrigin = origin

        routeExecutor.execute {
            val routedPoints = fetchRoadRoute(origin, destination)
            runOnUiThread {
                if (isMapScreenDestroyed || !isNavigationMode || destinationLatLong != destination) {
                    isRouteRequestInFlight = false
                    return@runOnUiThread
                }
                if (routedPoints.size >= 2) {
                    drawNavigationPolyline(routedPoints)
                } else {
                    lastRoutedOrigin = null
                }
                isRouteRequestInFlight = false
            }
        }
    }

    private fun fetchRoadRoute(origin: LatLong, destination: LatLong): List<LatLong> {
        return try {
            val url =
                "https://router.project-osrm.org/route/v1/driving/" +
                    "${origin.longitude},${origin.latitude};${destination.longitude},${destination.latitude}" +
                    "?overview=full&geometries=geojson&alternatives=false&steps=false"
            val response = (URL(url).openConnection() as HttpURLConnection).run {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
                setRequestProperty("User-Agent", BuildConfig.OSM_USER_AGENT)
                setRequestProperty("Accept", "application/json")

                try {
                    if (responseCode !in 200..299) return emptyList()
                    inputStream.bufferedReader().use { it.readText() }
                } finally {
                    disconnect()
                }
            }
            val json = JSONObject(response)
            val routes = json.optJSONArray("routes") ?: return emptyList()
            val firstRoute = routes.optJSONObject(0) ?: return emptyList()
            val geometry = firstRoute.optJSONObject("geometry") ?: return emptyList()
            decodeGeoJsonLineString(geometry.optJSONArray("coordinates") ?: return emptyList())
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun drawNavigationPolyline(points: List<LatLong>) {
        if (navigationPolyline == null) {
            val paint = AndroidGraphicFactory.INSTANCE.createPaint().apply {
                setColor(ContextCompat.getColor(this@MapActivity, R.color.route_line))
                setStrokeWidth(routeStrokeWidthPx)
                setStyle(Style.STROKE)
            }
            navigationPolyline = Polyline(paint, AndroidGraphicFactory.INSTANCE)
            mapView.layerManager.layers.add(navigationPolyline)
        }

        navigationPolyline?.latLongs?.apply {
            clear()
            addAll(points)
        }
    }

    private fun decodeGeoJsonLineString(coordinates: JSONArray): List<LatLong> {
        val points = mutableListOf<LatLong>()
        for (index in 0 until coordinates.length()) {
            val coordinate = coordinates.optJSONArray(index) ?: continue
            if (coordinate.length() < 2) continue
            val longitude = coordinate.optDouble(0, Double.NaN)
            val latitude = coordinate.optDouble(1, Double.NaN)
            if (!latitude.isNaN() && !longitude.isNaN()) {
                points += LatLong(latitude, longitude)
            }
        }
        return points
    }

    private fun loadCatchMarkers() {
        catchMarkers.forEach { mapView.layerManager.layers.remove(it) }
        catchMarkers.clear()
        if (isNavigationMode) return

        mapDataExecutor.execute {
            val catchesWithCoordinates = db.previousCatchDao().getAllWithCoordinates()

            runOnUiThread {
                if (isMapScreenDestroyed || isNavigationMode) return@runOnUiThread
                if (catchesWithCoordinates.isEmpty()) {
                    hasCatchMarkers = false
                    return@runOnUiThread
                }

                val positions = mutableListOf<LatLong>()
                val usedHues = mutableSetOf<Int>()
                catchesWithCoordinates.forEach { catchEntry ->
                    val latitude = catchEntry.latitude?.toDouble() ?: return@forEach
                    val longitude = catchEntry.longitude?.toDouble() ?: return@forEach
                    val latLong = LatLong(latitude, longitude)
                    positions += latLong

                    val marker = Marker(
                        latLong,
                        markerBitmapForRes(
                            R.drawable.map_pin,
                            targetSizePx = catchPinSizePx,
                            tintColor = catchTintForId(catchEntry.catchId, usedHues)
                        ),
                        0,
                        bottomPinAnchorOffset(catchPinSizePx)
                    )
                    mapView.layerManager.layers.add(marker)
                    catchMarkers += marker
                }

                bringUserMarkerToFront()

                hasCatchMarkers = positions.isNotEmpty()
                if (!hasCatchMarkers) return@runOnUiThread

                val center = averageCenter(positions)
                val zoom = if (positions.size == 1) 12.toByte() else 9.toByte()
                mapView.model.mapViewPosition.mapPosition = MapPosition(center, zoom)
            }
        }
    }

    private fun markerBitmapForRes(
        drawableRes: Int,
        targetSizePx: Int? = null,
        tintColor: Int? = null
    ) =
        AndroidGraphicFactory.convertToBitmap(
            checkNotNull(ContextCompat.getDrawable(this, drawableRes)) {
                "Missing marker drawable: $drawableRes"
            }.let { drawable ->
                val baseBitmap = drawableToBitmap(drawable, targetSizePx)
                val finalBitmap = if (tintColor == null) {
                    baseBitmap
                } else {
                    val tinted = Bitmap.createBitmap(
                        baseBitmap.width,
                        baseBitmap.height,
                        Bitmap.Config.ARGB_8888
                    )
                    val canvas = Canvas(tinted)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
                    }
                    canvas.drawBitmap(baseBitmap, 0f, 0f, paint)
                    tinted
                }
                BitmapDrawable(resources, finalBitmap)
            }
        )

    private fun drawableToBitmap(drawable: Drawable, targetSizePx: Int?): Bitmap {
        val width = targetSizePx ?: drawable.intrinsicWidth.coerceAtLeast(1)
        val height = targetSizePx ?: drawable.intrinsicHeight.coerceAtLeast(1)

        if (drawable is BitmapDrawable && targetSizePx == null) {
            return drawable.bitmap
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun bottomPinAnchorOffset(markerSizePx: Int): Int = -(markerSizePx / 2)

    private fun catchTintForId(catchId: Int, usedHues: MutableSet<Int>): Int {
        val stableSeed = catchId.takeIf { it > 0 } ?: (usedHues.size + 1)
        var hueBucket = (stableSeed * 47) % 360
        while (!usedHues.add(hueBucket) && usedHues.size < 360) {
            hueBucket = (hueBucket + 37) % 360
        }
        val hue = hueBucket.toFloat()
        return Color.HSVToColor(floatArrayOf(hue, 0.78f, 0.95f))
    }

    private fun bringUserMarkerToFront() {
        userMarker?.let { marker ->
            mapView.layerManager.layers.remove(marker)
            mapView.layerManager.layers.add(marker)
        }
    }

    private fun averageCenter(points: List<LatLong>): LatLong {
        val latitude = points.map { it.latitude }.average()
        val longitude = points.map { it.longitude }.average()
        return LatLong(latitude, longitude)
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
}



