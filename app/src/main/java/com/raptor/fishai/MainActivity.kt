package com.raptor.fishai

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.graphics.Rect
import android.util.TypedValue
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText
import com.raptor.fishai.data.local.FishAiDatabase
import com.raptor.fishai.data.local.PreviousCatchEntity
import com.raptor.fishai.data.local.RecommendationEntity
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FOCUS_LOCATION_ENABLE = "extra_focus_location_enable"
    }

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var gestureDetector: GestureDetector
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var drawerUserNameText: TextView
    private lateinit var greetUserNameText: TextView
    private lateinit var drawerProfileImage: ImageView
    private lateinit var greetImage: ImageView
    private lateinit var locationSection: View
    private lateinit var recommendationSection: View
    private lateinit var recommendationRecycler: RecyclerView
    private lateinit var recommendationAdapter: RecommendationAdapter
    private var ignoreDrawerGestureForCurrentTouch: Boolean = false
    private var touchDownRawX: Float = 0f
    private var touchDownRawY: Float = 0f
    private var isDrawerSwipeInProgress: Boolean = false
    private var didCancelChildTouchForSwipe: Boolean = false
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val recommendationScrollHandler = Handler(Looper.getMainLooper())
    private var recommendationAutoScrollIndex: Int = 0
    private val recommendationAutoScrollRunnable = object : Runnable {
        override fun run() {
            if (!::recommendationRecycler.isInitialized) return
            val count = recommendationAdapter.itemCount
            if (count <= 1) return

            recommendationAutoScrollIndex = (recommendationAutoScrollIndex + 1) % count
            recommendationRecycler.smoothScrollToPosition(recommendationAutoScrollIndex)
            recommendationScrollHandler.postDelayed(this, 3500L)
        }
    }

    private val db by lazy { FishAiDatabase.getInstance(applicationContext) }
    private val previousCatchDao by lazy { db.previousCatchDao() }
    private val recommendationDao by lazy { db.recommendationDao() }

    private var profileImageUri: Uri? = null
    private var pendingProfileImageUri: Uri? = null
    private var profilePreviewTarget: ImageView? = null

    private val profileCropLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) {
                val cropError = result.data?.getStringExtra(CropActivity.EXTRA_CROP_ERROR)
                if (!cropError.isNullOrBlank()) {
                    Toast.makeText(this, cropError, Toast.LENGTH_SHORT).show()
                }
                return@registerForActivityResult
            }

            val croppedUri = result.data?.data ?: return@registerForActivityResult
            pendingProfileImageUri = croppedUri
            profilePreviewTarget?.setImageURI(croppedUri)
        }

    private val profileImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult

        try {
            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some providers do not allow persistable grants; direct URI usage still works.
        }

        if (isSquareImage(uri)) {
            pendingProfileImageUri = uri
            profilePreviewTarget?.setImageURI(uri)
            return@registerForActivityResult
        }

        profileCropLauncher.launch(CropActivity.createIntent(this, uri))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences(AppPrefs.PREFS_FILE, Context.MODE_PRIVATE)
        AppCompatDelegate.setDefaultNightMode(readThemeMode())

        super.onCreate(savedInstanceState)

        if (!prefs.getBoolean(AppPrefs.KEY_PROFILE_SETUP_COMPLETE, false)) {
            startActivity(Intent(this, FirstLaunchSetupActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawer_layout)
        val mainView = findViewById<android.view.View>(R.id.main)

        // Disable default edge swipe completely
        drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)

        // Insets
        if (mainView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(mainView) { v, insets ->
                val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                v.setPadding(insetsToApply.left, insetsToApply.top, insetsToApply.right, insetsToApply.bottom)
                insets
            }
        }

        // Gesture detector
        gestureDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {

                private val SWIPE_THRESHOLD = 80
                private val SWIPE_VELOCITY_THRESHOLD = 80

                override fun onDown(e: MotionEvent): Boolean {
                    return true // IMPORTANT: must return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {

                    if (e1 == null) return false

                    val diffX = e2.x - e1.x
                    val diffY = e2.y - e1.y

                    if (abs(diffX) > abs(diffY)) {
                        if (abs(diffX) > SWIPE_THRESHOLD &&
                            abs(velocityX) > SWIPE_VELOCITY_THRESHOLD) {

                            if (diffX > 0) {
                                // LEFT → RIGHT → OPEN
                                if (!drawerLayout.isDrawerOpen(GravityCompat.START)) {
                                    drawerLayout.openDrawer(GravityCompat.START)
                                }
                            } else {
                                // RIGHT → LEFT → CLOSE
                                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                                    drawerLayout.closeDrawer(GravityCompat.START)
                                }
                            }
                            return true
                        }
                    }
                    return false
                }
            })

        drawerUserNameText = findViewById(R.id.drawer_user_name)
        greetUserNameText = findViewById(R.id.userName)
        drawerProfileImage = findViewById(R.id.profile_image)
        greetImage = findViewById(R.id.greetImage)
        locationSection = findViewById(R.id.location_section)
        recommendationSection = findViewById(R.id.recommendation_section)
        recommendationRecycler = findViewById(R.id.recycler_recommendations)

        setupGreeting()
        loadProfileFromPreferences()
        bindDrawerActions()
        bindHomeActions()
        bindRecommendationSection()
        bindLocationSection()
        bindBottomNavigation()
        applyProfileToUi()
        updateLocationSectionVisibility()
        maybeFocusLocationEnableSection(intent.getBooleanExtra(EXTRA_FOCUS_LOCATION_ENABLE, false))
        refreshRecommendations()
    }

    override fun onStart() {
        super.onStart()
        startRecommendationAutoScroll()
    }

    override fun onResume() {
        super.onResume()
        updateLocationSectionVisibility()
        refreshRecommendations()
    }

    override fun onStop() {
        stopRecommendationAutoScroll()
        super.onStop()
    }

    // 🔥 THIS IS THE KEY PART (GLOBAL TOUCH HANDLING)
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ignoreDrawerGestureForCurrentTouch = isTouchInsideView(recommendationSection, ev)
                touchDownRawX = ev.rawX
                touchDownRawY = ev.rawY
                isDrawerSwipeInProgress = false
                didCancelChildTouchForSwipe = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!ignoreDrawerGestureForCurrentTouch && !isDrawerSwipeInProgress) {
                    val diffX = ev.rawX - touchDownRawX
                    val diffY = ev.rawY - touchDownRawY
                    val isHorizontalSwipe = kotlin.math.abs(diffX) > touchSlop && kotlin.math.abs(diffX) > kotlin.math.abs(diffY)

                    if (isHorizontalSwipe) {
                        isDrawerSwipeInProgress = true
                        if (!didCancelChildTouchForSwipe) {
                            dispatchCancelToChildren(ev)
                            didCancelChildTouchForSwipe = true
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                val wasSwiping = isDrawerSwipeInProgress
                val wasIgnoringDrawerGesture = ignoreDrawerGestureForCurrentTouch
                isDrawerSwipeInProgress = false
                didCancelChildTouchForSwipe = false
                ignoreDrawerGestureForCurrentTouch = false

                if (wasSwiping && ev.actionMasked == MotionEvent.ACTION_UP) {
                    if (!wasIgnoringDrawerGesture) {
                        gestureDetector.onTouchEvent(ev)
                    }
                    // Consume UP after swipe so underlying buttons are never clicked.
                    return true
                }
            }
        }

        if (!ignoreDrawerGestureForCurrentTouch) {
            gestureDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun dispatchCancelToChildren(sourceEvent: MotionEvent) {
        val cancelEvent = MotionEvent.obtain(sourceEvent)
        cancelEvent.action = MotionEvent.ACTION_CANCEL
        super.dispatchTouchEvent(cancelEvent)
        cancelEvent.recycle()
    }

    private fun isTouchInsideView(target: View, ev: MotionEvent): Boolean {
        if (!target.isShown) return false
        val bounds = Rect()
        if (!target.getGlobalVisibleRect(bounds)) return false
        return bounds.contains(ev.rawX.toInt(), ev.rawY.toInt())
    }

    private fun setupGreeting() {
        val greetText: TextView = findViewById(R.id.greet)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

        val greeting = when (hour) {
            in 1..3 -> "Up early?"
            in 4..11 -> "Good Morning,"
            in 12..17 -> "Good Afternoon,"
            in 18..20 -> "Good Evening,"
            else -> "Working late?"
        }

        val imageRes = when (hour) {
            in 4..11 -> R.drawable.ic_lucide_sunrise
            in 12..15 -> R.drawable.ic_lucide_sun
            in 16..17 -> R.drawable.ic_lucide_sunset
            in 18..20 -> R.drawable.ic_lucide_cloud_moon
            else -> R.drawable.ic_lucide_moon_star
        }

        greetText.text = greeting
        greetImage.setImageResource(imageRes)
    }

    private fun loadProfileFromPreferences() {
        val profileUriValue = prefs.getString(AppPrefs.KEY_PROFILE_URI, null)
        profileImageUri = profileUriValue?.let(Uri::parse)
    }

    private fun applyProfileToUi() {
        val userName = prefs.getString(AppPrefs.KEY_USERNAME, getString(R.string.user_name)) ?: getString(R.string.user_name)
        drawerUserNameText.text = userName
        greetUserNameText.text = userName
        setProfileImage(drawerProfileImage, profileImageUri)
    }

    private fun setProfileImage(target: ImageView, uri: Uri?) {
        if (uri == null) {
            target.setImageResource(R.drawable.pfp)
            return
        }

        target.setImageURI(uri)
    }

    private fun bindDrawerActions() {
        findViewById<View>(R.id.button_open_drawer)?.setOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        findViewById<MaterialButton>(R.id.option_edit_profile).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showEditProfileDialog()
        }

        findViewById<MaterialButton>(R.id.option_change_theme).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showThemeDialog()
        }

        findViewById<MaterialButton>(R.id.option_change_units).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showUnitsDialog()
        }

        findViewById<MaterialButton>(R.id.option_about_us).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showAboutDialog()
        }
    }

    private fun bindHomeActions() {
        findViewById<View>(R.id.card_analyze).setOnClickListener {
            startActivity(Intent(this, AnalyzeActivity::class.java))
        }

        findViewById<View>(R.id.card_previous_catch).setOnClickListener {
            startActivity(Intent(this, PreviousCatchActivity::class.java))
        }

        findViewById<View>(R.id.card_species_classify).setOnClickListener {
            startActivity(Intent(this, AnalyzeActivity::class.java).apply {
                putExtra("extra_quick_classify_mode", true)
            })
        }

        findViewById<View>(R.id.card_freshness_estimate).setOnClickListener {
            startActivity(Intent(this, FreshnessCaptureActivity::class.java).apply {
                putExtra("extra_quick_estimate_mode", true)
            })
        }
    }

    private fun bindRecommendationSection() {
        recommendationAdapter = RecommendationAdapter { recommendation ->
            startActivity(
                Intent(this, MapActivity::class.java).apply {
                    putExtra(MapActivity.EXTRA_NAVIGATE_TO_LATITUDE, recommendation.latitude)
                    putExtra(MapActivity.EXTRA_NAVIGATE_TO_LONGITUDE, recommendation.longitude)
                    putExtra(MapActivity.EXTRA_NAVIGATE_TO_LABEL, recommendation.title)
                }
            )
        }

        recommendationRecycler.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        recommendationRecycler.adapter = recommendationAdapter
    }

    private fun refreshRecommendations() {
        Thread {
            val catches = previousCatchDao.getAllWithCoordinates()
            val generated = deriveRecommendations(catches)
            recommendationDao.clearAll()
            if (generated.isNotEmpty()) {
                recommendationDao.insertAll(generated)
            }
            val cards = recommendationDao.getAllForHome()
            runOnUiThread {
                recommendationAdapter.submitList(cards)
                recommendationSection.visibility = if (cards.isEmpty()) View.GONE else View.VISIBLE
                recommendationAutoScrollIndex = 0
                if (cards.isNotEmpty()) {
                    recommendationRecycler.scrollToPosition(0)
                }
                startRecommendationAutoScroll()
            }
        }.start()
    }

    private fun startRecommendationAutoScroll() {
        recommendationScrollHandler.removeCallbacks(recommendationAutoScrollRunnable)
        if (!::recommendationAdapter.isInitialized || recommendationAdapter.itemCount <= 1) return
        recommendationScrollHandler.postDelayed(recommendationAutoScrollRunnable, 3500L)
    }

    private fun stopRecommendationAutoScroll() {
        recommendationScrollHandler.removeCallbacks(recommendationAutoScrollRunnable)
    }

    private fun deriveRecommendations(catches: List<PreviousCatchEntity>): List<RecommendationEntity> {
        if (catches.isEmpty()) return emptyList()

        val grouped = catches
            .filter { it.latitude != null && it.longitude != null }
            .groupBy { catch ->
                val lat = roundHotspotCoord(catch.latitude!!.toDouble())
                val lon = roundHotspotCoord(catch.longitude!!.toDouble())
                "$lat|$lon"
            }
            .mapValues { (_, groupedCatches) -> buildHotspotStats(groupedCatches) }

        if (grouped.isEmpty()) return emptyList()

        val hotspots = grouped.values.toList()
        val now = System.currentTimeMillis()

        val bestByYield = hotspots.maxByOrNull { it.yieldScore } ?: return emptyList()

        val latestCatch = catches.maxByOrNull { it.timeDateCreated }
        val nearestHighYield = latestCatch
            ?.takeIf { it.latitude != null && it.longitude != null }
            ?.let { latest ->
                val latestLat = latest.latitude!!.toDouble()
                val latestLon = latest.longitude!!.toDouble()
                val latestKey = "${roundHotspotCoord(latestLat)}|${roundHotspotCoord(latestLon)}"
                val pool = hotspots.filter { it.key != latestKey }.ifEmpty { hotspots }
                pool.maxByOrNull { hotspot ->
                    val distanceKm = distanceKm(latestLat, latestLon, hotspot.latitude, hotspot.longitude)
                    hotspot.yieldScore / (1f + distanceKm.toFloat())
                } ?: bestByYield
            } ?: bestByYield

        val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val bestNow = hotspots.maxByOrNull { hotspot ->
            val timeMatch = hotspot.catches.map { entry ->
                val catchHour = Calendar.getInstance().apply { timeInMillis = entry.timeDateCreated }
                    .get(Calendar.HOUR_OF_DAY)
                val diff = abs(catchHour - currentHour)
                val circular = minOf(diff, 24 - diff)
                ((12 - circular).coerceAtLeast(0)) / 12f
            }.average().toFloat()
            hotspot.yieldScore * 0.55f + timeMatch * 2.5f
        } ?: bestByYield

        val nearestDistanceKm = latestCatch
            ?.takeIf { it.latitude != null && it.longitude != null }
            ?.let { distanceKm(it.latitude!!.toDouble(), it.longitude!!.toDouble(), nearestHighYield.latitude, nearestHighYield.longitude) }
            ?: 0.0

        return listOf(
            RecommendationEntity(
                type = "nearest_high_yield",
                title = getString(R.string.recommendation_nearest_high_yield),
                subtitle = getString(
                    R.string.recommendation_subtitle_nearest,
                    nearestHighYield.label,
                    nearestDistanceKm
                ),
                latitude = nearestHighYield.latitude,
                longitude = nearestHighYield.longitude,
                score = nearestHighYield.yieldScore,
                sourceCatchCount = nearestHighYield.count,
                sortOrder = 0,
                generatedAt = now
            ),
            RecommendationEntity(
                type = "best_high_yield",
                title = getString(R.string.recommendation_best_high_yield),
                subtitle = getString(
                    R.string.recommendation_subtitle_best,
                    bestByYield.label,
                    bestByYield.count
                ),
                latitude = bestByYield.latitude,
                longitude = bestByYield.longitude,
                score = bestByYield.yieldScore,
                sourceCatchCount = bestByYield.count,
                sortOrder = 1,
                generatedAt = now
            ),
            RecommendationEntity(
                type = "best_now",
                title = getString(R.string.recommendation_best_now),
                subtitle = getString(
                    R.string.recommendation_subtitle_best_now,
                    bestNow.label
                ),
                latitude = bestNow.latitude,
                longitude = bestNow.longitude,
                score = bestNow.yieldScore,
                sourceCatchCount = bestNow.count,
                sortOrder = 2,
                generatedAt = now
            )
        )
    }

    private fun buildHotspotStats(entries: List<PreviousCatchEntity>): HotspotStats {
        val latitude = entries.mapNotNull { it.latitude?.toDouble() }.average()
        val longitude = entries.mapNotNull { it.longitude?.toDouble() }.average()
        val count = entries.size
        val avgWeightKg = entries.mapNotNull { it.weight?.toDouble() }.average().takeIf { !it.isNaN() } ?: 0.0
        val avgConfidence = entries.mapNotNull { it.aiConfidence?.toDouble() }.average().takeIf { !it.isNaN() } ?: 0.0
        val latestTime = entries.maxOfOrNull { it.timeDateCreated } ?: System.currentTimeMillis()
        val daysSinceLatest = ((System.currentTimeMillis() - latestTime).coerceAtLeast(0L) / 86_400_000.0)
        val recency = (1.0 - (daysSinceLatest / 45.0)).coerceIn(0.0, 1.0)

        val yieldScore = (
            count * 1.2 +
                avgWeightKg * 2.6 +
                (avgConfidence / 100.0) * 1.4 +
                recency
            ).toFloat()

        val locationLabel = entries.firstNotNullOfOrNull {
            it.locationName?.trim()?.takeIf(String::isNotEmpty)
                ?: it.folderLocation?.trim()?.takeIf(String::isNotEmpty)
        } ?: getString(R.string.recommendation_unknown_location)

        val key = "${roundHotspotCoord(latitude)}|${roundHotspotCoord(longitude)}"
        return HotspotStats(
            key = key,
            label = locationLabel,
            latitude = latitude,
            longitude = longitude,
            count = count,
            yieldScore = yieldScore,
            catches = entries
        )
    }

    private fun roundHotspotCoord(value: Double): Double {
        val scale = 1000.0
        return (value * scale).roundToInt() / scale
    }

    private fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val originLat = Math.toRadians(lat1)
        val targetLat = Math.toRadians(lat2)

        val a = sin(dLat / 2).pow(2.0) +
            sin(dLon / 2).pow(2.0) * cos(originLat) * cos(targetLat)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadiusKm * c
    }

    private data class HotspotStats(
        val key: String,
        val label: String,
        val latitude: Double,
        val longitude: Double,
        val count: Int,
        val yieldScore: Float,
        val catches: List<PreviousCatchEntity>
    )

    private fun bindBottomNavigation() {
        BottomNavUi.applySelection(this, View.NO_ID)
        BottomNavUi.bindAskAiComingSoon(this)

        findViewById<View>(R.id.nav_analyze)?.setOnClickListener {
            startActivity(Intent(this, AnalyzeActivity::class.java))
        }

        findViewById<View>(R.id.nav_history)?.setOnClickListener {
            startActivity(Intent(this, PreviousCatchActivity::class.java))
        }

        findViewById<View>(R.id.nav_map)?.setOnClickListener {
            startActivity(Intent(this, MapActivity::class.java))
        }
    }

    private fun bindLocationSection() {
        findViewById<View>(R.id.enable_location_button)?.setOnClickListener {
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }
    }

    private fun updateLocationSectionVisibility() {
        val locationManager = getSystemService(LocationManager::class.java)
        val isLocationEnabled = if (locationManager == null) {
            false
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }

        locationSection.visibility = if (isLocationEnabled) View.GONE else View.VISIBLE
    }

    private fun maybeFocusLocationEnableSection(shouldFocus: Boolean) {
        if (!shouldFocus) return
        val enableButton = findViewById<View>(R.id.enable_location_button) ?: return

        locationSection.visibility = View.VISIBLE
        enableButton.post {
            locationSection.requestFocus()
            enableButton.requestFocus()
            locationSection.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }

    private fun showEditProfileDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_edit_profile, null)
        val usernameInput = dialogView.findViewById<TextInputEditText>(R.id.input_username)
        val profilePreview = dialogView.findViewById<ImageView>(R.id.dialog_profile_preview)
        val pickPictureButton = dialogView.findViewById<MaterialButton>(R.id.button_pick_profile_picture)

        usernameInput.setText(prefs.getString(AppPrefs.KEY_USERNAME, getString(R.string.user_name)))
        pendingProfileImageUri = profileImageUri
        setProfileImage(profilePreview, pendingProfileImageUri)
        profilePreviewTarget = profilePreview

        pickPictureButton.setOnClickListener {
            profileImagePicker.launch(arrayOf("image/*"))
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.edit_profile_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val typedName = usernameInput.text?.toString()?.trim().orEmpty()
                val finalName = typedName.ifBlank { getString(R.string.user_name) }

                profileImageUri = pendingProfileImageUri
                prefs.edit()
                    .putString(AppPrefs.KEY_USERNAME, finalName)
                    .putString(AppPrefs.KEY_PROFILE_URI, profileImageUri?.toString())
                    .apply()

                applyProfileToUi()
            }
            .setOnDismissListener {
                profilePreviewTarget = null
                pendingProfileImageUri = null
            }
            .show()

        applyDialogButtonColors(dialog)
    }

    private fun showThemeDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_change_theme, null)
        val groupTheme = dialogView.findViewById<MaterialButtonToggleGroup>(R.id.group_theme)

        when (readThemeMode()) {
            AppCompatDelegate.MODE_NIGHT_NO -> groupTheme.check(R.id.theme_light)
            AppCompatDelegate.MODE_NIGHT_YES -> groupTheme.check(R.id.theme_dark)
            else -> groupTheme.check(R.id.theme_system)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.theme_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val selectedMode = when (groupTheme.checkedButtonId) {
                    R.id.theme_light -> AppCompatDelegate.MODE_NIGHT_NO
                    R.id.theme_dark -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }

                prefs.edit().putInt(AppPrefs.KEY_THEME_MODE, selectedMode).apply()
                AppCompatDelegate.setDefaultNightMode(selectedMode)
            }
            .show()

        applyDialogButtonColors(dialog)
    }

    private fun showUnitsDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_change_units, null)
        val lengthGroup = dialogView.findViewById<MaterialButtonToggleGroup>(R.id.group_length)
        val weightGroup = dialogView.findViewById<MaterialButtonToggleGroup>(R.id.group_weight)

        lengthGroup.check(
            when (prefs.getString(AppPrefs.KEY_LENGTH_UNIT, "cm")) {
                "mm" -> R.id.length_mm
                "inch" -> R.id.length_inch
                else -> R.id.length_cm
            }
        )

        weightGroup.check(
            when (prefs.getString(AppPrefs.KEY_WEIGHT_UNIT, "kg")) {
                "lbs" -> R.id.weight_lbs
                else -> R.id.weight_kg
            }
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.units_title)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val length = when (lengthGroup.checkedButtonId) {
                    R.id.length_mm -> "mm"
                    R.id.length_inch -> "inch"
                    else -> "cm"
                }

                val weight = when (weightGroup.checkedButtonId) {
                    R.id.weight_lbs -> "lbs"
                    else -> "kg"
                }

                prefs.edit()
                    .putString(AppPrefs.KEY_LENGTH_UNIT, length)
                    .putString(AppPrefs.KEY_WEIGHT_UNIT, weight)
                    .apply()
            }
            .show()

        applyDialogButtonColors(dialog)
    }

    private fun showAboutDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_about_us, null)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.about_us_title)
            .setView(dialogView)
            .setPositiveButton(R.string.cancel, null)
            .show()

        applyDialogButtonColors(dialog)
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

    private fun readThemeMode(): Int {
        return prefs.getInt(AppPrefs.KEY_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    private fun isSquareImage(uri: Uri): Boolean {
        return try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, options)
                options.outWidth > 0 && options.outHeight > 0 && options.outWidth == options.outHeight
            } ?: false
        } catch (_: Exception) {
            false
        }
    }
}