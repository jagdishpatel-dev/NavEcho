package com.navecho

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.exceptions.NotYetAvailableException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native sensing for NavEcho. Estimates the distance straight ahead and identifies objects, then
 * sends both to JavaScript as events:
 *
 *  - "DepthUpdate"     { distanceMeters, nearestMeters?, mode }            up to 20 times a second
 *  - "ObjectsDetected" { objects[], aheadLabel?, aheadDistanceMeters? }    about 3 times a second
 *
 * Distance source, in order of preference:
 *  1. ARCore Depth API (depth from motion, no LiDAR needed). Median of the center region, filtered
 *     over time. Falls back to (2) if ARCore or depth is unsupported, or no depth arrives in 5 s.
 *  2. Camera2 autofocus: LENS_FOCUS_DISTANCE is in diopters, so meters = 1 / diopters.
 *
 * Objects: YOLOv8n on ONNX Runtime (see [YoloOnnxDetector]). With ARCore depth, each box also gets
 * its own distance from the depth image.
 *
 * Assumes the phone is held upright (portrait) with a back camera whose sensor is rotated 90 degrees,
 * which is true for almost all phones.
 */
class ARCoreDepthModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {

    private enum class Mode(val label: String) { NONE("none"), ARCORE("ARCore"), CAMERA2("Camera2") }

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val running = AtomicBoolean(false)
    @Volatile private var mode = Mode.NONE

    // ARCore state (sensing thread only)
    private var session: Session? = null
    private var offscreenGl: OffscreenGl? = null
    private val depthFilter = DepthFilter()
    @Volatile private var depthSnapshot: DepthSnapshot? = null
    private var arStartMs = 0L
    private var hasDepth = false

    // Camera2 fallback state (sensing thread only, except lastJpeg)
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    @Volatile private var lastJpeg: ByteArray? = null
    private val focusEma = Ema()

    @Volatile private var centerMeters = -1.0
    private var lastEmitMs = 0L
    private var lastDetectMs = 0L

    // Detection runs on its own thread so it never delays the 20 Hz depth loop.
    private val detectExecutor = Executors.newSingleThreadExecutor()
    private val detectBusy = AtomicBoolean(false)
    private var detector: YoloOnnxDetector? = null // detect thread only
    @Volatile private var detectFailures = 0

    override fun getName(): String = "ARCoreDepth"

    // ---------------------------------------------------------------- JS API

    @ReactMethod
    fun startSession(promise: Promise) {
        if (reactApplicationContext.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            promise.reject("PERMISSION", "Camera permission not granted")
            return
        }
        if (!running.compareAndSet(false, true)) {
            promise.resolve("Already running: ${mode.label}")
            return
        }
        val t = HandlerThread("NavEchoSensing").also { it.start() }
        thread = t
        handler = Handler(t.looper).also { it.post { startOnSensingThread(promise) } }
    }

    @ReactMethod
    fun stopSession(promise: Promise) {
        val h = handler
        val t = thread
        if (!running.getAndSet(false) || h == null || t == null) {
            promise.resolve("stopped")
            return
        }
        h.post {
            teardown()
            if (thread === t) {
                thread = null
                handler = null
            }
            t.quitSafely()
            promise.resolve("stopped")
        }
    }

    @ReactMethod
    fun getCurrentDepth(promise: Promise) {
        promise.resolve(centerMeters)
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required by React Native's event emitter; nothing to do.
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required by React Native's event emitter; nothing to do.
    }

    override fun invalidate() {
        running.set(false)
        handler?.post { teardown() }
        thread?.quitSafely()
        detectExecutor.execute { detector?.close(); detector = null }
        detectExecutor.shutdown()
        super.invalidate()
    }

    // ---------------------------------------------------------------- startup

    private fun startOnSensingThread(promise: Promise) {
        val started = try {
            tryStartArCore()
        } catch (e: Exception) {
            Log.w(TAG, "ARCore start failed, using Camera2: ${e.message}", e)
            false
        }
        if (started) {
            promise.resolve("ARCore depth")
            handler?.post(arLoop)
        } else {
            releaseArCore()
            startCamera2(promise)
        }
    }

    /** Returns true if an ARCore session with depth is running. Throws or returns false otherwise. */
    private fun tryStartArCore(): Boolean {
        val context = reactApplicationContext
        val availability = ArCoreApk.getInstance().checkAvailability(context)
        if (availability != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
            Log.i(TAG, "ARCore not ready ($availability)")
            return false
        }

        val s = Session(context)
        session = s
        if (!s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
            Log.i(TAG, "ARCore depth not supported on this device")
            return false
        }
        val config = s.config
        config.depthMode = Config.DepthMode.AUTOMATIC
        config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
        config.focusMode = Config.FocusMode.AUTO
        s.configure(config)

        // ARCore refuses to update() until a camera texture is set. We never draw the camera, so a
        // texture on a 1x1 off-screen GL surface is enough. The GL context must stay on this thread.
        val gl = OffscreenGl().also { it.init() }
        offscreenGl = gl
        s.setCameraTextureName(gl.textureId)
        s.setDisplayGeometry(Surface.ROTATION_0, 1080, 1920)
        s.resume()

        mode = Mode.ARCORE
        arStartMs = SystemClock.uptimeMillis()
        hasDepth = false
        depthFilter.reset()
        return true
    }

