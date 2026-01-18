import { NativeModules } from 'react-native';

interface ARCoreDepthInterface {
startSession(): Promise<string>;
  stopSession(): Promise<string>;
  getCurrentDepth(): Promise<number>;
}

export default NativeModules.ARCoreDepth as ARCoreDepthInterface;
