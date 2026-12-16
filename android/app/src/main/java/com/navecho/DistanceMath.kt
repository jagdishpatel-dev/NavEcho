package com.navecho

import kotlin.math.min

/**
 * One ARCore depth frame copied out of the Image so it can be read from any thread.
 * `data` holds 16-bit depth values in millimeters (0 = no estimate), `rowStride` is in values.
 * The depth image has the same orientation as the raw camera sensor image.
 */
class DepthSnapshot(
    val width: Int,
    val height: Int,
    private val rowStride: Int,
    private val data: ShortArray,
) {
    /** Depth at one pixel in meters, or -1.0 if outside the image or without an estimate. */
    fun metersAt(x: Int, y: Int): Double {
        if (x < 0 || y < 0 || x >= width || y >= height) return -1.0
        val index = y * rowStride + x
        if (index >= data.size) return -1.0
        val millimeters = data[index].toInt() and 0xFFFF
        return if (millimeters > 0) millimeters / 1000.0 else -1.0
    }

    /** All valid depth values inside a square window centered on (cx, cy). */
    fun window(cx: Int, cy: Int, radius: Int): List<Double> {
        val values = ArrayList<Double>((2 * radius + 1) * (2 * radius + 1))
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                val m = metersAt(cx + dx, cy + dy)
                if (m > 0) values.add(m)
            }
        }
        return values
    }

    /**
     * Median depth of the middle of a detection box. [box] is in the upright portrait frame, so its
     * corners are mapped back to sensor coordinates first. Only the central 40% of the box is used
     * (box edges often contain background). Returns -1.0 when there is no valid depth.
     */
    fun metersForPortraitBox(box: Detection, samplesPerSide: Int = 5): Double {
        val shrinkU = box.width * 0.3f
        val shrinkV = box.height * 0.3f
        val u0 = box.left + shrinkU
        val u1 = box.right - shrinkU
        val v0 = box.top + shrinkV
        val v1 = box.bottom - shrinkV
        val values = ArrayList<Double>()
        for (i in 0 until samplesPerSide) {
            for (j in 0 until samplesPerSide) {
                val fu = if (samplesPerSide == 1) 0.5f else i / (samplesPerSide - 1f)
                val fv = if (samplesPerSide == 1) 0.5f else j / (samplesPerSide - 1f)
                val (sx, sy) = DistanceMath.portraitToSensor(u0 + (u1 - u0) * fu, v0 + (v1 - v0) * fv)
                val m = metersAt((sx * (width - 1)).toInt(), (sy * (height - 1)).toInt())
                if (m > 0) values.add(m)
            }
        }
        return DistanceMath.median(values)
    }
}

object DistanceMath {
    const val NEAR_URGENT_METERS = 0.7
    const val NEAR_JUMP_METERS = 0.3
    const val TEMPORAL_WINDOW = 5
    const val FOCUS_SMOOTHING_NEW_WEIGHT = 0.3

    /** Camera2 reports focus distance in diopters (1 / meters). */
    fun focusDiopterToMeters(diopters: Double): Double = if (diopters > 0.0) 1.0 / diopters else -1.0

    /** Median of a list, or -1.0 when empty. */
    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return -1.0
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }

    /**
     * The detector sees the upright (rotated 90 degrees clockwise) image; ARCore depth is in raw
     * sensor orientation. Map a normalized point (u, v) in the upright image to the sensor image.
     */
    fun portraitToSensor(u: Float, v: Float): Pair<Float, Float> = Pair(v, 1f - u)
}

/** Exponential moving average: next = (1 - w) * previous + w * new. */
class Ema(private val newWeight: Double = DistanceMath.FOCUS_SMOOTHING_NEW_WEIGHT) {
    private var value = -1.0

    fun update(sample: Double): Double {
        value = if (value < 0) sample else (1.0 - newWeight) * value + newWeight * sample
        return value
    }

    fun reset() {
        value = -1.0
    }
}

/**
 * Turns noisy per-frame ARCore depth into one steady distance.
 *  1. median of the last [window] center-region medians (removes outliers)
 *  2. but if something is suddenly much closer (<= 0.7 m, or 0.3 m closer than the median),
 *     report that nearest value right away so a quick obstacle is not smoothed away.
 */
class DepthFilter(private val window: Int = DistanceMath.TEMPORAL_WINDOW) {
    private val recent = ArrayDeque<Double>()

    /** [regionMedian] and [nearest] in meters; returns -1.0 if there is no valid region median. */
    fun update(regionMedian: Double, nearest: Double): Double {
        if (regionMedian <= 0.0) return -1.0
        recent.addLast(regionMedian)
        while (recent.size > window) recent.removeFirst()
        val temporal = DistanceMath.median(recent.toList())
        val nearestIsUrgent = nearest > 0.0 &&
            (nearest <= DistanceMath.NEAR_URGENT_METERS || temporal - nearest >= DistanceMath.NEAR_JUMP_METERS)
        return if (nearestIsUrgent) min(nearest, temporal) else temporal
    }

    fun reset() = recent.clear()
}

/** Convert an Android YUV_420_888 camera image to NV21 so it can be JPEG-encoded. */
object YuvConverter {
    fun toNv21(
        width: Int,
        height: Int,
        y: ByteArray,
        yRowStride: Int,
        u: ByteArray,
        v: ByteArray,
        uvRowStride: Int,
        uvPixelStride: Int,
    ): ByteArray {
        val nv21 = ByteArray(width * height * 3 / 2)
        var pos = 0
        for (row in 0 until height) {
            System.arraycopy(y, row * yRowStride, nv21, pos, width)
            pos += width
        }
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                val index = row * uvRowStride + col * uvPixelStride
                nv21[pos++] = if (index < v.size) v[index] else 0
                nv21[pos++] = if (index < u.size) u[index] else 0
            }
        }
        return nv21
    }
}
