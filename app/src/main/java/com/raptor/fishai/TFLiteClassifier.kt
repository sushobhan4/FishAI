package com.raptor.fishai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tflite.java.TfLite
import org.tensorflow.lite.DataType
import org.tensorflow.lite.InterpreterApi
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

class TFLiteClassifier(private val context: Context) {

    var lastInferenceTimeMs: Long = 0L
        private set

    private var interpreter: InterpreterApi? = null
    private var regressionInterpreter: InterpreterApi? = null

    var lastRegressionScore: Float? = null
        private set

    /**
     * Get the last regression score rescaled to 0.0 - 10.0 range.
     * Range -0.1 to 1.0 is mapped to 0.0 to 10.0.
     */
    val lastRegressionScoreRescaled: Float?
        get() = lastRegressionScore?.let { ((it + 0.1f) / 1.1f).coerceIn(0f, 1f) * 10f }

    var initializationError: String? = null
        private set
    var lastInferenceError: String? = null
        private set

    init {
        try {
            loadModels("fishClassificationModel.tflite", "fishFreshnessModel.tflite")
        } catch (e: Exception) {
            initializationError = e.message ?: e.javaClass.simpleName
            interpreter = null
            regressionInterpreter = null
        }
    }

    private fun loadModels(classificationName: String, regressionName: String) {
        // Ensure Play Services runtime is ready before creating an interpreter from system runtime.
        Tasks.await(TfLite.initialize(context))
        val options = InterpreterApi.Options().setRuntime(
            InterpreterApi.Options.TfLiteRuntime.FROM_SYSTEM_ONLY
        )

        val classBuffer = loadModelFile(classificationName)
        interpreter = InterpreterApi.create(classBuffer, options)

        val regBuffer = loadModelFile(regressionName)
        regressionInterpreter = InterpreterApi.create(regBuffer, options)
    }

