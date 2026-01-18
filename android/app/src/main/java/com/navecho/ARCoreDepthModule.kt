package com.navecho
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.Promise
import com.google.ar.core.*
import com.google.ar.core.exceptions.*

class ARCoreDepthModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {

    private var session: Session? = null
    private var isRunning = false

    override fun getName(): String = "ARCoreDepth"

    @ReactMethod
    fun startSession(promise: Promise) {
        try {
            val context = reactApplicationContext
            val availability = ArCoreApk.getInstance().checkAvailability(context)
            if (availability != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
                promise.reject("AR_ERROR", "ARCore not supported: $availability")
                return
            }

            session = Session(context)
            val config = session!!.config.apply {
                depthMode = Config.DepthMode.AUTOMATIC
            }
            session!!.configure(config)

            isRunning = true
            promise.resolve("ARCore started - Depth ready")
        } catch (e: Exception) {
            promise.reject("START_ERROR", e.message ?: "Unknown error")
        }
    }

    @ReactMethod
    fun stopSession(promise: Promise) {
        try {
            session?.pause()
            session?.close()
            session = null
            isRunning = false
            promise.resolve("ARCore stopped")
        } catch (e: Exception) {
            promise.reject("STOP_ERROR", e.message)
        }
    }

    @ReactMethod
    fun getCurrentDepth(promise: Promise) {
        if (!isRunning || session == null) {
            promise.resolve(-1.0)
            return
        }

        try {
            val frame = session!!.update()
            val depthImage = frame.acquireDepthImage16Bits()
            val width = depthImage.width
            val height = depthImage.height
            val centerIndex = (width * height) / 2
            val depthMm = depthImage.getData()[centerIndex].toInt() / 10.0f
            depthImage.close()

            val distanceMeters = depthMm / 1000.0f
            promise.resolve(distanceMeters.toDouble())
        } catch (e: NotYetAvailableException) {
            promise.resolve(-1.0)
        } catch (e: Exception) {
            promise.resolve(-1.0)
        }
    }
}
