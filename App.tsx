import React, { useState, useEffect, useRef } from 'react';
import {
  View,
  Text,
  TouchableOpacity,
  StyleSheet,
  Alert,
  Vibration,
  PermissionsAndroid,
  DeviceEventEmitter,
  Platform,
} from 'react-native';
import Tts from 'react-native-tts';
import ARCoreDepth from './src/ARCoreDepth';

export default function App() {
  const [isActive, setIsActive] = useState(false);
  const [distance, setDistance] = useState(-1);
  const [status, setStatus] = useState('Ready');
  const [detectionMode, setDetectionMode] = useState<'ARCore' | 'Camera2' | 'Unknown'>('Unknown');
  
  const pollIntervalRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const depthListenerRef = useRef<any>(null);
  const lastVibrateRef = useRef<number>(0);

  useEffect(() => {
    requestAllPermissions();
  }, []);

  useEffect(() => {
    return () => {
      // Cleanup on unmount
      if (pollIntervalRef.current) {
        clearInterval(pollIntervalRef.current);
      }
      if (depthListenerRef.current) {
        depthListenerRef.current.remove();
        depthListenerRef.current = null;
      }
    };
  }, []);

  const requestAllPermissions = async () => {
    try {
      if (Platform.OS === 'android') {
        const granted = await PermissionsAndroid.request(
          PermissionsAndroid.PERMISSIONS.CAMERA
        );
        
        if (granted !== PermissionsAndroid.RESULTS.GRANTED) {
          Alert.alert(
            'Permissions Required',
            'Camera permission is required for this app.',
            [{ text: 'OK' }]
          );
        } else {
          console.log('Camera permission granted');
        }
      }
    } catch (err) {
      console.error('Permission request error:', err);
      Alert.alert('Permission Error', 'Failed to request camera permission.');
    }
  };

  const speak = (text: string) => {
    Tts.speak(text);
  };

  const startAR = async () => {
    try {
      console.log('Starting ARCore session...');

      if (!ARCoreDepth) {
        throw new Error('ARCoreDepth module not available');
      }

      const result = await ARCoreDepth.startSession();
      console.log('ARCore session started:', result);

      setStatus(result);
      setIsActive(true);
      
      // Detect which mode is active
      if (result.toLowerCase().includes('approx') || result.toLowerCase().includes('camera')) {
        setDetectionMode('Camera2');
      } else if (result.toLowerCase().includes('arcore') || result.toLowerCase().includes('depth')) {
        setDetectionMode('ARCore');
      }

      // Announce navigation started
      speak('Distance tracking started');

      // Immediate first read for snappier UX
      try {
        const first = await ARCoreDepth.getCurrentDepth();
        console.log('Initial distance:', first);
        setDistance(first);
      } catch (e) {
        console.error('Initial depth read error:', e);
      }

      // Start polling every 1 second
      if (pollIntervalRef.current) {
        clearInterval(pollIntervalRef.current);
      }

      // Subscribe to native push events for immediate updates
      if (!depthListenerRef.current) {
        depthListenerRef.current = DeviceEventEmitter.addListener(
          'DepthUpdate',
          (event: any) => {
            let dist = -1;
            if (typeof event?.nearestMeters === 'number') {
              dist = event.nearestMeters;
            } else if (typeof event?.distanceMeters === 'number') {
              dist = event.distanceMeters;
            }

            const mode = event?.mode || 'Unknown';
            const isNear = !!event?.near;
            const isUrgent = !!event?.urgent;

            let nextStatus: string = result;
            if (mode === 'ARCore') {
              nextStatus = 'ARCore ready';
            } else if (mode === 'Approx') {
              nextStatus = 'Camera approx';
            }
            setStatus(nextStatus);
            setDistance(dist);

            // Vibration starts at 4m and increases as you get closer
            const now = Date.now();
            if (dist > 0 && dist <= 4.0) {
              // Throttle vibration (every 100ms for smooth feedback)
              if (now - lastVibrateRef.current > 100) {
                if (dist <= 1.0) {
                  // Extremely close: rapid intense vibration
                  Vibration.vibrate([0, 100, 50, 100, 50, 100, 50, 100]);
                } else if (dist <= 1.5) {
                  // Very close: strong pattern
                  Vibration.vibrate([0, 150, 75, 150, 75, 150]);
                } else if (dist <= 2.0) {
                  // Close: medium pattern
                  Vibration.vibrate([0, 200, 100, 200]);
                } else if (dist <= 2.5) {
                  // Moderate distance: lighter pattern
                  Vibration.vibrate([0, 250, 150]);
                } else if (dist <= 3.0) {
                  // Getting close: gentle pattern
                  Vibration.vibrate([0, 300]);
                } else {
                  // Far warning (3.0 - 4.0m): very light vibration
                  Vibration.vibrate(200);
                }
                lastVibrateRef.current = now;
              }
            }
          },
        );
      }
    } catch (error) {
      const errorMessage =
        error instanceof Error ? error.message : 'Failed to start ARCore';
      console.error('Start AR error:', error);
      Alert.alert('Error', errorMessage || 'Failed to start ARCore');
      setStatus('Error: ' + errorMessage);
    }
  };

  const stopAR = async () => {
    try {
      console.log('Stopping ARCore session...');

      // Clear polling interval
      if (pollIntervalRef.current) {
        clearInterval(pollIntervalRef.current);
        pollIntervalRef.current = null;
      }
      // Remove native listener
      if (depthListenerRef.current) {
        depthListenerRef.current.remove();
        depthListenerRef.current = null;
      }

      await ARCoreDepth.stopSession();
      setIsActive(false);
      setDistance(-1);
      setStatus('Stopped');
      speak('Distance tracking stopped');
      console.log('ARCore session stopped');
    } catch (error) {
      console.error('Stop AR error:', error);
    }
  };

  return (
    <View style={styles.container}>
      <Text style={styles.title}>NavEcho Distance Tracker</Text>

      <View style={styles.statusCard}>
        <Text style={styles.statusLabel}>Status:</Text>
        <Text style={styles.statusText}>{status}</Text>
        {detectionMode !== 'Unknown' && (
          <Text style={styles.modeIndicator}>
            {detectionMode === 'ARCore' ? '📱 ARCore Mode' : '📷 Camera Fallback'}
          </Text>
        )}
      </View>

      <TouchableOpacity
        style={[styles.button, isActive && styles.buttonStop]}
        onPress={isActive ? stopAR : startAR}
      >
        <Text style={styles.buttonText}>{isActive ? 'Stop' : 'Start'}</Text>
      </TouchableOpacity>

      <View style={styles.distanceCard}>
        <Text style={styles.distanceLabel}>Distance Ahead</Text>
        <Text style={styles.distanceValue}>
          {distance > 0 ? `${distance.toFixed(2)}m` : '--'}
        </Text>
        {distance > 0 && distance <= 4.0 && (
          <Text style={styles.warning}>⚠️ APPROACHING OBJECT - {distance.toFixed(1)}m</Text>
        )}
      </View>

      <Text style={styles.instructions}>
        {isActive
          ? 'Real-time distance measurement active'
          : 'Tap Start to begin distance tracking'}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: '#1a1a2e',
    padding: 20,
    justifyContent: 'center',
  },
  title: {
    fontSize: 32,
    fontWeight: 'bold',
    color: '#16c79a',
    textAlign: 'center',
    marginBottom: 40,
  },
  statusCard: {
    backgroundColor: '#16213e',
    padding: 15,
    borderRadius: 10,
    marginBottom: 20,
  },
  statusLabel: {
    color: '#999',
    fontSize: 14,
  },
  statusText: {
    color: '#fff',
    fontSize: 18,
    fontWeight: '600',
    marginTop: 5,
  },
  modeIndicator: {
    color: '#ffa500',
    fontSize: 12,
    marginTop: 5,
    fontStyle: 'italic',
  },
  button: {
    backgroundColor: '#ff3b30',
    width: 200,
    height: 200,
    borderRadius: 100,
    alignItems: 'center',
    justifyContent: 'center',
    alignSelf: 'center',
    marginVertical: 30,
  },
  buttonStop: {
    backgroundColor: '#c9403a',
  },
  buttonText: {
    color: '#fff',
    fontSize: 18,
    fontWeight: 'bold',
  },
  distanceCard: {
    backgroundColor: '#0f3460',
    padding: 12,
    borderRadius: 12,
    alignItems: 'center',
    marginBottom: 15,
  },
  distanceLabel: {
    color: '#aaa',
    fontSize: 12,
    marginBottom: 4,
  },
  distanceValue: {
    color: '#16c79a',
    fontSize: 28,
    fontWeight: 'bold',
  },
  warning: {
    color: '#ff6b6b',
    fontSize: 16,
    fontWeight: 'bold',
    marginTop: 12,
  },
  instructions: {
    color: '#888',
    textAlign: 'center',
    fontSize: 14,
    lineHeight: 20,
    marginBottom: 8,
  },
});
