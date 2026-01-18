package com.navecho

import android.util.Log
import com.facebook.react.bridge.*
import com.facebook.react.modules.core.DeviceEventManagerModule

class YoloModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {
    
    private var detector: YoloObjectDetector? = null
    private var isInitialized = false
    
    companion object {
        private const val TAG = "YoloModule"
    }

    override fun getName(): String {
        return "YoloDetection"
    }

    @ReactMethod
    fun initialize(promise: Promise) {
        try {
            Log.d(TAG, "Initializing YOLO detector...")
            detector = YoloObjectDetector(reactApplicationContext)
            isInitialized = detector?.initialize() ?: false
            
            if (isInitialized) {
                promise.resolve("YOLO model initialized successfully")
            } else {
                promise.reject("INIT_ERROR", "Failed to initialize YOLO model")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing YOLO", e)
            promise.reject("INIT_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun detectObjects(base64Image: String, width: Int, height: Int, promise: Promise) {
        try {
            if (!isInitialized || detector == null) {
                promise.reject("NOT_INITIALIZED", "YOLO detector not initialized")
                return
            }

            // Decode base64 image
            val imageData = android.util.Base64.decode(base64Image, android.util.Base64.DEFAULT)
            
            // Detect objects
            val detections = detector?.detectObjects(imageData, width, height) ?: emptyList()
            
            // Convert to writable array
            val result = detector?.convertDetectionsToWritableArray(detections)
            
            promise.resolve(result)
            
            // Also emit event for real-time updates
            sendEvent("ObjectsDetected", result)
            
        } catch (e: Exception) {
            Log.e(TAG, "Error detecting objects", e)
            promise.reject("DETECTION_ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun release(promise: Promise) {
        try {
            detector?.release()
            detector = null
            isInitialized = false
            promise.resolve("YOLO detector released")
        } catch (e: Exception) {
            promise.reject("RELEASE_ERROR", e.message, e)
        }
    }

    private fun sendEvent(eventName: String, params: WritableArray?) {
        reactApplicationContext
            .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
            .emit(eventName, params)
    }

    @ReactMethod
    fun addListener(eventName: String) {
        // Required for RN built-in Event Emitter Calls
    }

    @ReactMethod
    fun removeListeners(count: Int) {
        // Required for RN built-in Event Emitter Calls
    }
}