    private fun releaseArCore() {
        try {
            session?.pause()
        } catch (e: Exception) {
            Log.w(TAG, "pause failed", e)
        }
        session?.close()
        session = null
        offscreenGl?.release()
        offscreenGl = null
        if (mode == Mode.ARCORE) mode = Mode.NONE
    }

    // ---------------------------------------------------------------- ARCore loop

    private val arLoop = object : Runnable {
        override fun run() {
            if (!running.get() || mode != Mode.ARCORE) return
            val s = session ?: return
            try {
                val frame = s.update()
                readDepth(frame)
                if (mode != Mode.ARCORE) return // readDepth switched to Camera2
                maybeDetectFromArCore(frame)
            } catch (e: Exception) {
                Log.e(TAG, "AR frame error", e)
            }
            if (mode == Mode.ARCORE) handler?.postDelayed(this, DEPTH_INTERVAL_MS)
        }
    }

    private fun readDepth(frame: Frame) {
        val snapshot = try {
            frame.acquireDepthImage16Bits().use { image ->
                val plane = image.planes[0]
                val shorts = plane.buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                val data = ShortArray(shorts.remaining())
                shorts.get(data)
                DepthSnapshot(image.width, image.height, plane.rowStride / 2, data)
            }
        } catch (e: NotYetAvailableException) {
            // Depth-from-motion needs the phone to move a little first. Give up after a while.
            if (!hasDepth && SystemClock.uptimeMillis() - arStartMs > NO_DEPTH_TIMEOUT_MS) {
                Log.i(TAG, "No ARCore depth after ${NO_DEPTH_TIMEOUT_MS} ms, switching to Camera2")
                releaseArCore()
                startCamera2(null)
            }
            return
        }

        hasDepth = true
        depthSnapshot = snapshot
        val window = snapshot.window(snapshot.width / 2, snapshot.height / 2, 2) // 5 x 5 center
        val nearest = window.minOrNull() ?: -1.0
        val distance = depthFilter.update(DistanceMath.median(window), nearest)
        if (distance > 0) {
            centerMeters = distance
            emitDepth(distance, nearest)
        }
    }

    private fun maybeDetectFromArCore(frame: Frame) {
        val now = SystemClock.uptimeMillis()
        if (now - lastDetectMs < DETECT_INTERVAL_MS || detectBusy.get() || detectFailures >= MAX_DETECT_FAILURES) return
        val bitmap: Bitmap? = try {
            frame.acquireCameraImage().use { imageToUprightBitmap(it) }
        } catch (e: NotYetAvailableException) {
            null
        }
        if (bitmap == null) return
        lastDetectMs = now
        submitDetection(bitmap, depthSnapshot)
    }

    private fun imageToUprightBitmap(image: Image): Bitmap? {
        val y = image.planes[0]
        val u = image.planes[1]
        val v = image.planes[2]
        val nv21 = YuvConverter.toNv21(
            image.width, image.height,
            y.buffer.toByteArray(), y.rowStride,
            u.buffer.toByteArray(), v.buffer.toByteArray(),
            u.rowStride, u.pixelStride,
        )
        val jpeg = ByteArrayOutputStream().also {
            YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
                .compressToJpeg(Rect(0, 0, image.width, image.height), 85, it)
        }.toByteArray()
        val raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        val upright = YoloOnnxDetector.rotateToPortrait(raw)
        raw.recycle()
        return upright
    }

    private fun ByteBuffer.toByteArray(): ByteArray {
        val copy = duplicate()
        copy.rewind()
        return ByteArray(copy.remaining()).also { copy.get(it) }
    }

    // ---------------------------------------------------------------- Camera2 fallback

