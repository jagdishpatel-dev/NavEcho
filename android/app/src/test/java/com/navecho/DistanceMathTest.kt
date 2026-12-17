package com.navecho

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DistanceMathTest {
    @Test
    fun focusDiopterConvertsToMeters() {
        assertEquals(2.0, DistanceMath.focusDiopterToMeters(0.5), 1e-9)
        assertEquals(4.0, DistanceMath.focusDiopterToMeters(0.25), 1e-9)
        assertEquals(-1.0, DistanceMath.focusDiopterToMeters(0.0), 1e-9)
    }

    @Test
    fun medianHandlesOddEvenAndEmpty() {
        assertEquals(3.0, DistanceMath.median(listOf(9.0, 3.0, 1.0)), 1e-9)
        assertEquals(2.5, DistanceMath.median(listOf(1.0, 2.0, 3.0, 4.0)), 1e-9)
        assertEquals(-1.0, DistanceMath.median(emptyList()), 1e-9)
    }

    @Test
    fun emaWeightsOldReadingSeventyPercent() {
        val ema = Ema()
        assertEquals(2.0, ema.update(2.0), 1e-9)          // first reading is used as is
        assertEquals(0.7 * 2.0 + 0.3 * 1.0, ema.update(1.0), 1e-9)
    }

    @Test
    fun depthFilterIgnoresOneOutlierButReactsToNearObstacle() {
        val filter = DepthFilter()
        listOf(3.0, 3.0, 3.0, 3.0).forEach { filter.update(it, it) }
        // a single bad region median of 0.4 m does not drag the answer down when nearest is also far
        assertEquals(3.0, filter.update(0.4, 3.0), 1e-9)
        // but a nearest point 0.3 m or more closer than the median is reported immediately
        assertEquals(2.4, filter.update(3.0, 2.4), 1e-9)
        // and anything within 0.7 m is reported as is
        assertEquals(0.6, filter.update(3.0, 0.6), 1e-9)
        assertEquals(-1.0, filter.update(-1.0, -1.0), 1e-9)
    }

    @Test
    fun portraitCenterMapsToSensorCenterAndCornersRotate() {
        assertEquals(Pair(0.5f, 0.5f), DistanceMath.portraitToSensor(0.5f, 0.5f))
        // top-left of the upright image is the bottom-left of the raw sensor image
        assertEquals(Pair(0f, 1f), DistanceMath.portraitToSensor(0f, 0f))
        // top-right of the upright image is the top-left of the raw sensor image
        assertEquals(Pair(0f, 0f), DistanceMath.portraitToSensor(1f, 0f))
    }

    @Test
    fun depthSnapshotReadsWithRowStrideAndIgnoresZeros() {
        // 3 wide x 2 high, row stride 4 values (one padding value per row)
        val data = shortArrayOf(1000, 2000, 3000, 7, 0, 5000, 6000, 7)
        val depth = DepthSnapshot(3, 2, 4, data)
        assertEquals(1.0, depth.metersAt(0, 0), 1e-9)
        assertEquals(3.0, depth.metersAt(2, 0), 1e-9)
        assertEquals(-1.0, depth.metersAt(0, 1), 1e-9)     // zero means no estimate
        assertEquals(6.0, depth.metersAt(2, 1), 1e-9)
        assertEquals(-1.0, depth.metersAt(3, 0), 1e-9)     // outside the image
        assertEquals(listOf(1.0, 2.0, 5.0), depth.window(0, 0, 1).sorted().take(3))
    }

    @Test
    fun boxDepthIsReadFromTheRotatedSensorRegion() {
        // Raw sensor image 8 x 6. Bottom half (rows 3..5) is close (1 m), top half is far (3 m).
        val w = 8
        val h = 6
        val data = ShortArray(w * h) { i -> if (i / w >= 3) 1000 else 3000 }
        val depth = DepthSnapshot(w, h, w, data)
        // Left side of the upright image maps to the bottom of the sensor image.
        val leftBox = Detection("chair", 56, 0.9f, 0.0f, 0.2f, 0.4f, 0.8f)
        val rightBox = Detection("chair", 56, 0.9f, 0.6f, 0.2f, 1.0f, 0.8f)
        assertEquals(1.0, depth.metersForPortraitBox(leftBox), 1e-9)
        assertEquals(3.0, depth.metersForPortraitBox(rightBox), 1e-9)
    }

    @Test
    fun yuvConverterHonorsRowAndPixelStrides() {
        val y = byteArrayOf(1, 2, 3, 4, 9, 9, 5, 6, 7, 8, 9, 9)   // 4x2 image, row stride 6
        val u = byteArrayOf(10, 0, 11, 0)                          // pixel stride 2
        val v = byteArrayOf(20, 0, 21, 0)
        val nv21 = YuvConverter.toNv21(4, 2, y, 6, u, v, uvRowStride = 4, uvPixelStride = 2)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 20, 10, 21, 11), nv21)
    }
}
