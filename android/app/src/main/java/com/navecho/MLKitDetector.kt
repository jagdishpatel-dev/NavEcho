package com.navecho

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MLKitDetector {
    companion object {
        private const val TAG = "MLKitDetector"
    }

    private var objectDetector: ObjectDetector? = null

    private fun getDetector(): ObjectDetector {
        if (objectDetector == null) {
            objectDetector = ObjectDetection.getClient(
                ObjectDetectorOptions.Builder()
                    .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
                    .enableMultipleObjects()
                    .enableClassification()
                    .build()
            )
        }
        return objectDetector!!
    }

    data class DetectionResult(
        val label: String,
        val confidence: Float,
        val boundingBox: BoundingBox
    )

    data class BoundingBox(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    )

    fun detectObjects(bitmap: Bitmap): List<DetectionResult> {
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val detections = mutableListOf<DetectionResult>()
            val detector = getDetector()
            val latch = CountDownLatch(1)

            detector.process(image)
                .addOnSuccessListener { mlkitDetections ->
                    try {
                        for (detection in mlkitDetections) {
                            val boundingBox = detection.boundingBox
                            val box = BoundingBox(
                                left = boundingBox.left.toInt(),
                                top = boundingBox.top.toInt(),
                                right = boundingBox.right.toInt(),
                                bottom = boundingBox.bottom.toInt()
                            )

                            // Get label from classifications if available
                            val label = if (detection.labels.isNotEmpty()) {
                                detection.labels[0].text
                            } else {
                                "Object"
                            }

                            val confidence = if (detection.labels.isNotEmpty()) {
                                detection.labels[0].confidence
                            } else {
                                0.5f
                            }

                            detections.add(
                                DetectionResult(
                                    label = label,
                                    confidence = confidence,
                                    boundingBox = box
                                )
                            )
                        }
                        Log.d(TAG, "ML Kit detected ${detections.size} objects")
                    } finally {
                        latch.countDown()
                    }
                }
                .addOnFailureListener { e ->
                    Log.e(TAG, "ML Kit detection failed: ${e.message}", e)
                    latch.countDown()
                }
                .addOnCanceledListener {
                    Log.w(TAG, "ML Kit detection was canceled")
                    latch.countDown()
                }

            // Wait for async result with timeout
            val completed = latch.await(2, TimeUnit.SECONDS)
            if (!completed) {
                Log.w(TAG, "ML Kit detection timed out")
            }
            detections
        } catch (e: Exception) {
            Log.e(TAG, "Error in detectObjects: ${e.message}", e)
            emptyList()
        }
    }

    fun release() {
        try {
            objectDetector?.close()
            objectDetector = null
            Log.d(TAG, "Detector released")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing detector: ${e.message}", e)
        }
    }
}
