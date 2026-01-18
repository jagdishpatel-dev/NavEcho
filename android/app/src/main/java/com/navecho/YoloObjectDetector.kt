package com.navecho

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.facebook.react.bridge.*
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import kotlin.math.max
import kotlin.math.min

data class Detection(
    val label: String,
    val confidence: Float,
    val boundingBox: RectF,
    val distance: Float = 0f
)

data class RectF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

class YoloObjectDetector(private val context: ReactApplicationContext) {
    
    private var interpreter: Interpreter? = null
    private val labels = listOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat",
        "traffic light", "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat",
        "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe", "backpack",
        "umbrella", "handbag", "tie", "suitcase", "frisbee", "skis", "snowboard", "sports ball",
        "kite", "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket",
        "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
        "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair",
        "couch", "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse",
        "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink",
        "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier",
        "toothbrush"
    )
    
    companion object {
        private const val TAG = "YoloDetector"
        private const val INPUT_SIZE = 640
        private const val CONFIDENCE_THRESHOLD = 0.25f
        private const val IOU_THRESHOLD = 0.45f
    }

    fun initialize(): Boolean {
        return try {
            Log.d(TAG, "Initializing YOLO model...")
            val modelBuffer = FileUtil.loadMappedFile(context, "yolov8n.tflite")
            
            val options = Interpreter.Options().apply {
                setNumThreads(4)
            }
            
            interpreter = Interpreter(modelBuffer, options)
            Log.d(TAG, "YOLO model initialized successfully")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize YOLO model", e)
            false
        }
    }

    fun detectObjects(imageData: ByteArray, width: Int, height: Int): List<Detection> {
        if (interpreter == null) {
            Log.e(TAG, "Interpreter not initialized")
            return emptyList()
        }

        return try {
            val bitmap = BitmapFactory.decodeByteArray(imageData, 0, imageData.size) ?: return emptyList()
            detectObjects(bitmap)
        } catch (e: Exception) {
            Log.e(TAG, "Error during object detection", e)
            emptyList()
        }
    }

    fun detectObjects(bitmap: Bitmap): List<Detection> {
        if (interpreter == null) {
            Log.e(TAG, "Interpreter not initialized")
            return emptyList()
        }

        return try {
            val tensorImage = preprocessImage(bitmap)
            
            val outputShape = interpreter!!.getOutputTensor(0).shape()
            val outputBuffer = TensorBuffer.createFixedSize(outputShape, org.tensorflow.lite.DataType.FLOAT32)
            
            interpreter!!.run(tensorImage.buffer, outputBuffer.buffer.rewind())
            
            val detections = parseOutput(outputBuffer, bitmap.width, bitmap.height)
            val filteredDetections = applyNMS(detections)
            
            Log.d(TAG, "Detected ${filteredDetections.size} objects")
            filteredDetections
        } catch (e: Exception) {
            Log.e(TAG, "Error during object detection", e)
            emptyList()
        }
    }

    private fun preprocessImage(bitmap: Bitmap): TensorImage {
        val imageProcessor = ImageProcessor.Builder()
            .add(ResizeOp(INPUT_SIZE, INPUT_SIZE, ResizeOp.ResizeMethod.BILINEAR))
            .add(NormalizeOp(0f, 255f))
            .build()

        var tensorImage = TensorImage.fromBitmap(bitmap)
        tensorImage = imageProcessor.process(tensorImage)
        return tensorImage
    }

    private fun parseOutput(output: TensorBuffer, imageWidth: Int, imageHeight: Int): List<Detection> {
        val detections = mutableListOf<Detection>()
        val outputArray = output.floatArray
        
        val outputShape = interpreter!!.getOutputTensor(0).shape()
        val numPredictions = outputShape[1]
        val numElements = outputShape[2]
        
        val scaleX = imageWidth.toFloat() / INPUT_SIZE
        val scaleY = imageHeight.toFloat() / INPUT_SIZE

        for (i in 0 until numPredictions) {
            val baseIndex = i * numElements
            
            val cx = outputArray[baseIndex] * scaleX
            val cy = outputArray[baseIndex + 1] * scaleY
            val w = outputArray[baseIndex + 2] * scaleX
            val h = outputArray[baseIndex + 3] * scaleY
            
            var maxConfidence = 0f
            var maxClassIndex = -1
            
            for (j in 4 until numElements) {
                val confidence = outputArray[baseIndex + j]
                if (confidence > maxConfidence) {
                    maxConfidence = confidence
                    maxClassIndex = j - 4
                }
            }
            
            if (maxConfidence > CONFIDENCE_THRESHOLD && maxClassIndex >= 0 && maxClassIndex < labels.size) {
                val left = cx - w / 2
                val top = cy - h / 2
                val right = cx + w / 2
                val bottom = cy + h / 2
                
                detections.add(
                    Detection(
                        label = labels[maxClassIndex],
                        confidence = maxConfidence,
                        boundingBox = RectF(left, top, right, bottom)
                    )
                )
            }
        }
        return detections
    }

    private fun applyNMS(detections: List<Detection>): List<Detection> {
        if (detections.isEmpty()) return emptyList()
        
        val sortedDetections = detections.sortedByDescending { it.confidence }
        val result = mutableListOf<Detection>()
        
        for (detection in sortedDetections) {
            var shouldKeep = true
            
            for (kept in result) {
                if (kept.label == detection.label) {
                    val iou = calculateIOU(detection.boundingBox, kept.boundingBox)
                    if (iou > IOU_THRESHOLD) {
                        shouldKeep = false
                        break
                    }
                }
            }
            
            if (shouldKeep) {
                result.add(detection)
            }
        }
        return result
    }

    private fun calculateIOU(box1: RectF, box2: RectF): Float {
        val x1 = max(box1.left, box2.left)
        val y1 = max(box1.top, box2.top)
        val x2 = min(box1.right, box2.right)
        val y2 = min(box1.bottom, box2.bottom)
        
        if (x2 < x1 || y2 < y1) return 0f
        
        val intersection = (x2 - x1) * (y2 - y1)
        val area1 = (box1.right - box1.left) * (box1.bottom - box1.top)
        val area2 = (box2.right - box2.left) * (box2.bottom - box2.top)
        val union = area1 + area2 - intersection
        
        return intersection / union
    }

    fun release() {
        interpreter?.close()
        interpreter = null
        Log.d(TAG, "YOLO model released")
    }

    fun convertDetectionsToWritableArray(detections: List<Detection>): WritableArray {
        val array = Arguments.createArray()
        
        for (detection in detections) {
            val map = Arguments.createMap().apply {
                putString("label", detection.label)
                putDouble("confidence", detection.confidence.toDouble())
                
                val bbox = Arguments.createMap().apply {
                    putDouble("left", detection.boundingBox.left.toDouble())
                    putDouble("top", detection.boundingBox.top.toDouble())
                    putDouble("right", detection.boundingBox.right.toDouble())
                    putDouble("bottom", detection.boundingBox.bottom.toDouble())
                }
                putMap("boundingBox", bbox)
                putDouble("distance", detection.distance.toDouble())
            }
            array.pushMap(map)
        }
        return array
    }
}