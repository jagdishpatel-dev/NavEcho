import { NativeModules } from 'react-native';

const { MLKitVision } = NativeModules;

export interface BoundingBox {
  left: number;
  top: number;
  right: number;
  bottom: number;
}

export interface MLKitDetection {
  label: string;
  confidence: number;
  boundingBox: BoundingBox;
}

export default {
  detectObjects: (base64Image: string): Promise<MLKitDetection[]> =>
    MLKitVision.detectObjects(base64Image),
  release: (): Promise<boolean> =>
    MLKitVision.release(),
};
