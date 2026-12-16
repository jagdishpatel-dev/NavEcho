package com.navecho

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class YoloPostProcessorTest {
    private val n = YoloPostProcessor.NUM_ANCHORS

    /** Write one anchor column into a flattened [84 x 8400] channel-first output. */
    private fun put(out: FloatArray, anchor: Int, cx: Float, cy: Float, w: Float, h: Float, cls: Int, score: Float) {
        out[anchor] = cx
        out[n + anchor] = cy
        out[2 * n + anchor] = w
        out[3 * n + anchor] = h
        out[(4 + cls) * n + anchor] = score
    }

    @Test
    fun letterboxPortraitImageIsPaddedLeftAndRight() {
        val lb = YoloPostProcessor.letterbox(480, 640)
        assertEquals(1.0f, lb.scale, 1e-6f)
        assertEquals(480, lb.scaledWidth)
        assertEquals(640, lb.scaledHeight)
        assertEquals(80f, lb.padX, 1e-6f)
        assertEquals(0f, lb.padY, 1e-6f)
    }

    @Test
    fun letterboxLandscapeImageIsPaddedTopAndBottom() {
        val lb = YoloPostProcessor.letterbox(1280, 640)
        assertEquals(0.5f, lb.scale, 1e-6f)
        assertEquals(640, lb.scaledWidth)
        assertEquals(320, lb.scaledHeight)
        assertEquals(0f, lb.padX, 1e-6f)
        assertEquals(160f, lb.padY, 1e-6f)
    }

    @Test
    fun decodeMapsBoxBackToSourceImageAndRemovesDuplicates() {
        val lb = YoloPostProcessor.letterbox(480, 640)
        val out = FloatArray(84 * n)
        put(out, 100, 320f, 320f, 160f, 320f, cls = 0, score = 0.90f)   // person
        put(out, 101, 322f, 322f, 160f, 320f, cls = 0, score = 0.80f)   // duplicate, should be removed
        put(out, 200, 320f, 320f, 160f, 320f, cls = 5, score = 0.70f)   // bus, different class, kept
        put(out, 300, 100f, 100f, 50f, 50f, cls = 2, score = 0.20f)     // below threshold

        val result = YoloPostProcessor.decode(out, lb)

        assertEquals(2, result.size)
        val person = result[0]
        assertEquals("person", person.label)
        assertEquals(0.90f, person.confidence, 1e-6f)
        assertEquals(1f / 3f, person.left, 1e-4f)
        assertEquals(2f / 3f, person.right, 1e-4f)
        assertEquals(0.25f, person.top, 1e-4f)
        assertEquals(0.75f, person.bottom, 1e-4f)
        assertEquals("bus", result[1].label)
    }

    @Test
    fun decodeClampsBoxesThatLeaveTheImage() {
        val lb = YoloPostProcessor.letterbox(480, 640)
        val out = FloatArray(84 * n)
        put(out, 0, 600f, 320f, 200f, 200f, cls = 56, score = 0.9f) // chair, runs off the right edge
        val box = YoloPostProcessor.decode(out, lb).single()
        assertEquals("chair", box.label)
        assertEquals(1f, box.right, 1e-6f)
    }

    @Test
    fun decodeRejectsWrongSizedOutput() {
        try {
            YoloPostProcessor.decode(FloatArray(10), YoloPostProcessor.letterbox(480, 640))
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message!!.contains("unexpected model output size"))
        }
    }

    private fun obj(label: String, left: Float, right: Float, meters: Double, size: Float = 0.2f) =
        DetectedObject(Detection(label, 0, 0.9f, left, 0.4f, right, 0.4f + size), meters)

    @Test
    fun selectAheadIgnoresObjectsOutsideTheMiddleThird() {
        val onlySides = listOf(obj("left", 0.0f, 0.2f, 1.0), obj("right", 0.8f, 1.0, 1.0))
        assertNull(YoloPostProcessor.selectAhead(onlySides))
    }

    @Test
    fun selectAheadPrefersNearestMeasuredObject() {
        val list = listOf(obj("far", 0.3f, 0.6f, 3.2), obj("near", 0.4f, 0.7f, 1.4), obj("side", 0.0f, 0.2f, 0.5))
        assertEquals("near", YoloPostProcessor.selectAhead(list)!!.detection.label)
    }

    @Test
    fun selectAheadFallsBackToLargestBoxWithoutDepth() {
        val list = listOf(obj("small", 0.4f, 0.6f, -1.0, size = 0.1f), obj("big", 0.3f, 0.7f, -1.0, size = 0.5f))
        val picked = YoloPostProcessor.selectAhead(list)
        assertNotNull(picked)
        assertEquals("big", picked!!.detection.label)
    }
}