    private fun loadModelFile(modelName: String): ByteBuffer {
        return try {
            context.assets.openFd(modelName).use { assetFd ->
                FileInputStream(assetFd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, assetFd.startOffset, assetFd.declaredLength)
                }
            }
        } catch (_: IOException) {
            // Fallback path for compressed assets where openFd() cannot provide a file descriptor.
            context.assets.open(modelName).use { input ->
                val modelBytes = input.readBytes()
                ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder()).apply {
                    put(modelBytes)
                    rewind()
                }
            }
        }
    }

    /**
     * Resize the bitmap to model input shape and fill a ByteBuffer matching tensor type.
     */
    private fun preprocessImage(
        bitmap: Bitmap,
        inputHeight: Int,
        inputWidth: Int,
        inputChannels: Int,
        inputType: DataType,
        inputScale: Float,
        inputZeroPoint: Int,
        isNchw: Boolean
    ): ByteBuffer {
        if (inputChannels != 3) {
            throw IllegalArgumentException("Unsupported input channels: $inputChannels")
        }

        val resizedBitmap = Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        val bytesPerChannel = when (inputType) {
            DataType.FLOAT32 -> 4
            DataType.UINT8 -> 1
            else -> throw IllegalArgumentException("Unsupported input tensor type: $inputType")
        }
        val inputBuffer = ByteBuffer.allocateDirect(inputHeight * inputWidth * inputChannels * bytesPerChannel)
        inputBuffer.order(ByteOrder.nativeOrder())

        val pixels = IntArray(inputHeight * inputWidth)
        resizedBitmap.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

        fun putChannel(channel: Int) {
            when (inputType) {
                // FIXED FOR EFFICIENTNET: Pass raw pixel values (0.0 - 255.0) instead of scaling to (0.0 - 1.0)
                DataType.FLOAT32 -> inputBuffer.putFloat(channel.toFloat())
                DataType.UINT8 -> inputBuffer.put(channel.toByte())
                DataType.INT8 -> {
                    val quantized = if (inputScale > 0f) {
                        ((channel.toFloat()) / inputScale + inputZeroPoint).roundToInt()
                    } else {
                        channel - 128
                    }
                    inputBuffer.put(quantized.coerceIn(-128, 127).toByte())
                }
                else -> throw IllegalArgumentException("Unsupported input tensor type: $inputType")
            }
        }

        if (isNchw) {
            for (channelIndex in 0 until 3) {
                for (pixelValue in pixels) {
                    val channelValue = when (channelIndex) {
                        0 -> (pixelValue shr 16) and 0xFF
                        1 -> (pixelValue shr 8) and 0xFF
                        else -> pixelValue and 0xFF
                    }
                    putChannel(channelValue)
                }
            }
        } else {
            for (pixelValue in pixels) {
                val r = (pixelValue shr 16) and 0xFF
                val g = (pixelValue shr 8) and 0xFF
                val b = pixelValue and 0xFF
                putChannel(r)
                putChannel(g)
                putChannel(b)
            }
        }

        inputBuffer.rewind()
        return inputBuffer
    }

    /**
     * Load source bitmap from URI and handle EXIF rotation.
     */
    private fun loadImage(uri: Uri): Bitmap? {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val bytes = inputStream.readBytes()
            inputStream.close()

            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null

            // Handle EXIF rotation using android.media.ExifInterface
            @Suppress("DEPRECATION")
            val exifInterface = try {
                android.media.ExifInterface(bytes.inputStream())
            } catch (e: Exception) {
                null
            }

            val orientation = exifInterface?.getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            ) ?: android.media.ExifInterface.ORIENTATION_NORMAL

            val rotationDegrees = when (orientation) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }

            if (rotationDegrees != 0) {
                val matrix = android.graphics.Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } else {
                bitmap
            }
        } catch (e: Exception) {
            Log.e("TFLiteClassifier", "Failed to load image from URI", e)
            null
        }
    }

    /**
     * Run inference and flatten output to probabilities.
     */
    private fun runInference(inputBuffer: ByteBuffer): FloatArray? {
        val modelInterpreter = interpreter ?: return null
        val outputTensor = modelInterpreter.getOutputTensor(0)
        val outputShape = outputTensor.shape()
        val outputType = outputTensor.dataType()

        // Use the last dimension as the class count. This safely avoids
        // issues if the first dimension (batch size) is set to -1 dynamically.
        val classCount = outputShape.last()

        return try {
            if (outputType == DataType.FLOAT32) {
                val output = Array(1) { FloatArray(classCount) }
                modelInterpreter.run(inputBuffer, output)
                output[0]
            } else if (outputType == DataType.UINT8) {
                val outputQuantization = outputTensor.quantizationParams()
                val outputScale = outputQuantization.scale
                val outputZeroPoint = outputQuantization.zeroPoint

                val output = Array(1) { ByteArray(classCount) }
                modelInterpreter.run(inputBuffer, output)

                FloatArray(classCount) { i ->
                    val raw = output[0][i].toInt() and 0xFF
                    if (outputScale > 0f) (raw - outputZeroPoint) * outputScale else raw / 255f
                }
            } else if (outputType == DataType.INT8) {
                val outputQuantization = outputTensor.quantizationParams()
                val outputScale = outputQuantization.scale
                val outputZeroPoint = outputQuantization.zeroPoint

                val output = Array(1) { ByteArray(classCount) }
                modelInterpreter.run(inputBuffer, output)

                FloatArray(classCount) { i ->
                    val raw = output[0][i].toInt()
                    if (outputScale > 0f) (raw - outputZeroPoint) * outputScale else raw / 127f
                }
            } else {
                lastInferenceError = "Unsupported output type: $outputType"
                null
            }
        } catch (e: Exception) {
            lastInferenceError = e.message ?: e.javaClass.simpleName
            Log.e("TFLiteClassifier", "Inference run failed: ${e.message}", e)
            null
        }
    }

    /**
     * Run regression model to get freshness/fish-ness score.
     */
    private fun runRegression(inputBuffer: ByteBuffer): Float? {
        val model = regressionInterpreter ?: return null
        val outputTensor = model.getOutputTensor(0)
        val outputShape = outputTensor.shape()
        val outputType = outputTensor.dataType()

        return try {
            val score = when (outputType) {
                DataType.FLOAT32 -> {
                    val output = Array(1) { FloatArray(1) }
                    model.run(inputBuffer, output)
                    output[0][0]
                }
                DataType.UINT8 -> {
                    val output = Array(1) { ByteArray(1) }
                    model.run(inputBuffer, output)
                    val raw = output[0][0].toInt() and 0xFF
                    val quant = outputTensor.quantizationParams()
                    if (quant.scale > 0f) (raw - quant.zeroPoint) * quant.scale else raw / 255f
                }
                DataType.INT8 -> {
                    val output = Array(1) { ByteArray(1) }
                    model.run(inputBuffer, output)
                    val raw = output[0][0].toInt()
                    val quant = outputTensor.quantizationParams()
                    if (quant.scale > 0f) (raw - quant.zeroPoint) * quant.scale else raw / 127f
                }
                else -> {
                    lastInferenceError = "Unsupported regression output type: $outputType"
                    null
                }
            }
            score?.coerceIn(-1f, 1f)
        } catch (e: Exception) {
            lastInferenceError = e.message ?: e.javaClass.simpleName
            Log.e("TFLiteClassifier", "Regression run failed: ${e.message}", e)
            null
        }
    }

    /**
     * Get top prediction from output and return class number
     */
    private fun getTopPrediction(outputArray: FloatArray): Pair<Int, Float>? {
        var maxScore = Float.MIN_VALUE
        var maxIndex = -1

        for ((index, score) in outputArray.withIndex()) {
            if (score > maxScore) {
                maxScore = score
                maxIndex = index
            }
        }

        return if (maxIndex != -1) {
            Pair(maxIndex, maxScore)
        } else {
            null
        }
    }

    /**
     * Complete pipeline: load image, check with regression model, and classify if it's a fish.
     */
    fun classifyImageFromUri(uri: Uri): Pair<Int, Float>? {
        lastInferenceError = null
        lastRegressionScore = null
        val modelInterpreter = interpreter ?: return null
        val regInterpreter = regressionInterpreter ?: return null

        val bitmap = loadImage(uri) ?: return null
        val startTime = System.nanoTime()

        // --- 1. REGRESSION STEP (Fish detection filter) ---
        val regInputTensor = regInterpreter.getInputTensor(0)
        val regShape = regInputTensor.shape()
        val regH = if (regShape.size > 1 && regShape[1] > 0) regShape[1] else 300
        val regW = if (regShape.size > 2 && regShape[2] > 0) regShape[2] else 300
        val regIsNchw = regShape.size > 1 && regShape[1] == 3

        val regBuffer = try {
            preprocessImage(
                bitmap = bitmap,
                inputHeight = regH,
                inputWidth = regW,
                inputChannels = 3,
                inputType = regInputTensor.dataType(),
                inputScale = regInputTensor.quantizationParams().scale,
                inputZeroPoint = regInputTensor.quantizationParams().zeroPoint,
                isNchw = regIsNchw
            )
        } catch (e: Exception) {
            lastInferenceError = "Regression preprocess failed: ${e.message}"
            return null
        }

        val regScore = runRegression(regBuffer)
        lastRegressionScore = regScore

        if (regScore == null) return null

        // Threshold of -0.1 to decide if it's a fish
        if (regScore <= -0.1f) {
            lastInferenceError = "Not a fish (Score: $regScore)"
            lastInferenceTimeMs = (System.nanoTime() - startTime) / 1_000_000L
            return null
        }

        // --- 2. CLASSIFICATION STEP ---
        val inputTensor = modelInterpreter.getInputTensor(0)
        val inputShape = inputTensor.shape()

        // Loosened shape check: models converted via Python often retain a '-1' for dynamic batch size
        if (inputShape.size != 4) {
            lastInferenceError = "Expected 4D input, got ${inputShape.size}D shape: ${inputShape.contentToString()}"
            return null
        }

        val isNchw = inputShape[1] == 3 || inputShape[1] == -1 && inputShape[3] != 3
        val isNhwc = inputShape[3] == 3 || inputShape[3] == -1 && inputShape[1] != 3

        // Extract height and width safely, defaulting to 300 if dynamic (-1)
        val hIndex = if (isNchw) 2 else 1
        val wIndex = if (isNchw) 3 else 2
        val inputHeight = if (inputShape[hIndex] > 0) inputShape[hIndex] else 300
        val inputWidth = if (inputShape[wIndex] > 0) inputShape[wIndex] else 300
        val inputChannels = 3

        val inputQuantization = inputTensor.quantizationParams()

        // If the model shape is entirely dynamic (e.g., [-1, -1, -1, 3]), explicitly resize it before inference
        if (inputShape.contains(-1)) {
            try {
                val newShape = intArrayOf(1, if (isNchw) 3 else inputHeight, if (isNchw) inputHeight else inputWidth, if (isNchw) inputWidth else 3)
                modelInterpreter.resizeInput(0, newShape)
                modelInterpreter.allocateTensors()
            } catch (e: Exception) {
                Log.w("TFLiteClassifier", "Failed to resize dynamic input tensors, inference might fail", e)
            }
        }

        val inputBuffer = try {
            preprocessImage(
                bitmap = bitmap,
                inputHeight = inputHeight,
                inputWidth = inputWidth,
                inputChannels = inputChannels,
                inputType = inputTensor.dataType(),
                inputScale = inputQuantization.scale,
                inputZeroPoint = inputQuantization.zeroPoint,
                isNchw = isNchw
            )
        } catch (e: Exception) {
            lastInferenceError = e.message ?: e.javaClass.simpleName
            Log.e("TFLiteClassifier", "Preprocess failed", e)
            return null
        }

        val output = runInference(inputBuffer) ?: return null
        lastInferenceTimeMs = (System.nanoTime() - startTime) / 1_000_000L

        return getTopPrediction(output)
    }

    fun close() {
        interpreter?.close()
        regressionInterpreter?.close()
    }
}