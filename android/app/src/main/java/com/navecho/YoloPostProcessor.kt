package com.navecho

import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * One detected object. Box coordinates are normalized to 0..1 in the image that was given to the
 * detector (the upright, portrait-oriented frame, not the raw sensor frame).
 */
data class Detection(
    val label: String,
    val classId: Int,
    val confidence: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = max(0f, width) * max(0f, height)
}

/** A detection plus the distance (meters) measured to it, or -1.0 if no depth was available. */
data class DetectedObject(val detection: Detection, val meters: Double)

/** How a source image was scaled and padded to fit the square model input. */
data class Letterbox(
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val scaledWidth: Int,
    val scaledHeight: Int,
    val srcWidth: Int,
    val srcHeight: Int,
)

/**
 * Pure (no Android) pre/post-processing for YOLOv8n exported to ONNX with imgsz=640.
 *
 * Model input : float32 [1, 3, 640, 640], RGB, values 0..1, letterboxed with gray (114) padding.
 * Model output: float32 [1, 84, 8400]. Channel-first: rows 0..3 are cx, cy, w, h in 640-pixel
 *               letterbox space; rows 4..83 are the 80 COCO class scores (no objectness score).
 */
object YoloPostProcessor {
    const val INPUT_SIZE = 640
    const val NUM_CLASSES = 80
    const val NUM_ANCHORS = 8400
    const val DEFAULT_CONFIDENCE = 0.35f
    const val DEFAULT_IOU = 0.45f
    const val MAX_DETECTIONS = 20

    val LABELS: List<String> = listOf(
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
        "toothbrush",
    )

    /** Scale the source to fit inside size x size and center it, like Ultralytics' letterbox. */
    fun letterbox(srcWidth: Int, srcHeight: Int, size: Int = INPUT_SIZE): Letterbox {
        require(srcWidth > 0 && srcHeight > 0) { "image must have a positive size" }
        val scale = min(size.toFloat() / srcWidth, size.toFloat() / srcHeight)
        val scaledW = round(srcWidth * scale).toInt()
        val scaledH = round(srcHeight * scale).toInt()
        return Letterbox(
            scale = scale,
            padX = (size - scaledW) / 2f,
            padY = (size - scaledH) / 2f,
            scaledWidth = scaledW,
            scaledHeight = scaledH,
            srcWidth = srcWidth,
            srcHeight = srcHeight,
        )
    }

    /**
     * Turn the raw [84 x 8400] output (flattened, channel-first) into a short list of boxes in
     * normalized source-image coordinates, with per-class non-maximum suppression.
     */
    fun decode(
        output: FloatArray,
        lb: Letterbox,
        confidenceThreshold: Float = DEFAULT_CONFIDENCE,
        iouThreshold: Float = DEFAULT_IOU,
        numAnchors: Int = NUM_ANCHORS,
        numClasses: Int = NUM_CLASSES,
    ): List<Detection> {
        val rows = 4 + numClasses
        require(output.size == rows * numAnchors) {
            "unexpected model output size ${output.size}, expected ${rows * numAnchors}"
        }

        val candidates = ArrayList<Detection>()
        for (i in 0 until numAnchors) {
            var bestClass = -1
            var bestScore = confidenceThreshold
            for (c in 0 until numClasses) {
                val score = output[(4 + c) * numAnchors + i]
                if (score >= bestScore) {
                    bestScore = score
                    bestClass = c
                }
            }
            if (bestClass < 0) continue

            val cx = output[i]
            val cy = output[numAnchors + i]
            val w = output[2 * numAnchors + i]
            val h = output[3 * numAnchors + i]

            val left = ((cx - w / 2f) - lb.padX) / lb.scale / lb.srcWidth
            val top = ((cy - h / 2f) - lb.padY) / lb.scale / lb.srcHeight
            val right = ((cx + w / 2f) - lb.padX) / lb.scale / lb.srcWidth
            val bottom = ((cy + h / 2f) - lb.padY) / lb.scale / lb.srcHeight

            val box = Detection(
                label = LABELS.getOrElse(bestClass) { "object" },
                classId = bestClass,
                confidence = bestScore,
                left = left.coerceIn(0f, 1f),
                top = top.coerceIn(0f, 1f),
                right = right.coerceIn(0f, 1f),
                bottom = bottom.coerceIn(0f, 1f),
            )
            if (box.area > 0f) candidates.add(box)
        }
        return nonMaxSuppression(candidates, iouThreshold).take(MAX_DETECTIONS)
    }

    fun nonMaxSuppression(boxes: List<Detection>, iouThreshold: Float): List<Detection> {
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = ArrayList<Detection>()
        for (box in sorted) {
            val overlapsKept = kept.any { it.classId == box.classId && iou(it, box) > iouThreshold }
            if (!overlapsKept) kept.add(box)
        }
        return kept
    }

    fun iou(a: Detection, b: Detection): Float {
        val x1 = max(a.left, b.left)
        val y1 = max(a.top, b.top)
        val x2 = min(a.right, b.right)
        val y2 = min(a.bottom, b.bottom)
        if (x2 <= x1 || y2 <= y1) return 0f
        val inter = (x2 - x1) * (y2 - y1)
        val union = a.area + b.area - inter
        return if (union <= 0f) 0f else inter / union
    }

    /**
     * Pick the object the user is facing. A candidate must overlap the middle third of the frame
     * (left/right in the upright portrait image). Among candidates, the one with the shortest
     * measured distance wins; if none has a distance, the largest box wins.
     */
    fun selectAhead(objects: List<DetectedObject>): DetectedObject? {
        val ahead = objects.filter { it.detection.right > 1f / 3f && it.detection.left < 2f / 3f }
        if (ahead.isEmpty()) return null
        val measured = ahead.filter { it.meters > 0.0 }
        return if (measured.isNotEmpty()) {
            measured.minByOrNull { it.meters }
        } else {
            ahead.maxByOrNull { it.detection.area }
        }
    }
}
