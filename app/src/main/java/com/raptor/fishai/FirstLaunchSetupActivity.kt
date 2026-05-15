package com.raptor.fishai

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class FirstLaunchSetupActivity : AppCompatActivity() {

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var nameInput: EditText
    private lateinit var profilePreview: ImageView
    private var selectedProfileImageUri: Uri? = null

    private val cropLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) {
                val cropError = result.data?.getStringExtra(CropActivity.EXTRA_CROP_ERROR)
                if (!cropError.isNullOrBlank()) {
                    Toast.makeText(this, cropError, Toast.LENGTH_SHORT).show()
                }
                return@registerForActivityResult
            }

            val croppedUri = result.data?.data ?: return@registerForActivityResult
            selectedProfileImageUri = croppedUri
            profilePreview.setImageURI(croppedUri)
        }

    private val profileImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult

        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some content providers do not support persistable permissions.
        }

        if (isSquareImage(uri)) {
            selectedProfileImageUri = uri
            profilePreview.setImageURI(uri)
            return@registerForActivityResult
        }

        cropLauncher.launch(CropActivity.createIntent(this, uri))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = getSharedPreferences(AppPrefs.PREFS_FILE, MODE_PRIVATE)

        if (prefs.getBoolean(AppPrefs.KEY_PROFILE_SETUP_COMPLETE, false)) {
            launchLanding()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_first_launch_setup)

        val root = findViewById<View>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val insetsToApply = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(0, insetsToApply.top, 0, insetsToApply.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)

        nameInput = findViewById(R.id.setup_name_input)
        profilePreview = findViewById(R.id.setup_profile_preview)

        findViewById<View>(R.id.setup_pick_dp_button).setOnClickListener {
            profileImagePicker.launch(arrayOf("image/*"))
        }

        findViewById<View>(R.id.setup_continue_button).setOnClickListener {
            saveAndContinueIfValid()
        }
    }

    private fun saveAndContinueIfValid() {
        val typedName = nameInput.text?.toString()?.trim().orEmpty()
        val pickedImage = selectedProfileImageUri

        if (typedName.isBlank()) {
            nameInput.error = getString(R.string.setup_name_required)
            return
        }
        nameInput.error = null

        if (pickedImage == null) {
            Toast.makeText(this, R.string.setup_dp_required, Toast.LENGTH_SHORT).show()
            return
        }

        prefs.edit()
            .putString(AppPrefs.KEY_USERNAME, typedName)
            .putString(AppPrefs.KEY_PROFILE_URI, pickedImage.toString())
            .putBoolean(AppPrefs.KEY_PROFILE_SETUP_COMPLETE, true)
            .apply()

        launchLanding()
    }

    private fun launchLanding() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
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

