# NavEcho - Real-Time Distance Tracking for Android

NavEcho is an Android accessibility application that uses **Google ARCore** and **Camera2 API** to provide real-time distance tracking with progressive haptic feedback. The app calculates distances to objects in front of the device and provides vibration patterns that increase in intensity as users approach obstacles.

> **Note**: This project currently supports **Android only**. iOS development has not been implemented.

## 🎯 Overview

NavEcho helps users navigate their environment by:
- **Real-time Distance Calculation**: Uses ARCore depth sensing or Camera2 autofocus fallback
- **Progressive Haptic Feedback**: 6 vibration patterns triggered at different distance thresholds (4m to <1m)
- **Voice Announcements**: Text-to-speech distance updates for accessibility
- **High Performance**: 20Hz depth sampling (50ms intervals) with temporal smoothing

## 🛠️ Technology Stack

### Core Technologies

- **React Native 0.76.6**: Cross-platform mobile framework
- **Google ARCore 1.48.0**: Primary depth sensing technology
- **Camera2 API**: Fallback distance calculation using autofocus
- **Kotlin**: Performance-critical native modules
- **TypeScript**: Type-safe React component development

### Key Native Modules

- **ARCoreDepthModule.kt** (736 lines): Core depth sensing engine
- **React Native TTS**: Voice feedback for accessibility
- **Vibration API**: Progressive haptic patterns

## 📐 How Distance Calculation Works

### Method 1: Google ARCore Depth API (Primary)

ARCore is **NOT just LiDAR** – it's a comprehensive augmented reality platform that supports multiple depth-sensing technologies:

#### Supported Depth Technologies
1. **Time-of-Flight (ToF) Sensors**: Direct infrared distance measurement (most accurate)
2. **Stereo Cameras**: Depth from disparity between two camera views
3. **Structured Light**: Projects patterns to calculate depth
4. **Depth-from-Motion**: Uses device movement to triangulate distances
5. **Multi-sensor Fusion**: Combines IMU, camera, and depth data

#### ARCore Implementation Details

