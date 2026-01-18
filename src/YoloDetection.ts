import { NativeModules, NativeEventEmitter } from 'react-native';

export interface Detection {
  label: string;
  confidence: number;
  boundingBox: {
    left: number;
    top: number;
    right: number;
    bottom: number;
  };
  distance: number;
}

interface YoloDetectionInterface {
  initialize(): Promise<string>;
  detectObjects(base64Image: string, width: number, height: number): Promise<Detection[]>;
  release(): Promise<string>;
  addListener(eventName: string): void;
  removeListeners(count: number): void;
}

const YoloModule = NativeModules.YoloDetection as YoloDetectionInterface;

export const YoloEventEmitter = new NativeEventEmitter(NativeModules.YoloDetection);

export default YoloModule;