    @SuppressLint("MissingPermission") // checked in startSession
    private fun startCamera2(promise: Promise?) {
        try {
            val manager = reactApplicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            if (cameraId == null) {
                failStart(promise, "CAMERA_ERROR", "No back-facing camera available")
                return
            }

            val reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ r ->
                try {
                    r.acquireLatestImage()?.use { image ->
                        if (image.format == ImageFormat.JPEG) lastJpeg = image.planes[0].buffer.toByteArray()
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Camera2 image error", e)
                }
            }, handler)

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    startCaptureSession(device, reader, promise)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    cameraDevice = null
                    failStart(promise, "CAMERA_ERROR", "Camera error: $error")
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Camera2 start error", e)
            failStart(promise, "CAMERA_ERROR", e.message)
        }
    }

    private fun startCaptureSession(device: CameraDevice, reader: ImageReader, promise: Promise?) {
        try {
            device.createCaptureSession(
                listOf(reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(reader.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }
                            session.setRepeatingRequest(request.build(), focusCallback, handler)
                            mode = Mode.CAMERA2
                            focusEma.reset()
                            promise?.resolve("Camera2 focus distance")
                        } catch (e: Exception) {
                            failStart(promise, "CAMERA_ERROR", "Failed to start capture: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        failStart(promise, "CAMERA_ERROR", "Capture session configuration failed")
                    }
                },
                handler,
            )
        } catch (e: Exception) {
            failStart(promise, "CAMERA_ERROR", "Failed to create capture session: ${e.message}")
        }
    }

    private val focusCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            val diopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: return
            val meters = DistanceMath.focusDiopterToMeters(diopters.toDouble())
            if (meters <= 0) return
            val smoothed = focusEma.update(meters)
            centerMeters = smoothed
            emitDepth(smoothed, smoothed)
            maybeDetectFromCamera2()
        }
    }

    private fun maybeDetectFromCamera2() {
        val now = SystemClock.uptimeMillis()
        if (now - lastDetectMs < DETECT_INTERVAL_MS || detectBusy.get() || detectFailures >= MAX_DETECT_FAILURES) return
        val jpeg = lastJpeg ?: return
        val raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return
        val upright = YoloOnnxDetector.rotateToPortrait(raw)
        raw.recycle()
        lastDetectMs = now
        submitDetection(upright, null) // autofocus gives one distance for the whole view, not per object
    }

    private fun failStart(promise: Promise?, code: String, message: String?) {
        teardown()
        running.set(false)
        thread?.quitSafely()
        thread = null
        handler = null
        promise?.reject(code, message)
    }

    // ---------------------------------------------------------------- detection

    private fun submitDetection(bitmap: Bitmap, depth: DepthSnapshot?) {
        detectBusy.set(true)
        detectExecutor.execute {
            try {
                val yolo = detector ?: YoloOnnxDetector(reactApplicationContext).also { detector = it }
                val objects = yolo.detect(bitmap).map {
                    DetectedObject(it, depth?.metersForPortraitBox(it) ?: -1.0)
                }
                detectFailures = 0
                emitObjects(objects)
            } catch (t: Throwable) {
                detectFailures++
                Log.e(TAG, "Detection failed ($detectFailures/$MAX_DETECT_FAILURES); distance still works", t)
            } finally {
                bitmap.recycle()
                detectBusy.set(false)
            }
        }
    }

    // ---------------------------------------------------------------- events

    private fun emitDepth(distance: Double, nearest: Double) {
        val now = SystemClock.uptimeMillis()
        if (now - lastEmitMs < MIN_EMIT_INTERVAL_MS) return
        lastEmitMs = now
        val map = Arguments.createMap()
        map.putDouble("distanceMeters", distance)
        if (nearest > 0) map.putDouble("nearestMeters", nearest)
        map.putString("mode", mode.label)
        sendEvent("DepthUpdate", map)
    }

    private fun emitObjects(objects: List<DetectedObject>) {
        val array = Arguments.createArray()
        for (o in objects) {
            val d = o.detection
            array.pushMap(Arguments.createMap().apply {
                putString("label", d.label)
                putDouble("confidence", d.confidence.toDouble())
                putDouble("distanceMeters", o.meters)
                putDouble("left", d.left.toDouble())
                putDouble("top", d.top.toDouble())
                putDouble("right", d.right.toDouble())
                putDouble("bottom", d.bottom.toDouble())
            })
        }
        val map = Arguments.createMap()
        map.putArray("objects", array)
        YoloPostProcessor.selectAhead(objects)?.let { ahead ->
            map.putString("aheadLabel", ahead.detection.label)
            map.putDouble("aheadConfidence", ahead.detection.confidence.toDouble())
            if (ahead.meters > 0) map.putDouble("aheadDistanceMeters", ahead.meters)
        }
        sendEvent("ObjectsDetected", map)
    }

    private fun sendEvent(name: String, params: WritableMap) {
        try {
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(name, params)
        } catch (e: Exception) {
            Log.e(TAG, "Emit $name failed", e)
        }
    }

    // ---------------------------------------------------------------- teardown

    private fun teardown() {
        handler?.removeCallbacksAndMessages(null)
        releaseArCore()
        try {
            captureSession?.close()
            cameraDevice?.close()
            imageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Camera2 close failed", e)
        }
        captureSession = null
        cameraDevice = null
        imageReader = null
        lastJpeg = null
        depthSnapshot = null
        depthFilter.reset()
        focusEma.reset()
        centerMeters = -1.0
        mode = Mode.NONE
    }

    /** A 1x1 pbuffer EGL context holding one external texture, so ARCore has somewhere to write. */
    private class OffscreenGl {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var textureId = 0
            private set

        fun init() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "no EGL config"
            }
            val config = configs[0]

            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            surface = EGL14.eglCreatePbufferSurface(
                display, config,
                intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent failed" }

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        }

        fun release() {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY
            context = EGL14.EGL_NO_CONTEXT
            surface = EGL14.EGL_NO_SURFACE
        }
    }

    companion object {
        private const val TAG = "NavEcho"
        private const val DEPTH_INTERVAL_MS = 50L          // 20 Hz
        private const val MIN_EMIT_INTERVAL_MS = 50L
        private const val DETECT_INTERVAL_MS = 300L        // about 3 detections a second
        private const val NO_DEPTH_TIMEOUT_MS = 5000L
        private const val MAX_DETECT_FAILURES = 3
    }
}
