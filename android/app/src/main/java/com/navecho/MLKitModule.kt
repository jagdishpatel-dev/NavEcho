package com.navecho

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.Log
import com.facebook.react.bridge.*

class MLKitModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    companion object {
        private const val TAG = "MLKitModule"
    }

    private val detector = MLKitDetector()

    override fun getName(): String = "MLKitVision"

    @ReactMethod
    fun detectObjects(base64Image: String, promise: Promise) {
        try {
            // Decode base64 to bitmap
            val imageBytes = Base64.decode(base64Image, Base64.DEFAULT)
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)

            if (bitmap == null) {
                promise.reject("DECODE_ERROR", "Failed to decode base64 image")
                return
            }

            Log.d(TAG, "Detecting objects in image (${bitmap.width}x${bitmap.height})")

            // Run detection
            val detections = detector.detectObjects(bitmap)

            // Convert to WritableArray
            val resultArray = WritableNativeArray()
            for (detection in detections) {
                val detectionMap = WritableNativeMap().apply {
                    putString("label", detection.label)
                    putDouble("confidence", detection.confidence.toDouble())
                    val bboxMap = WritableNativeMap().apply {
                        putInt("left", detection.boundingBox.left)
                        putInt("top", detection.boundingBox.top)
                        putInt("right", detection.boundingBox.right)
                        putInt("bottom", detection.boundingBox.bottom)
                    }
                    putMap("boundingBox", bboxMap)
                }
                resultArray.pushMap(detectionMap)
            }

            Log.d(TAG, "ML Kit detected ${detections.size} objects")
            promise.resolve(resultArray)

        } catch (e: Exception) {
            Log.e(TAG, "Error in detectObjects: ${e.message}", e)
            promise.reject("DETECTION_ERROR", e.message ?: "Unknown error")
        }
    }

    @ReactMethod
    fun release(promise: Promise) {
        try {
            detector.release()
            promise.resolve(true)
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing detector: ${e.message}", e)
            promise.reject("RELEASE_ERROR", e.message ?: "Unknown error")
        }
    }
}