\`\`\`kotlin
// From ARCoreDepthModule.kt
fun startDepthSampler() {
    // Sample at 50ms intervals (20Hz)
    val depthImage = frame.acquireDepthImage16Bits()
    
    // Define 5x5 Region of Interest (center of frame)
    val roi = calculateCenterROI(depthImage)
    
    // Extract depth values and apply median filter
    val depthValues = extractDepthValues(roi)
    val medianDepth = calculateMedian(depthValues)
    
    // Convert to meters and apply temporal smoothing
    val distanceMeters = medianDepth / 1000.0f
    smoothedDistance = 0.7f * smoothedDistance + 0.3f * distanceMeters
}
\`\`\`

**Key Features:**
- **5x5 ROI Median Filtering**: Reduces noise by sampling 25 center pixels
- **Temporal Smoothing**: Exponential moving average (70% old + 30% new)
- **High Frequency**: 20Hz sampling rate for responsive feedback

### Method 2: Camera2 Autofocus Fallback

When ARCore is unavailable, the app uses the Camera2 API's autofocus system:

\`\`\`kotlin
// Autofocus-based distance calculation
val focusDistance = result.get(CaptureResult.LENS_FOCUS_DISTANCE)
if (focusDistance != null && focusDistance > 0) {
    val distanceMeters = 1.0f / focusDistance  // Diopters to meters
    sendDistanceToJS(distanceMeters)
}
\`\`\`

**How It Works:**
- **Diopters**: Camera reports focus distance as optical power (1/meters)
- **Formula**: \`distance (m) = 1 / diopters\`
- **Example**: 0.5 diopters = 2 meters focus distance
- **Limitations**: Less accurate than ToF sensors, depends on lens calibration

### Performance Comparison

| Method | Accuracy | Range | Latency | Reliability |
|--------|----------|-------|---------|-------------|
| ARCore (ToF) | ±2-3cm | 0.2-8m | ~50ms | Excellent in good lighting |
| ARCore (Stereo) | ±5-10cm | 0.5-5m | ~50ms | Good, texture-dependent |
| Camera2 Autofocus | ±10-30cm | 0.3-3m | ~100ms | Moderate, lighting-dependent |

## 🔊 Progressive Vibration System

The app provides **6 distinct vibration patterns** that intensify as users approach obstacles:

| Distance Range | Pattern | Duration | Interval | Intensity |
|----------------|---------|----------|----------|-----------|
| **4.0m - 3.5m** | Slow pulse | 200ms | 2000ms (2s) | Very Light |
| **3.5m - 3.0m** | Regular pulse | 300ms | 1500ms (1.5s) | Light |
| **3.0m - 2.5m** | Medium pulse | 400ms | 1200ms | Moderate |
| **2.5m - 2.0m** | Fast pulse | 500ms | 1000ms (1s) | Noticeable |
| **2.0m - 1.5m** | Rapid pulse | 600ms | 800ms | Strong |
| **< 1.5m** | Urgent pulse | 700ms | 600ms | Very Strong |

### Implementation

\`\`\`typescript
// From App.tsx
if (distance >= 3.5 && distance <= 4.0) {
  Vibration.vibrate(200);
  vibrationInterval = 2000;
} else if (distance >= 3.0 && distance < 3.5) {
  Vibration.vibrate(300);
  vibrationInterval = 1500;
}
// ... (continues for all 6 ranges)
\`\`\`

**Design Rationale:**
- **Progressive Intensity**: Gradual increase helps users gauge distance changes
- **Non-intrusive**: Starts at 4m to give early warning without overwhelming
- **Urgent at Close Range**: Rapid vibrations below 1.5m provide clear danger signal

## 🚀 Getting Started

### Prerequisites

\`\`\`bash
# System requirements
- Node.js 18+ and npm
- Android Studio with SDK 34
- Physical Android device with ARCore support
- Java Development Kit (JDK) 17

# Verify ARCore device support
https://developers.google.com/ar/devices
\`\`\`

### Installation

\`\`\`bash
# 1. Clone and install dependencies
git clone <repository-url>
cd NavEcho
npm install

# 2. Verify Android setup
cd android
./gradlew clean

# 3. Connect Android device via USB (enable USB debugging)
adb devices

# 4. Run on device
cd ..
npx react-native run-android
\`\`\`

### First Run

1. **Grant Permissions**: Camera access required for depth sensing
2. **ARCore Installation**: Device will prompt to install/update ARCore if needed
3. **Start Tracking**: Tap "Start AR" button to begin distance tracking
4. **Test Vibrations**: Move device toward/away from objects to feel progressive patterns

## 🏗️ Project Structure

\`\`\`
NavEcho/
├── android/
│   └── app/src/main/java/com/navecho/
│       └── ARCoreDepthModule.kt        # Native depth sensing (736 lines)
├── src/
│   └── ARCoreDepth.ts                   # TypeScript bridge interface
├── App.tsx                              # Main UI component (316 lines)
├── package.json                         # Dependencies
└── README.md                            # This file
\`\`\`

### Key Files

#### ARCoreDepthModule.kt
- ARCore session initialization and configuration
- Depth image acquisition and processing
- 5x5 ROI median filtering
- Camera2 autofocus fallback system
- Image rotation and byte caching
- JavaScript bridge for real-time updates

#### App.tsx
- React Native UI with distance display
- Progressive vibration logic (6 patterns)
- TTS voice announcements
- AR session lifecycle management
- DeviceEventEmitter for native depth events

## 🔧 Troubleshooting

### ARCore Issues

**Problem**: "ARCore not supported on this device"
- **Solution**: Check device compatibility at https://developers.google.com/ar/devices
- **Fallback**: App automatically uses Camera2 autofocus instead

**Problem**: Depth values show as 0.0m constantly
- **Solution**: 
  - Ensure good lighting conditions
  - Point camera at textured surfaces (ARCore stereo needs features)
  - Try ToF-enabled device for better performance

### Build Errors

**Problem**: "SDK location not found"
\`\`\`bash
# Create local.properties in android/ directory
sdk.dir=/Users/YOUR_USERNAME/Library/Android/sdk
\`\`\`

**Problem**: Metro bundler conflicts
\`\`\`bash
# Clear caches and rebuild
cd android
./gradlew clean
cd ..
rm -rf node_modules/.cache
npx react-native start --reset-cache
\`\`\`

### Performance Issues

**Problem**: Laggy distance updates
- **Check**: Reduce debug logging in ARCoreDepthModule.kt
- **Check**: Close background apps (depth processing is CPU-intensive)
- **Optimize**: Increase sampling interval from 50ms to 100ms if needed

## 📊 Technical Deep Dive

### Depth Processing Pipeline

\`\`\`
1. ARCore Frame Capture (20Hz)
   ↓
2. Acquire Depth16Bits Image (16-bit depth buffer)
   ↓
3. Extract 5x5 Center ROI (25 pixels)
   ↓
4. Convert to Depth Values (millimeters)
   ↓
5. Calculate Median (noise reduction)
   ↓
6. Temporal Smoothing (exponential average)
   ↓
7. Send to React Native via DeviceEventEmitter
   ↓
8. Trigger Vibration + Voice Feedback
\`\`\`

### Camera2 Fallback Pipeline

\`\`\`
1. Camera2 CaptureSession Start
   ↓
2. Continuous Autofocus Enabled
   ↓
3. Read LENS_FOCUS_DISTANCE from CaptureResult
   ↓
4. Convert Diopters → Meters (1/diopters)
   ↓
5. Send to React Native
\`\`\`

### Memory Management

- **Image Byte Caching**: JPEG bytes extracted immediately to prevent "Image is already closed" errors
- **Image Lifecycle**: All acquired images closed within same frame cycle
- **Depth Buffer**: 16-bit depth images released after processing

## 🔬 Algorithm Details

### Median Filter (5x5 ROI)

\`\`\`kotlin
fun calculateMedian(values: FloatArray): Float {
    values.sort()
    return when {
        values.isEmpty() -> 0f
        values.size % 2 == 0 -> {
            (values[values.size/2 - 1] + values[values.size/2]) / 2f
        }
        else -> values[values.size / 2]
    }
}
\`\`\`

**Why Median?**
- Robust to outliers (salt-and-pepper noise)
- Preserves edges better than mean
- Computationally efficient for 25 samples

### Temporal Smoothing

\`\`\`kotlin
smoothedDistance = 0.7f * previousDistance + 0.3f * currentDistance
\`\`\`

**Exponential Moving Average Benefits:**
- Reduces jitter from sensor noise
- Maintains responsiveness (30% new data)
- Prevents sudden jumps in readings

## 📱 Device Requirements

### Minimum Requirements
- **OS**: Android 7.0 (API 24) or higher
- **ARCore**: Version 1.0+ (automatically downloaded)
- **Camera**: Autofocus support
- **RAM**: 2GB minimum

### Recommended Hardware
- **Depth Sensor**: ToF camera (Samsung Galaxy S20+, Google Pixel 4+)
- **RAM**: 4GB or higher
- **Processor**: Snapdragon 700 series or better

### Tested Devices
- ✅ Samsung Galaxy S20+ (ToF sensor)
- ✅ Google Pixel 5 (Stereo depth)
- ✅ OnePlus 8 Pro (Camera2 fallback)

## 🎓 Educational Notes

### Why ARCore Instead of Raw Camera?

1. **Multi-sensor Fusion**: Combines camera, IMU, depth sensors
2. **SLAM Technology**: Simultaneous Localization and Mapping
3. **Calibration**: Pre-calibrated depth algorithms
4. **Performance**: GPU-accelerated depth estimation
5. **Reliability**: Robust to lighting/motion changes

### Why 50ms Sampling Rate?

- **Perceptual Latency**: Humans perceive delays >100ms
- **Vibration Response**: Haptic feedback needs <100ms latency
- **CPU Balance**: Higher rates cause thermal throttling
- **Battery Life**: 20Hz provides good balance

## 📄 License

This project is developed for accessibility purposes. All code is provided as-is for educational and assistive technology development.

## 🤝 Contributing

This is a presentation/demonstration project. For production deployment, consider:
- iOS ARKit implementation for cross-platform support
- Cloud-based depth model training
- Multi-object tracking
- Outdoor navigation features

## 📧 Support

For technical questions about the implementation, refer to:
- [ARCore Developer Guide](https://developers.google.com/ar/develop)
- [React Native Documentation](https://reactnative.dev/docs/getting-started)
- [Camera2 API Reference](https://developer.android.com/reference/android/hardware/camera2/package-summary)