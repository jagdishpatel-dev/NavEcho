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
  const pollIntervalRef = React.useRef<ReturnType<typeof setInterval> | null>(null);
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
        }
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
        depthListenerRef.current = DeviceEventEmitter.addListener('DepthUpdate', (event: any) => {
          const dist = typeof event?.nearestMeters === 'number'
            ? event.nearestMeters
            : (typeof event?.distanceMeters === 'number' ? event.distanceMeters : -1);
          const mode = event?.mode || 'Unknown';
          const isNear = !!event?.near;
          const isUrgent = !!event?.urgent;
          setStatus(mode === 'ARCore' ? 'ARCore ready' : mode === 'Approx' ? 'Camera approx' : result);
          setDistance(dist);

          const now = Date.now();
          if (isUrgent && now - lastVibrateRef.current > 400) {
            Vibration.vibrate(400);
            lastVibrateRef.current = now;
          } else if (isNear && now - lastVibrateRef.current > 250) {
            Vibration.vibrate(200);
            lastVibrateRef.current = now;
          }
        });
      }
      
    } catch (error) {
      const errorMessage = error instanceof Error ? error.message : 'Failed to start ARCore';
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

      <View style={styles.distanceCard}>
        <Text style={styles.distanceLabel}>Distance Ahead</Text>
        <Text style={styles.distanceValue}>
          {distance > 0 ? `${distance.toFixed(2)}m` : '--'}
        </Text>
        {distance > 0 && distance < 2 && (
          <Text style={styles.warning}>⚠️ OBSTACLE DETECTED</Text>
        )}
      </View>

      <TouchableOpacity
        style={[styles.button, isActive && styles.buttonStop]}
        onPress={isActive ? stopAR : startAR}>
        <Text style={styles.buttonText}>
          {isActive ? 'Stop Navigation' : 'Start AR Navigation'}
        </Text>
      </TouchableOpacity>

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
  distanceCard: {
    backgroundColor: '#0f3460',
    padding: 30,
    borderRadius: 15,
    alignItems: 'center',
    marginBottom: 30,
  },
  distanceLabel: {
    color: '#aaa',
    fontSize: 16,
    marginBottom: 10,
  },
  distanceValue: {
    color: '#16c79a',
    fontSize: 64,
    fontWeight: 'bold',
  },
  warning: {
    color: '#ff6b6b',
    fontSize: 18,
    fontWeight: 'bold',
    marginTop: 15,
  },
  button: {
    backgroundColor: '#16c79a',
    padding: 20,
    borderRadius: 10,
    alignItems: 'center',
    marginBottom: 20,
  },
  buttonStop: {
    backgroundColor: '#ff6b6b',
  },
  buttonText: {
    color: '#fff',
    fontSize: 18,
    fontWeight: 'bold',
  },
  instructions: {
    color: '#888',
    textAlign: 'center',
    fontSize: 14,
    lineHeight: 20,
  },
});
