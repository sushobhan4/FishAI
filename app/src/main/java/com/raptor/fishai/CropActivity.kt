package com.raptor.fishai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import com.yalantis.ucrop.UCrop
import java.io.File

class CropActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_SOURCE_URI = "extra_source_uri"
        const val EXTRA_CROP_ERROR = "extra_crop_error"

        fun createIntent(context: Context, sourceUri: Uri): Intent {
            return Intent(context, CropActivity::class.java)
                .putExtra(EXTRA_SOURCE_URI, sourceUri)
        }
    }

    private val cropLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val outputUri = result.data?.let(UCrop::getOutput)
                if (outputUri != null) {
                    setResult(RESULT_OK, Intent().setData(outputUri))
                } else {
                    setResult(RESULT_CANCELED)
                }
                finish()
                return@registerForActivityResult
            }

            val error = result.data?.let(UCrop::getError)
            val data = Intent()
            if (error != null) {
                data.putExtra(EXTRA_CROP_ERROR, error.localizedMessage ?: getString(R.string.crop_failed))
            }
            setResult(RESULT_CANCELED, data)
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep crop content within system bars (below status bar and above nav bar).
        WindowCompat.setDecorFitsSystemWindows(window, true)

        val sourceUri = getSourceUri()
        if (sourceUri == null) {
            Toast.makeText(this, R.string.crop_failed, Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val destinationUri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            createTempImageFile("crop")
        )

        val options = UCrop.Options().apply {
            setToolbarTitle(getString(R.string.crop_image))
            setToolbarColor(ContextCompat.getColor(this@CropActivity, R.color.accent_orange))
            setStatusBarColor(ContextCompat.getColor(this@CropActivity, R.color.accent_orange_dark))
            setToolbarWidgetColor(ContextCompat.getColor(this@CropActivity, R.color.on_accent))
            setActiveControlsWidgetColor(ContextCompat.getColor(this@CropActivity, R.color.accent_orange))
            setRootViewBackgroundColor(ContextCompat.getColor(this@CropActivity, R.color.app_background))
        }

        val cropIntent = UCrop.of(sourceUri, destinationUri)
            .withAspectRatio(1f, 1f)
            .withMaxResultSize(1080, 1080)
            .withOptions(options)
            .getIntent(this)
            .apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }

        cropLauncher.launch(cropIntent)
    }

    private fun getSourceUri(): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_SOURCE_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_SOURCE_URI)
        }
    }

    private fun createTempImageFile(prefix: String): File {
        val imageDir = File(filesDir, "analysis_images")
        if (!imageDir.exists()) {
            imageDir.mkdirs()
        }

        return File.createTempFile("${prefix}_", ".jpg", imageDir)
    }
}
