import { NativeModules } from 'react-native';

/** Native sensing module (android/.../ARCoreDepthModule.kt). Results arrive as events. */
interface ARCoreDepthInterface {
  /** Resolves with "ARCore depth" or "Camera2 focus distance" depending on the mode in use. */
  startSession(): Promise<string>;
  stopSession(): Promise<string>;
  /** Latest filtered distance straight ahead in meters, or -1 if unknown. */
  getCurrentDepth(): Promise<number>;
}

/** "DepthUpdate" event, up to 20 times per second. */
export interface DepthUpdate {
  distanceMeters: number;
  nearestMeters?: number;
  mode: 'ARCore' | 'Camera2';
}

/** One object from YOLOv8. Box values are 0..1 in the upright (portrait) camera image. */
export interface DetectedObject {
  label: string;
  confidence: number;
  /** Distance to this object from ARCore depth, or -1 when not measured. */
  distanceMeters: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
}

/** "ObjectsDetected" event, about 3 times per second. */
export interface ObjectsDetected {
  objects: DetectedObject[];
  /** The object in the middle of the view, if there is one. */
  aheadLabel?: string;
  aheadConfidence?: number;
  aheadDistanceMeters?: number;
}

export default NativeModules.ARCoreDepth as ARCoreDepthInterface;
