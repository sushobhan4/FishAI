package com.raptor.fishai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Looper
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.tflite.java.TfLite
import org.tensorflow.lite.DataType
import org.tensorflow.lite.InterpreterApi
import java.io.IOException
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

class FishQualityRegressor(private val context: Context) {

    companion object {
        private const val TAG = "FishRegressor"
        private const val MODEL_NAME = "fishFreshnessModel.tflite"
        private const val INPUT_SIZE = 300
    }

    private var interpreter: InterpreterApi? = null
    var initializationError: String? = null
        private set
    var lastInferenceError: String? = null
        private set

    @Synchronized
    private fun ensureInterpreter(): InterpreterApi? {
        interpreter?.let { return it }

        // Play Services initialization blocks; guard against accidental UI-thread calls.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            initializationError = "Must not initialize TFLite on main thread"
            return null
        }

        initializationError = null
        val modelBuffer = loadModelFile(MODEL_NAME)

        return try {
            Tasks.await(TfLite.initialize(context))
            val systemOptions = InterpreterApi.Options().setRuntime(
                InterpreterApi.Options.TfLiteRuntime.FROM_SYSTEM_ONLY
            )
            InterpreterApi.create(modelBuffer, systemOptions).also { interpreter = it }
        } catch (e: Exception) {
            initializationError = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "Model load failed", e)
            null
        }
    }

    private fun loadModelFile(modelName: String): ByteBuffer {
        return try {
            context.assets.openFd(modelName).use { assetFd ->
                FileInputStream(assetFd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, assetFd.startOffset, assetFd.declaredLength)
                }
            }
        } catch (_: IOException) {
            context.assets.open(modelName).use { input ->
                val bytes = input.readBytes()
                ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
                    put(bytes)
                    rewind()
                }
            }
        }
    }

    private fun loadImage(uri: Uri): Bitmap? {
        return try {
            val stream = context.contentResolver.openInputStream(uri)
            val bitmap = BitmapFactory.decodeStream(stream)
            stream?.close()
            if (bitmap == null) {
                lastInferenceError = "Unable to decode image"
            }
            bitmap
        } catch (e: Exception) {
            lastInferenceError = e.message ?: e.javaClass.simpleName
            null
        }
    }

    private fun preprocess(
        bitmap: Bitmap,
        inputHeight: Int,
        inputWidth: Int,
        inputType: DataType,
        inputScale: Float,
        inputZeroPoint: Int
    ): ByteBuffer {
        val resized = Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        val bytesPerChannel = when (inputType) {
            DataType.FLOAT32 -> 4
            DataType.UINT8, DataType.INT8 -> 1
            else -> throw IllegalArgumentException("Unsupported input type: $inputType")
        }

        val buffer = ByteBuffer.allocateDirect(inputHeight * inputWidth * 3 * bytesPerChannel)
        buffer.order(ByteOrder.nativeOrder())

        val pixels = IntArray(inputHeight * inputWidth)
        resized.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

        for (pixel in pixels) {
            val r = (pixel shr 16 and 0xFF).toFloat()
            val g = (pixel shr 8 and 0xFF).toFloat()
            val b = (pixel and 0xFF).toFloat()

            when (inputType) {
                DataType.FLOAT32 -> {
                    buffer.putFloat(r)
                    buffer.putFloat(g)
                    buffer.putFloat(b)
                }

                DataType.UINT8 -> {
                    buffer.put(r.toInt().toByte())
                    buffer.put(g.toInt().toByte())
                    buffer.put(b.toInt().toByte())
                }

                DataType.INT8 -> {
                    val qr = ((r / inputScale) + inputZeroPoint).toInt().coerceIn(-128, 127)
                    val qg = ((g / inputScale) + inputZeroPoint).toInt().coerceIn(-128, 127)
                    val qb = ((b / inputScale) + inputZeroPoint).toInt().coerceIn(-128, 127)
                    buffer.put(qr.toByte())
                    buffer.put(qg.toByte())
                    buffer.put(qb.toByte())
                }

                else -> throw IllegalArgumentException("Unsupported input type: $inputType")
            }
        }

        buffer.rewind()
        return buffer
    }

    fun predict(uri: Uri): Float? {
        lastInferenceError = null
        val model = ensureInterpreter() ?: run {
            lastInferenceError = initializationError ?: "Interpreter initialization failed"
            return null
        }
        val bitmap = loadImage(uri) ?: return null

        return try {
            val inputTensor = model.getInputTensor(0)
            val inputShape = inputTensor.shape()
            if (inputShape.size != 4) {
                lastInferenceError = "Expected 4D input, got ${inputShape.contentToString()}"
                return null
            }

            val inputHeight = inputShape[1].takeIf { it > 0 } ?: INPUT_SIZE
            val inputWidth = inputShape[2].takeIf { it > 0 } ?: INPUT_SIZE
            val inputType = inputTensor.dataType()
            val quant = inputTensor.quantizationParams()
            val inputScale = if (quant.scale > 0f) quant.scale else 1f

            val input = preprocess(
                bitmap = bitmap,
                inputHeight = inputHeight,
                inputWidth = inputWidth,
                inputType = inputType,
                inputScale = inputScale,
                inputZeroPoint = quant.zeroPoint
            )

            val outputTensor = model.getOutputTensor(0)
            val outputShape = outputTensor.shape()
            val outputType = outputTensor.dataType()

            fun firstFloatFromModelOutput(): Float? {
                return when (outputShape.size) {
                    1 -> {
                        val output = FloatArray(outputShape[0].coerceAtLeast(1))
                        model.run(input, output)
                        output.firstOrNull()
                    }

                    2 -> {
                        val rows = outputShape[0].coerceAtLeast(1)
                        val cols = outputShape[1].coerceAtLeast(1)
                        val output = Array(rows) { FloatArray(cols) }
                        model.run(input, output)
                        output.firstOrNull()?.firstOrNull()
                    }

                    else -> {
                        lastInferenceError = "Unsupported output rank: ${outputShape.contentToString()}"
                        null
                    }
                }
            }

            fun firstU8FromModelOutput(): Int? {
                return when (outputShape.size) {
                    1 -> {
                        val output = ByteArray(outputShape[0].coerceAtLeast(1))
                        model.run(input, output)
                        output.firstOrNull()?.toInt()?.and(0xFF)
                    }

                    2 -> {
                        val rows = outputShape[0].coerceAtLeast(1)
                        val cols = outputShape[1].coerceAtLeast(1)
                        val output = Array(rows) { ByteArray(cols) }
                        model.run(input, output)
                        output.firstOrNull()?.firstOrNull()?.toInt()?.and(0xFF)
                    }

                    else -> {
                        lastInferenceError = "Unsupported output rank: ${outputShape.contentToString()}"
                        null
                    }
                }
            }

            fun firstI8FromModelOutput(): Int? {
                return when (outputShape.size) {
                    1 -> {
                        val output = ByteArray(outputShape[0].coerceAtLeast(1))
                        model.run(input, output)
                        output.firstOrNull()?.toInt()
                    }

                    2 -> {
                        val rows = outputShape[0].coerceAtLeast(1)
                        val cols = outputShape[1].coerceAtLeast(1)
                        val output = Array(rows) { ByteArray(cols) }
                        model.run(input, output)
                        output.firstOrNull()?.firstOrNull()?.toInt()
                    }

                    else -> {
                        lastInferenceError = "Unsupported output rank: ${outputShape.contentToString()}"
                        null
                    }
                }
            }

            val rawScore = when (outputType) {
                DataType.FLOAT32 -> {
                    firstFloatFromModelOutput() ?: return null
                }

                DataType.UINT8 -> {
                    val raw = firstU8FromModelOutput() ?: return null
                    val quantOut = outputTensor.quantizationParams()
                    if (quantOut.scale > 0f) {
                        (raw - quantOut.zeroPoint) * quantOut.scale
                    } else {
                        (raw / 127.5f) - 1f
                    }
                }

                DataType.INT8 -> {
                    val raw = firstI8FromModelOutput() ?: return null
                    val quantOut = outputTensor.quantizationParams()
                    if (quantOut.scale > 0f) {
                        (raw - quantOut.zeroPoint) * quantOut.scale
                    } else {
                        raw / 127f
                    }
                }

                else -> {
                    lastInferenceError = "Unsupported output type: $outputType"
                    return null
                }
            }

            rawScore.coerceIn(-1f, 1f)
        } catch (e: Exception) {
            lastInferenceError = e.message ?: e.javaClass.simpleName
            Log.e(TAG, "Inference failed", e)
            null
        }
    }

    fun interpretScore(score: Float): String {
        return when {
            score < -0.1f -> "Not a Fish"
            score < 0.3f -> "Rotten"
            score < 0.7f -> "Mid Fresh"
            else -> "Fresh"
        }
    }

    fun close() {
        interpreter?.close()
    }
}
