package com.navecho

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Runs YOLOv8n (exported to ONNX, see convert_model.py) on-device with ONNX Runtime.
 * Not thread-safe: call [detect] from one thread at a time.
 */
class YoloOnnxDetector(context: Context) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    private val size = YoloPostProcessor.INPUT_SIZE
    private val inputBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(4 * 3 * size * size).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val squareBitmap: Bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    private val squareCanvas = Canvas(squareBitmap)
    private val squarePixels = IntArray(size * size)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val modelBytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(4)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(modelBytes, options)
        inputName = session.inputNames.first()
        Log.d(TAG, "Loaded $MODEL_ASSET, input=$inputName")
    }

    /** [bitmap] must be upright (portrait). Returns boxes normalized to that bitmap. */
    fun detect(bitmap: Bitmap): List<Detection> {
        val lb = YoloPostProcessor.letterbox(bitmap.width, bitmap.height, size)
        fillInput(bitmap, lb)

        OnnxTensor.createTensor(env, inputBuffer, longArrayOf(1, 3, size.toLong(), size.toLong())).use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val tensor = result.get(0) as OnnxTensor
                val floats = tensor.floatBuffer
                val output = FloatArray(floats.remaining())
                floats.get(output)
                return YoloPostProcessor.decode(output, lb)
            }
        }
    }

    /** Letterbox into a gray square and write RGB, channel-first, scaled to 0..1. */
    private fun fillInput(bitmap: Bitmap, lb: Letterbox) {
        squareCanvas.drawColor(Color.rgb(114, 114, 114))
        val dest = RectF(lb.padX, lb.padY, lb.padX + lb.scaledWidth, lb.padY + lb.scaledHeight)
        squareCanvas.drawBitmap(bitmap, null, dest, paint)
        squareBitmap.getPixels(squarePixels, 0, size, 0, 0, size, size)

        val plane = size * size
        inputBuffer.rewind()
        for (i in 0 until plane) {
            val p = squarePixels[i]
            inputBuffer.put(i, ((p shr 16) and 0xFF) / 255f)
            inputBuffer.put(plane + i, ((p shr 8) and 0xFF) / 255f)
            inputBuffer.put(2 * plane + i, (p and 0xFF) / 255f)
        }
        inputBuffer.rewind()
    }

    override fun close() {
        session.close()
        squareBitmap.recycle()
    }

    companion object {
        private const val TAG = "NavEchoYolo"
        const val MODEL_ASSET = "yolov8n.onnx"

        /** Rotate a raw sensor frame 90 degrees clockwise so it is upright in portrait. */
        fun rotateToPortrait(source: Bitmap): Bitmap {
            val matrix = Matrix().apply { postRotate(90f) }
            return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }
    }
}
