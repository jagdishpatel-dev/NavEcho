import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  DeviceEventEmitter,
  PermissionsAndroid,
  Platform,
  StyleSheet,
  Text,
  TouchableOpacity,
  Vibration,
  View,
} from 'react-native';
import Tts from 'react-native-tts';
import ARCoreDepth, { DepthUpdate, ObjectsDetected } from './src/ARCoreDepth';
import { FeedbackController, Level, levelForDistance } from './src/feedback';

/** How long a detected label is trusted after the last detection event. */
const LABEL_MAX_AGE_MS = 2000;

export default function App() {
  const [isActive, setIsActive] = useState(false);
  const [distance, setDistance] = useState(-1);
  const [level, setLevel] = useState<Level>(0);
  const [mode, setMode] = useState('');
  const [label, setLabel] = useState<string | null>(null);

  const ahead = useRef<{ label: string | null; at: number }>({ label: null, at: 0 });
  const subscriptions = useRef<{ remove: () => void }[]>([]);

  const feedback = useMemo(
    () =>
      new FeedbackController({
        vibrate: ms => Vibration.vibrate(ms),
        speak: text => {
          Tts.stop();
          Tts.speak(text);
        },
        now: () => Date.now(),
      }),
    [],
  );

  const removeSubscriptions = useCallback(() => {
    subscriptions.current.forEach(s => s.remove());
    subscriptions.current = [];
  }, []);

  useEffect(() => {
    requestCameraPermission();
    return () => {
      removeSubscriptions();
      Vibration.cancel();
    };
  }, [removeSubscriptions]);

  const requestCameraPermission = async () => {
    if (Platform.OS !== 'android') {
      return;
    }
    const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.CAMERA);
    if (result !== PermissionsAndroid.RESULTS.GRANTED) {
      Alert.alert('Camera needed', 'NavEcho measures distance with the camera. Please allow it in Settings.');
    }
  };

  const currentLabel = (): string | null => {
    const { label: l, at } = ahead.current;
    return l && Date.now() - at < LABEL_MAX_AGE_MS ? l : null;
  };

  const start = async () => {
    try {
      const started = await ARCoreDepth.startSession();
      setIsActive(true);
      setMode(started);
      Tts.speak('Navigation started');

      removeSubscriptions();
      subscriptions.current.push(
        DeviceEventEmitter.addListener('DepthUpdate', (event: DepthUpdate) => {
          const meters = event.distanceMeters;
          setDistance(meters);
          setMode(event.mode);
          setLevel(feedback.update(meters, currentLabel()));
        }),
        DeviceEventEmitter.addListener('ObjectsDetected', (event: ObjectsDetected) => {
          ahead.current = { label: event.aheadLabel ?? null, at: Date.now() };
          setLabel(event.aheadLabel ?? null);
        }),
      );
    } catch (error) {
      const message = error instanceof Error ? error.message : 'Could not start the camera';
      Alert.alert('Could not start', message);
    }
  };

  const stop = async () => {
    removeSubscriptions();
    Vibration.cancel();
    feedback.reset();
    try {
      await ARCoreDepth.stopSession();
    } finally {
      setIsActive(false);
      setDistance(-1);
      setLevel(0);
      setLabel(null);
      ahead.current = { label: null, at: 0 };
      Tts.speak('Navigation stopped');
    }
  };

  const distanceText = distance > 0 ? `${distance.toFixed(1)} meters` : 'no reading';
  const summary =
    distance > 0 && levelForDistance(distance) > 0
      ? `${label ? label + ', ' : ''}${distance.toFixed(1)} meters, level ${level} of 6`
      : 'Nothing within 4 meters';

  return (
    <View style={styles.container}>
      <Text style={styles.title} accessibilityRole="header">
        NavEcho
      </Text>

      <TouchableOpacity
        style={[styles.button, isActive && styles.buttonStop]}
        onPress={isActive ? stop : start}
        accessibilityRole="button"
        accessibilityLabel={isActive ? 'Stop navigation' : 'Start navigation'}>
        <Text style={styles.buttonText}>{isActive ? 'Stop' : 'Start'}</Text>
      </TouchableOpacity>

      <View style={styles.card} accessible accessibilityLiveRegion="polite" accessibilityLabel={summary}>
        <Text style={styles.cardLabel}>Ahead</Text>
        <Text style={styles.distance}>{distanceText}</Text>
        <Text style={styles.detail}>{label ? label : 'No object identified'}</Text>
        <Text style={styles.detail}>{level > 0 ? `Level ${level} of 6` : 'Clear'}</Text>
      </View>

      <Text style={styles.footer}>
        {isActive ? `Sensing with ${mode}. Screen can stay off.` : 'Tap Start, then hold the phone upright.'}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: '#101820', padding: 24, justifyContent: 'center' },
  title: { fontSize: 32, fontWeight: 'bold', color: '#16c79a', textAlign: 'center', marginBottom: 24 },
  button: {
    backgroundColor: '#1f8a5b',
    width: 220,
    height: 220,
    borderRadius: 110,
    alignItems: 'center',
    justifyContent: 'center',
    alignSelf: 'center',
    marginVertical: 24,
  },
  buttonStop: { backgroundColor: '#c0392b' },
  buttonText: { color: '#fff', fontSize: 28, fontWeight: 'bold' },
  card: { backgroundColor: '#1b2a38', padding: 16, borderRadius: 12, alignItems: 'center' },
  cardLabel: { color: '#9fb3c8', fontSize: 14 },
  distance: { color: '#fff', fontSize: 34, fontWeight: 'bold', marginVertical: 4 },
  detail: { color: '#d0dae5', fontSize: 18, marginTop: 2 },
  footer: { color: '#9fb3c8', textAlign: 'center', fontSize: 14, marginTop: 16 },
});
