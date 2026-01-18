package com.navecho
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.Arguments
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.google.ar.core.*
import com.google.ar.core.exceptions.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class ARCoreDepthModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {

    private var session: Session? = null
    private var isRunning = false

    // Approximation mode using Camera2 if ARCore is unavailable
    private var approxMode = false
    private var cameraManager: CameraManager? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var lastFocusDistanceMeters: Double = -1.0
    private var smoothedApproxDistanceMeters: Double = -1.0
    private var depthThread: HandlerThread? = null
    private var depthHandler: Handler? = null
    private var lastDepthMeters: Double = -1.0
    private var lastCameraImage: Image? = null
    private var lastJpegBytes: ByteArray? = null  // Store JPEG bytes directly
    private val depthSampleIntervalMs = 50L
    private var lastEmitMs: Long = 0
    private val minEmitIntervalMs = 50L
    private val temporalWindowSize = 5
    private val temporalValues: ArrayDeque<Double> = ArrayDeque()
    private val nearThresholdMeters = 1.5
    private val urgentThresholdMeters = 0.7

    override fun getName(): String = "ARCoreDepth"

    @ReactMethod
    fun startSession(promise: Promise) {
        try {
            android.util.Log.d("ARCoreDepth", "Starting AR session...")
            val context = reactApplicationContext
            
            // Check ARCore availability
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            android.util.Log.d("ARCoreDepth", "ARCore availability: $availability")
            
            if (availability != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
                android.util.Log.w("ARCoreDepth", "ARCore not available, falling back to Camera2 approximation")
                startApproximationCamera(promise)
                return
            }

            // Create and configure session
            session = Session(context)
            val config = session!!.config.apply {
                depthMode = Config.DepthMode.AUTOMATIC
            }
            session!!.configure(config)

            // Resume session
            session!!.resume()
            isRunning = true
            approxMode = false
            
            android.util.Log.d("ARCoreDepth", "AR session started successfully")
            startDepthSampler()
            promise.resolve("ARCore started - Depth ready")
        } catch (e: UnavailableDeviceNotCompatibleException) {
            android.util.Log.e("ARCoreDepth", "Device not compatible", e)
            startApproximationCamera(promise)
        } catch (e: UnavailableArcoreNotInstalledException) {
            android.util.Log.e("ARCoreDepth", "ARCore not installed", e)
            startApproximationCamera(promise)
        } catch (e: Exception) {
            android.util.Log.e("ARCoreDepth", "Start error", e)
            startApproximationCamera(promise)
        }
    }

    private fun startApproximationCamera(promise: Promise) {
        try {
            val context = reactApplicationContext
            cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

            val cameraId = selectBackCamera(cameraManager!!)
            if (cameraId == null) {
                promise.reject("CAMERA_ERROR", "No back-facing camera available")
                return
            }

            // Start background thread
            backgroundThread = HandlerThread("CameraApproxThread").also { it.start() }
            backgroundHandler = Handler(backgroundThread!!.looper)

            // Prepare an ImageReader to receive JPEG frames directly
            imageReader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2)
            
            // Set up image available listener to capture frames
            imageReader?.setOnImageAvailableListener({ reader ->
                try {
                    val image = reader.acquireLatestImage()
                    if (image != null) {
                        try {
                            // Extract JPEG bytes immediately while image is valid
                            if (image.format == ImageFormat.JPEG) {
                                val buffer = image.planes[0].buffer
                                buffer.rewind()
                                val bytes = ByteArray(buffer.remaining())
                                buffer.get(bytes)
                                
                                // Rotate image 90 degrees for correct orientation
                                val rotatedBytes = rotateJpeg(bytes, 90)
                                lastJpegBytes = rotatedBytes
                                Log.d("ARCoreDepth", "Captured and rotated JPEG: ${rotatedBytes.size} bytes")
                            }
                        } finally {
                            image.close()  // Close immediately after reading
                        }
                    }
                } catch (e: Exception) {
                    Log.e("ARCoreDepth", "Image available error", e)
                }
            }, backgroundHandler)

            val stateCallback = object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    cameraDevice = device
                    try {
                        val surfaces = mutableListOf<Surface>(imageReader!!.surface)
                        device.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                try {
                                    val requestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                    requestBuilder.addTarget(imageReader!!.surface)
                                    requestBuilder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)

                                    val captureCallback = object : CameraCaptureSession.CaptureCallback() {
                                        override fun onCaptureCompleted(
                                            session: CameraCaptureSession,
                                            request: CaptureRequest,
                                            result: android.hardware.camera2.TotalCaptureResult
                                        ) {
                                            val diopters = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
                                            if (diopters != null && diopters > 0f) {
                                                // Distance in meters is approximately 1 / diopters
                                                lastFocusDistanceMeters = (1.0 / diopters.toDouble())
                                                // Exponential smoothing and emit event
                                                smoothedApproxDistanceMeters = if (smoothedApproxDistanceMeters < 0) {
                                                    lastFocusDistanceMeters
                                                } else {
                                                    0.7 * smoothedApproxDistanceMeters + 0.3 * lastFocusDistanceMeters
                                                }
                                                emitDepth(smoothedApproxDistanceMeters, smoothedApproxDistanceMeters, "Approx")
                                                Log.d("ARCoreDepth", "Approx distance (focus): ${smoothedApproxDistanceMeters}m")
                                            }
                                        }
                                    }

                                    session.setRepeatingRequest(requestBuilder.build(), captureCallback, backgroundHandler)
                                    approxMode = true
                                    isRunning = true
                                    promise.resolve("Camera Approx Mode - Using focus distance")
                                } catch (e: Exception) {
                                    Log.e("ARCoreDepth", "Failed to start repeating request", e)
                                    promise.reject("CAMERA_ERROR", "Failed to start capture: ${e.message}")
                                }
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                promise.reject("CAMERA_ERROR", "Capture session configuration failed")
                            }
                        }, backgroundHandler)
                    } catch (e: Exception) {
                        Log.e("ARCoreDepth", "Failed to create capture session", e)
                        promise.reject("CAMERA_ERROR", "Failed to create capture session: ${e.message}")
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    cameraDevice = null
                }

                override fun onError(device: CameraDevice, error: Int) {
                    Log.e("ARCoreDepth", "Camera device error: $error")
                    device.close()
                    cameraDevice = null
                    promise.reject("CAMERA_ERROR", "Camera error: $error")
                }
            }

            if (reactApplicationContext.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                promise.reject("PERMISSION", "Camera permission not granted")
                return
            }

            cameraManager!!.openCamera(cameraId, stateCallback, backgroundHandler)
        } catch (e: CameraAccessException) {
            Log.e("ARCoreDepth", "Camera access exception", e)
            promise.reject("CAMERA_ERROR", e.message)
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Camera approximation start error", e)
            promise.reject("CAMERA_ERROR", e.message)
        }
    }

    private fun selectBackCamera(manager: CameraManager): String? {
        return try {
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return id
                }
            }
            null
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Failed to select back camera", e)
            null
        }
    }

    @ReactMethod
    fun stopSession(promise: Promise) {
        try {
            session?.pause()
            session?.close()
            session = null
            isRunning = false
            approxMode = false

            // Stop camera approximation if running
            stopApproximationCamera()
            // Stop ARCore depth sampler
            stopDepthSampler()
            promise.resolve("ARCore stopped")
        } catch (e: Exception) {
            promise.reject("STOP_ERROR", e.message)
        }
    }

    private fun stopApproximationCamera() {
        try {
            lastCameraImage?.close()
            lastCameraImage = null
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
            backgroundThread?.quitSafely()
            backgroundThread = null
            backgroundHandler = null
            lastFocusDistanceMeters = -1.0
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Error stopping camera approximation", e)
        }
    }

    private fun startDepthSampler() {
        try {
            if (depthThread != null) return
            depthThread = HandlerThread("ARCoreDepthSampler").also { it.start() }
            depthHandler = Handler(depthThread!!.looper)
            lastDepthMeters = -1.0
            depthHandler?.post(depthSampleRunnable)
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Failed to start depth sampler", e)
        }
    }

    private fun stopDepthSampler() {
        try {
            depthThread?.quitSafely()
            depthThread = null
            depthHandler = null
            lastDepthMeters = -1.0
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Failed to stop depth sampler", e)
        }
    }

    private val depthSampleRunnable = object : Runnable {
        override fun run() {
            try {
                val s = session
                if (s == null || !isRunning || approxMode) {
                    scheduleNext()
                    return
                }

                val frame = s.update()
                try {
                    val depthImage = frame.acquireDepthImage16Bits()
                    val width = depthImage.width
                    val height = depthImage.height

                    val plane = depthImage.planes[0]
                    val shortBuffer = plane.buffer.asShortBuffer()
                    val rowStrideBytes = plane.rowStride
                    val pixelStrideBytes = plane.pixelStride

                    val centerX = width / 2
                    val centerY = height / 2
                    val windowRadius = 2 // 5x5 for precision
                    val samples = ArrayList<Double>(25)

                    for (dy in -windowRadius..windowRadius) {
                        val y = centerY + dy
                        if (y < 0 || y >= height) continue
                        for (dx in -windowRadius..windowRadius) {
                            val x = centerX + dx
                            if (x < 0 || x >= width) continue
                            val indexBytes = y * rowStrideBytes + x * pixelStrideBytes
                            val indexShorts = indexBytes / 2
                            val depthMm = shortBuffer.get(indexShorts).toInt() and 0xFFFF
                            if (depthMm > 0) {
                                samples.add(depthMm / 1000.0)
                            }
                        }
                    }

                    depthImage.close()

                    val roiMedianMeters = if (samples.isEmpty()) -1.0 else median(samples)
                    val nearestMeters = if (samples.isEmpty()) -1.0 else samples.minOrNull() ?: -1.0

                    if (roiMedianMeters > 0) {
                        temporalValues.addLast(roiMedianMeters)
                        while (temporalValues.size > temporalWindowSize) {
                            temporalValues.removeFirst()
                        }
                        // Adaptive: if nearest is much closer or urgent, prefer nearest for immediacy
                        val temporalMedian = median(ArrayList(temporalValues))
                        lastDepthMeters = if (nearestMeters > 0 && (
                                nearestMeters <= urgentThresholdMeters ||
                                (temporalMedian > 0 && temporalMedian - nearestMeters >= 0.3)
                            )) {
                            nearestMeters
                        } else {
                            temporalMedian
                        }
                        emitDepth(lastDepthMeters, nearestMeters, "ARCore")
                    } else {
                        lastDepthMeters = -1.0
                    }
                } catch (e: NotYetAvailableException) {
                    // Keep lastDepthMeters as-is
                } catch (e: Exception) {
                    Log.e("ARCoreDepth", "Depth sampler error", e)
                }
            } catch (e: Exception) {
                Log.e("ARCoreDepth", "Depth sampler outer error", e)
            } finally {
                scheduleNext()
            }
        }

        private fun scheduleNext() {
            depthHandler?.postDelayed(this, depthSampleIntervalMs)
        }
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return -1.0
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }

    @ReactMethod
    fun getCurrentDepth(promise: Promise) {
        if (!isRunning) {
            android.util.Log.d("ARCoreDepth", "Session not running")
            promise.resolve(-1.0)
            return
        }

        // Approximation mode using focus distance
        if (approxMode) {
            val dist = lastFocusDistanceMeters
            if (dist > 0) {
                // Exponential smoothing for more stable readings
                smoothedApproxDistanceMeters = if (smoothedApproxDistanceMeters < 0) {
                    dist
                } else {
                    0.7 * smoothedApproxDistanceMeters + 0.3 * dist
                }
                emitDepth(smoothedApproxDistanceMeters, smoothedApproxDistanceMeters, "Approx")
                promise.resolve(smoothedApproxDistanceMeters)
            } else {
                promise.resolve(-1.0)
            }
            return
        }

        // Return cached value instantly for low-latency reads
        promise.resolve(lastDepthMeters)
    }

    @ReactMethod
    fun getCameraFrame(promise: Promise) {
        if (!isRunning) {
            promise.reject("NOT_RUNNING", "AR session not running")
            return
        }

        try {
            // Handle approximation mode (Camera2 with JPEG)
            if (approxMode) {
                val jpegBytes = lastJpegBytes
                if (jpegBytes == null) {
                    promise.reject("NO_FRAME", "Camera frame not yet available. Please wait a moment.")
                    return
                }
                
                Log.d("ARCoreDepth", "Using cached JPEG: ${jpegBytes.size} bytes")
                
                try {
                    val base64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
                    Log.d("ARCoreDepth", "Base64 encoded: ${base64.length} chars")
                    promise.resolve(base64)
                } catch (e: Exception) {
                    Log.e("ARCoreDepth", "Camera2 frame error", e)
                    promise.reject("ERROR", "Camera2 failed: ${e.message}")
                }
                return
            }
            
            // Handle ARCore mode
            val s = session
            if (s == null) {
                promise.reject("NO_SESSION", "AR session not available")
                return
            }

            val frame = s.update()
            try {
                val cameraImage = frame.acquireCameraImage()
                Log.d("ARCoreDepth", "Converting ARCore frame: ${cameraImage.width}x${cameraImage.height}, format=${cameraImage.format}")
                
                // Convert YUV image to JPEG/Base64
                val imageBytes = yuv420ToJpeg(cameraImage)
                cameraImage.close()
                
                if (imageBytes != null) {
                    Log.d("ARCoreDepth", "Converted to JPEG: ${imageBytes.size} bytes")
                    val base64 = android.util.Base64.encodeToString(imageBytes, android.util.Base64.NO_WRAP)
                    Log.d("ARCoreDepth", "Base64 encoded: ${base64.length} chars")
                    promise.resolve(base64)
                } else {
                    Log.e("ARCoreDepth", "yuv420ToJpeg returned null for ARCore image")
                    promise.reject("CONVERSION_ERROR", "Failed to convert ARCore camera image - yuv420ToJpeg returned null")
                }
            } catch (e: NotYetAvailableException) {
                promise.reject("NOT_AVAILABLE", "Camera frame not yet available. Please wait.")
            }
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "getCameraFrame error", e)
            promise.reject("ERROR", "ARCore getCameraFrame failed: ${e.message}")
        }
    }

    private fun yuv420ToJpegSafe(image: Image): ByteArray? {
        return try {
            yuv420ToJpeg(image)
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "YUV conversion failed, trying alternative method", e)
            try {
                yuv420ToJpegAlternative(image)
            } catch (e2: Exception) {
                Log.e("ARCoreDepth", "Alternative conversion also failed", e2)
                null
            }
        }
    }

    private fun yuv420ToJpegAlternative(image: Image): ByteArray? {
        try {
            Log.d("ARCoreDepth", "Using alternative YUV conversion")
            
            val width = image.width
            val height = image.height
            val planes = image.planes
            
            // Create NV21 array
            val nv21Size = width * height * 3 / 2
            val nv21 = ByteArray(nv21Size)
            
            // Copy Y plane safely
            val yPlane = planes[0]
            val yBuffer = yPlane.buffer.duplicate()
            yBuffer.rewind()
            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            
            var pos = 0
            for (row in 0 until height) {
                for (col in 0 until width) {
                    val index = row * yRowStride + col * yPixelStride
                    if (index < yBuffer.limit() && pos < nv21.size) {
                        nv21[pos++] = yBuffer.get(index)
                    }
                }
            }
            
            // Copy UV planes safely
            val uPlane = planes[1]
            val vPlane = planes[2]
            val uBuffer = uPlane.buffer.duplicate()
            val vBuffer = vPlane.buffer.duplicate()
            uBuffer.rewind()
            vBuffer.rewind()
            
            val uvRowStride = uPlane.rowStride
            val uvPixelStride = uPlane.pixelStride
            val uvWidth = width / 2
            val uvHeight = height / 2
            
            for (row in 0 until uvHeight) {
                for (col in 0 until uvWidth) {
                    val uvIndex = row * uvRowStride + col * uvPixelStride
                    if (uvIndex < vBuffer.limit() && uvIndex < uBuffer.limit() && pos + 1 < nv21.size) {
                        nv21[pos++] = vBuffer.get(uvIndex)
                        nv21[pos++] = uBuffer.get(uvIndex)
                    }
                }
            }
            
            // Convert to JPEG
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val outputStream = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, width, height), 85, outputStream)
            
            return outputStream.toByteArray()
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Alternative YUV conversion error", e)
            return null
        }
    }

    private fun yuv420ToJpeg(image: Image): ByteArray? {
        try {
            Log.d("ARCoreDepth", "Converting YUV420 to JPEG: ${image.width}x${image.height}, format=${image.format}")
            
            val planes = image.planes
            if (planes.size < 3) {
                Log.e("ARCoreDepth", "Invalid plane count: ${planes.size}")
                return null
            }
            
            val yPlane = planes[0]
            val uPlane = planes[1]
            val vPlane = planes[2]
            
            val yBuffer: ByteBuffer = yPlane.buffer
            val uBuffer: ByteBuffer = uPlane.buffer
            val vBuffer: ByteBuffer = vPlane.buffer
            
            // Reset buffer positions
            yBuffer.rewind()
            uBuffer.rewind()
            vBuffer.rewind()
            
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            
            Log.d("ARCoreDepth", "Buffer sizes - Y: $ySize, U: $uSize, V: $vSize")
            
            val nv21 = ByteArray(ySize + (image.width * image.height / 2))
            
            // Copy Y plane
            yBuffer.get(nv21, 0, ySize)
            
            // Convert UV to NV21 format (VU interleaved)
            val uvPixelStride: Int = uPlane.pixelStride
            val uvRowStride: Int = uPlane.rowStride
            
            Log.d("ARCoreDepth", "UV pixel stride: $uvPixelStride, row stride: $uvRowStride")
            
            if (uvPixelStride == 1) {
                // Already tightly packed - copy directly but swap U and V
                val uvStart = ySize
                val uvLen = image.width * image.height / 4
                
                // Interleave V and U
                for (i in 0 until uvLen) {
                    nv21[uvStart + i * 2] = vBuffer.get(i)
                    nv21[uvStart + i * 2 + 1] = uBuffer.get(i)
                }
            } else if (uvPixelStride == 2) {
                // Semi-planar format - already interleaved, just need to copy
                val uvStart = ySize
                var pos = uvStart
                
                for (row in 0 until image.height / 2) {
                    for (col in 0 until image.width / 2) {
                        val uvIndex = row * uvRowStride + col * uvPixelStride
                        if (pos + 1 < nv21.size && uvIndex < vSize && uvIndex < uSize) {
                            nv21[pos++] = vBuffer.get(uvIndex)
                            nv21[pos++] = uBuffer.get(uvIndex)
                        }
                    }
                }
            } else {
                Log.w("ARCoreDepth", "Unusual UV pixel stride: $uvPixelStride, attempting conversion")
                // General case - sample based on stride
                val uvStart = ySize
                var pos = uvStart
                
                for (row in 0 until image.height / 2) {
                    for (col in 0 until image.width / 2) {
                        val uvIndex = row * uvRowStride + col * uvPixelStride
                        if (pos + 1 < nv21.size && uvIndex < vSize && uvIndex < uSize) {
                            nv21[pos++] = vBuffer.get(uvIndex)
                            nv21[pos++] = uBuffer.get(uvIndex)
                        }
                    }
                }
            }
            
            Log.d("ARCoreDepth", "NV21 array created: ${nv21.size} bytes")
            
            // Convert NV21 to JPEG
            val yuvImage = YuvImage(
                nv21,
                ImageFormat.NV21,
                image.width,
                image.height,
                null
            )
            
            val outputStream = ByteArrayOutputStream()
            val compressed = yuvImage.compressToJpeg(
                Rect(0, 0, image.width, image.height),
                90, // Simple quality
                outputStream
            )
            
            if (!compressed) {
                Log.e("ARCoreDepth", "JPEG compression failed")
                return null
            }
            
            val result = outputStream.toByteArray()
            Log.d("ARCoreDepth", "JPEG created: ${result.size} bytes")
            return result
            
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "YUV to JPEG conversion error", e)
            e.printStackTrace()
            return null
        }
    }

    private fun rotateJpeg(jpegData: ByteArray, degrees: Int): ByteArray {
        return try {
            // Decode JPEG to Bitmap
            val bitmap = BitmapFactory.decodeByteArray(jpegData, 0, jpegData.size)
            
            // Create rotation matrix
            val matrix = android.graphics.Matrix()
            matrix.postRotate(degrees.toFloat())
            
            // Rotate bitmap
            val rotatedBitmap = Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
            )
            
            // Encode back to JPEG
            val outputStream = ByteArrayOutputStream()
            rotatedBitmap.compress(Bitmap.CompressFormat.JPEG, 90, outputStream)
            val rotatedBytes = outputStream.toByteArray()
            
            // Clean up
            bitmap.recycle()
            rotatedBitmap.recycle()
            
            Log.d("ARCoreDepth", "Rotated image ${degrees}°: ${bitmap.width}x${bitmap.height} -> ${rotatedBitmap.width}x${rotatedBitmap.height}")
            rotatedBytes
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Failed to rotate image", e)
            jpegData // Return original on error
        }
    }

    private fun emitDepth(distanceMeters: Double, nearestMeters: Double, mode: String) {
        val now = System.currentTimeMillis()
        if (now - lastEmitMs < minEmitIntervalMs) return
        lastEmitMs = now
        val map = Arguments.createMap()
        map.putDouble("distanceMeters", distanceMeters)
        if (nearestMeters > 0) map.putDouble("nearestMeters", nearestMeters)
        val near = (nearestMeters > 0 && nearestMeters <= nearThresholdMeters) || (distanceMeters > 0 && distanceMeters <= nearThresholdMeters)
        val urgent = (nearestMeters > 0 && nearestMeters <= urgentThresholdMeters) || (distanceMeters > 0 && distanceMeters <= urgentThresholdMeters)
        map.putBoolean("near", near)
        map.putBoolean("urgent", urgent)
        map.putString("mode", mode)
        try {
            reactApplicationContext
                .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit("DepthUpdate", map)
        } catch (e: Exception) {
            Log.e("ARCoreDepth", "Emit error", e)
        }
    }
}
