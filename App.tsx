import React, { useState, useEffect } from 'react';
import {
  View,
  Text,
  TouchableOpacity,
  StyleSheet,
  Alert,
  Vibration,
  PermissionsAndroid,
  DeviceEventEmitter,
} from 'react-native';
import ARCoreDepth from './src/ARCoreDepth';

export default function App() {
  const [isActive, setIsActive] = useState(false);
  const [distance, setDistance] = useState(-1);
  const [status, setStatus] = useState('Ready');
  const pollIntervalRef = React.useRef<ReturnType<typeof setInterval> | null>(
    null,
  );
  const depthListenerRef = React.useRef<any>(null);
  const lastVibrateRef = React.useRef<number>(0);

  useEffect(() => {
    requestCameraPermission();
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

  const requestCameraPermission = async () => {
    try {
      const granted = await PermissionsAndroid.request(
        PermissionsAndroid.PERMISSIONS.CAMERA,
        {
          title: 'NavEcho Camera Permission',
          message: 'NavEcho needs camera for AR distance detection',
          buttonPositive: 'OK',
        },
      );
      if (granted !== PermissionsAndroid.RESULTS.GRANTED) {
        Alert.alert('Error', 'Camera permission required');
      }
    } catch (err) {
      console.warn(err);
    }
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

            // Vibrate when distance is below 2.5 meters
            const now = Date.now();
            if (dist > 0 && dist < 2.5) {
              // Throttle vibration to avoid constant vibration (every 500ms max)
              if (now - lastVibrateRef.current > 500) {
                // Intense vibration pattern: [vibrate, pause, vibrate, pause, ...]
                // Closer distance = more intense vibration
                if (dist < 1.0) {
                  // Very close: rapid pattern
                  Vibration.vibrate([0, 200, 100, 200, 100, 200]);
                } else if (dist < 1.5) {
                  // Close: medium pattern
                  Vibration.vibrate([0, 300, 150, 300]);
                } else {
                  // Warning zone (1.5 - 2.5m): single long vibration
                  Vibration.vibrate(400);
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
      console.log('ARCore session stopped');
    } catch (error) {
      console.error('Stop AR error:', error);
    }
  };

  return (
    <View style={styles.container}>
      <Text style={styles.title}>NavEcho AR Navigation</Text>

      <View style={styles.statusCard}>
        <Text style={styles.statusLabel}>Status:</Text>
        <Text style={styles.statusText}>{status}</Text>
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
        {distance > 0 && distance < 2.5 && (
          <Text style={styles.warning}>⚠️ OBSTACLE DETECTED</Text>
        )}
      </View>

      <Text style={styles.instructions}>
        {isActive
          ? 'Point camera forward. Distance updates in real-time.'
          : 'Tap Start to begin AR distance detection'}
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
    fontSize: 22,
    fontWeight: 'bold',
  },
  distanceCard: {
    backgroundColor: '#0f3460',
    padding: 16,
    borderRadius: 12,
    alignItems: 'center',
    marginBottom: 20,
  },
  distanceLabel: {
    color: '#aaa',
    fontSize: 14,
    marginBottom: 8,
  },
  distanceValue: {
    color: '#16c79a',
    fontSize: 40,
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
  },
});
