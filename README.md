# NavEcho

An Android accessibility prototype for people with low vision. It estimates how far away the obstacle
straight ahead is using only the phone's camera (no LiDAR), says what the object is, and warns with
six levels of vibration and short spoken messages. It is designed to work with the screen off.

Built with React Native (TypeScript for the screen) and Kotlin (all sensing).

## How it works

```
 camera ──► ARCore Depth API ──► median of center pixels ──► temporal filter ─┐
   │        (Camera2 autofocus if ARCore/depth is unavailable)                │ distance
   │                                                                          ▼
   └──► YUV → JPEG → upright bitmap ──► YOLOv8n (ONNX Runtime) ──► boxes ──► label + per-object distance
                                                                              │
                                      React Native events: DepthUpdate, ObjectsDetected
                                                                              ▼
                                           6-level vibration + sparse text-to-speech
```

### Distance

1. **ARCore Depth API (preferred).** Depth is estimated from motion, so a phone without a depth
   sensor still works, but only after the phone has moved a little, and plain white walls give weak
   results. Each frame the app takes the middle 5 x 5 pixels, then:
   - median of those 25 values (ignores bad pixels)
   - median of the last 5 frames (steadies the number)
   - if the nearest pixel is within 0.7 m, or 0.3 m closer than that median, it is reported at once
     so a sudden obstacle is not smoothed away
2. **Camera2 autofocus (fallback).** Used when ARCore or depth is not available, or if no depth
   arrives within 5 seconds. The lens reports its focus distance in diopters:

   `meters = 1 / diopters`   (0.5 diopters = 2 m, 0.25 = 4 m)

   Readings are smoothed with `smoothed = 0.7 * old + 0.3 * new`. This is a rough estimate. It is
   less accurate far away, because a small focus error becomes a large distance error.

### Object identification (YOLOv8 + ONNX)

`yolov8n.pt` is exported to ONNX by `convert_model.py` and bundled as an asset. At runtime
`YoloOnnxDetector.kt` runs it with ONNX Runtime about 3 times a second on a separate thread:

- letterbox the upright frame into 640 x 640, RGB, 0..1
- model output is `[1, 84, 8400]`: 4 box values + 80 COCO class scores per candidate
- keep scores >= 0.35, then per-class non-maximum suppression (IoU 0.45)

With ARCore depth, each box also gets a distance: the median depth of its center 40%, mapped from
the upright image back to the sensor image. The object "ahead" is the nearest one overlapping the
middle third of the view.

### Feedback

| Level | Distance | Vibration pulse | Pulse every |
|------:|----------|----------------:|------------:|
| 1 | 3.5 – 4.0 m | 60 ms | 1.8 s |
| 2 | 3.0 – 3.5 m | 100 ms | 1.4 s |
| 3 | 2.5 – 3.0 m | 150 ms | 1.1 s |
| 4 | 2.0 – 2.5 m | 220 ms | 0.8 s |
| 5 | 1.5 – 2.0 m | 320 ms | 0.55 s |
| 6 | under 1.5 m | 500 ms | 0.35 s |

Vibration follows the live reading. Speech is kept sparse: it only speaks when the level changes
(after two matching readings; level 6 speaks at once), when a different object is ahead, and when
the path clears. Messages look like "chair, 2.4 meters", "Careful. person, 1.7 meters",
"Stop. wall, 1.2 meters". At least 1.2 s passes between messages.

## Project layout

```
App.tsx                         screen: Start/Stop, live distance, accessibility labels
src/feedback.ts                 levels, vibration timing, speech rules (unit tested)
src/ARCoreDepth.ts              types for the native module and its events
android/.../ARCoreDepthModule.kt   ARCore session, Camera2 fallback, event emitting
android/.../YoloOnnxDetector.kt    ONNX Runtime wrapper (preprocess + run)
android/.../YoloPostProcessor.kt   letterbox, decode, NMS, "what is ahead" (unit tested)
android/.../DistanceMath.kt        median, filters, depth sampling, YUV conversion (unit tested)
android/app/src/main/assets/yolov8n.onnx   the model
convert_model.py                exports yolov8n.pt to ONNX
```

## Run it

Needs Node 20+, JDK 17, Android Studio (SDK 34+) and a physical Android phone. ARCore is optional.

```sh
npm install
npx react-native run-android
```

Tests:

```sh
npm test                                   # feedback levels, speech rules, app screen
cd android && ./gradlew testDebugUnitTest  # detector decoding, distance math, YUV conversion
```

## Limits

- Prototype. It has not been tested with blind or low-vision users, and distance accuracy has not
  been measured against a tape measure.
- Only the center of the view is measured, so obstacles to the side or below the camera are missed.
  It does not replace a cane or guide dog.
- Assumes the phone is held upright with a back camera sensor rotated 90 degrees (true for most
  phones). Lying flat or landscape will confuse the "ahead" logic.
- Autofocus distance is only approximate, and glass, mirrors, darkness and blank walls are hard for
  both ARCore and YOLO.
- YOLOv8n recognizes the 80 COCO classes only (person, chair, car, ...), not stairs or curbs.
- Android only.
