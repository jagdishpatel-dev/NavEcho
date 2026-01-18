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
import Voice from '@react-native-voice/voice';
import Tts from 'react-native-tts';
import ARCoreDepth from './src/ARCoreDepth';
import YoloDetection, { Detection } from './src/YoloDetection';

export default function App() {
  const [isActive, setIsActive] = useState(false);
  const [distance, setDistance] = useState(-1);
  const [status, setStatus] = useState('Ready');
  const [detectedObjects, setDetectedObjects] = useState<Detection[]>([]);
  const [isListening, setIsListening] = useState(false);
  const [voiceCommand, setVoiceCommand] = useState('');
  const [detectionMode, setDetectionMode] = useState<'ARCore' | 'Camera2' | 'Unknown'>('Unknown');
  
  const pollIntervalRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const depthListenerRef = useRef<any>(null);
  const lastVibrateRef = useRef<number>(0);
  const detectionIntervalRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const lastAnnouncementRef = useRef<number>(0);

  useEffect(() => {
    requestAllPermissions();
    initializeVoice();
    initializeYolo();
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
      if (detectionIntervalRef.current) {
        clearInterval(detectionIntervalRef.current);
      }
      Voice.destroy().then(Voice.removeAllListeners);
      YoloDetection.release();
    };
  }, []);

  const requestAllPermissions = async () => {
    try {
      if (Platform.OS === 'android') {
        const granted = await PermissionsAndroid.requestMultiple([
          PermissionsAndroid.PERMISSIONS.CAMERA,
          PermissionsAndroid.PERMISSIONS.RECORD_AUDIO,
        ]);
        
        const cameraGranted = granted['android.permission.CAMERA'] === PermissionsAndroid.RESULTS.GRANTED;
        const audioGranted = granted['android.permission.RECORD_AUDIO'] === PermissionsAndroid.RESULTS.GRANTED;
        
        if (!cameraGranted || !audioGranted) {
          const missing = [];
          if (!cameraGranted) missing.push('Camera');
          if (!audioGranted) missing.push('Microphone');
          Alert.alert(
            'Permissions Required',
            `${missing.join(' and ')} permission${missing.length > 1 ? 's are' : ' is'} required for this app. Please grant permissions in Settings.`,
            [{ text: 'OK' }]
          );
        } else {
          console.log('All permissions granted successfully');
        }
      }
    } catch (err) {
      console.error('Permission request error:', err);
      Alert.alert('Permission Error', 'Failed to request permissions. Please enable Camera and Microphone in Settings.');
    }
  };

  const initializeVoice = async () => {
    try {
      // Check if Voice is available
      const available = await Voice.isAvailable();
      if (!available) {
        console.warn('Voice recognition not available on this device');
        return;
      }
      
      // Remove any existing listeners first
      Voice.removeAllListeners();
      
      Voice.onSpeechStart = () => {
        console.log('Speech started');
        setIsListening(true);
      };
      
      Voice.onSpeechEnd = () => {
        console.log('Speech ended');
        setIsListening(false);
      };
      
      Voice.onSpeechResults = (e) => {
        if (e.value && e.value.length > 0) {
          const command = e.value[0].toLowerCase();
          setVoiceCommand(command);
          handleVoiceCommand(command);
        }
      };
      
      Voice.onSpeechError = (e) => {
        console.error('Speech error:', e);
        setIsListening(false);
        // Don't show alert for every error, just log it
        if (e.error?.message && !e.error.message.includes('No speech')) {
          console.warn('Speech recognition issue:', e.error.message);
        }
      };
      
      console.log('Voice initialized successfully');
    } catch (error) {
      console.error('Voice initialization error:', error);
    }
  };

  const initializeYolo = async () => {
    try {
      const result = await YoloDetection.initialize();
      console.log('YOLO initialized:', result);
    } catch (error) {
      console.error('YOLO init error:', error);
    }
  };

  const handleVoiceCommand = async (command: string) => {
    console.log('Voice command:', command);
    
    if (!command.includes('hey nav') && !command.includes('hey nab')) {
      return;
    }

    if (command.includes('forward') || command.includes('ahead') || command.includes('front')) {
      describeForwardObjects();
    } else if (command.includes('chair')) {
      searchForObject('chair');
    } else if (command.includes('table')) {
      searchForObject('table');
    } else if (command.includes('person') || command.includes('people')) {
      searchForObject('person');
    } else if (command.includes('what') || command.includes('see')) {
      describeAllObjects();
    } else {
      speak('I can help you identify objects. Try saying: Hey Nav, what\'s there forward of me?');
    }
  };

  const describeForwardObjects = () => {
    if (detectedObjects.length === 0) {
      speak('I don\'t see any objects right now.');
      return;
    }

    const forwardObjects = detectedObjects.filter(obj => {
      const centerX = (obj.boundingBox.left + obj.boundingBox.right) / 2;
      const imageWidth = 640;
      return centerX > imageWidth / 3 && centerX < (imageWidth * 2) / 3;
    });

    if (forwardObjects.length === 0) {
      speak('No objects detected directly ahead.');
      return;
    }

    const topObject = forwardObjects[0];
    let description = `I see ${topObject.label}`;
    
    if (distance > 0 && distance < 10) {
      description += ` at approximately ${distance.toFixed(1)} meters ahead`;
    } else {
      description += ' ahead of you';
    }

    if (forwardObjects.length > 1) {
      const others = forwardObjects.slice(1, 3).map(o => o.label).join(', ');
      description += `. Also detected: ${others}`;
    }

    speak(description);
  };

  const announceForwardObjects = (detections: Detection[]) => {
    const now = Date.now();
    // Only announce every 10 seconds to avoid spam
    if (now - lastAnnouncementRef.current < 10000) {
      return;
    }
    lastAnnouncementRef.current = now;

    const forwardObjects = detections.filter(obj => {
      const centerX = (obj.boundingBox.left + obj.boundingBox.right) / 2;
      const imageWidth = 640;
      return centerX > imageWidth / 3 && centerX < (imageWidth * 2) / 3;
    });

    if (forwardObjects.length === 0) return;

    const topObject = forwardObjects[0];
    let announcement = `${topObject.label} detected ahead`;
    
    if (distance > 0 && distance < 10) {
      announcement += ` at ${distance.toFixed(1)} meters`;
    }
    
    announcement += '. Do you need assistance?';
    speak(announcement);
  };

  const searchForObject = (objectName: string) => {
    const foundObjects = detectedObjects.filter(obj => 
      obj.label.toLowerCase().includes(objectName.toLowerCase())
    );

    if (foundObjects.length === 0) {
      speak(`I don't see any ${objectName} right now.`);
      return;
    }

    const nearest = foundObjects[0];
    const direction = getDirection(nearest.boundingBox);
    
    let description = `Yes, I found ${foundObjects.length} ${objectName}${foundObjects.length > 1 ? 's' : ''}. `;
    description += `The nearest one is ${direction}`;
    
    if (distance > 0 && distance < 10) {
      description += ` at about ${distance.toFixed(1)} meters`;
    }

    speak(description);
  };

  const describeAllObjects = () => {
    if (detectedObjects.length === 0) {
      speak('I don\'t see any objects currently.');
      return;
    }

    const uniqueLabels = [...new Set(detectedObjects.map(obj => obj.label))];
    const objectList = uniqueLabels.slice(0, 5).join(', ');
    
    let description = `I can see ${uniqueLabels.length} different types of objects: ${objectList}`;
    
    if (uniqueLabels.length > 5) {
      description += ', and more';
    }

    speak(description);
  };

  const getDirection = (bbox: Detection['boundingBox']): string => {
    const centerX = (bbox.left + bbox.right) / 2;
    const imageWidth = 640;
    
    if (centerX < imageWidth / 3) {
      return 'on your left';
    } else if (centerX > (imageWidth * 2) / 3) {
      return 'on your right';
    } else {
      return 'straight ahead';
    }
  };

  const speak = (text: string) => {
    console.log('Speaking:', text);
    Tts.speak(text);
  };

  const startVoiceListening = async () => {
    try {
      // Check if Voice module is available
      if (!Voice) {
        Alert.alert('Voice Error', 'Voice recognition module not available');
        return;
      }
      
      // Check if permission was granted
      if (Platform.OS === 'android') {
        const hasPermission = await PermissionsAndroid.check(
          PermissionsAndroid.PERMISSIONS.RECORD_AUDIO
        );
        if (!hasPermission) {
          const result = await PermissionsAndroid.request(
            PermissionsAndroid.PERMISSIONS.RECORD_AUDIO
          );
          if (result !== PermissionsAndroid.RESULTS.GRANTED) {
            Alert.alert(
              'Permission Required',
              'Microphone permission is required for voice commands. Please enable it in Settings.',
              [{ text: 'OK' }]
            );
            return;
          }
        }
      }
      
      // Check if voice recognition is available
      const available = await Voice.isAvailable();
      if (!available) {
        Alert.alert(
          'Not Available',
          'Voice recognition is not available on this device. You can still use the app without voice commands.',
          [{ text: 'OK' }]
        );
        return;
      }
      
      // Destroy any existing session
      try {
        await Voice.destroy();
      } catch (e) {
        // Ignore
      }
      
      // Reinitialize
      await initializeVoice();
      
      // Start listening
      await Voice.start('en-US');
      setIsListening(true);
      console.log('Voice listening started');
    } catch (e: any) {
      console.error('Voice start error:', e);
      setIsListening(false);
      Alert.alert(
        'Voice Error',
        'Could not start voice recognition. Make sure you have Google app or voice services installed.',
        [{ text: 'OK' }]
      );
    }
  };

  const stopVoiceListening = async () => {
    try {
      if (Voice && isListening) {
        await Voice.stop();
        setIsListening(false);
        console.log('Voice listening stopped');
      }
    } catch (e) {
      console.error('Voice stop error:', e);
      setIsListening(false);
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
      
      // Detect which mode is active
      if (result.toLowerCase().includes('approx') || result.toLowerCase().includes('camera')) {
        setDetectionMode('Camera2');
      } else if (result.toLowerCase().includes('arcore') || result.toLowerCase().includes('depth')) {
        setDetectionMode('ARCore');
      }

      // Start continuous voice listening automatically
      await startVoiceListening();

      // Start real YOLO object detection with camera frames
      if (detectionIntervalRef.current) {
        clearInterval(detectionIntervalRef.current);
      }
      
      detectionIntervalRef.current = setInterval(async () => {
        try {
          // Capture current camera frame from ARCore
          const frameBase64 = await ARCoreDepth.getCameraFrame();
          
          // Run YOLO detection on the frame
          const detections = await YoloDetection.detectObjects(frameBase64);
          
          // Update detected objects with current distance
          const enrichedDetections = detections.map(det => ({
            ...det,
            distance: distance > 0 ? distance : det.distance || -1,
          }));
          
          setDetectedObjects(enrichedDetections);
          
          // Auto-announce detected objects forward
          if (enrichedDetections.length > 0) {
            announceForwardObjects(enrichedDetections);
          }
        } catch (error: any) {
          console.error('YOLO detection error:', error);
          // Only log, don't alert - continue on next interval
          if (error.code === 'NO_FRAME' || error.code === 'NOT_AVAILABLE') {
            // Camera warming up, will retry
          } else if (error.code === 'NOT_RUNNING') {
            console.log('AR session not active');
          } else {
            console.error('Detection failed:', error.message);
          }
        }
      }, 1500); // Run detection every 1.5 seconds for real-time feel

      // Announce navigation started
      speak('Navigation started. Real-time object detection is active.');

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

      await stopVoiceListening();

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
      if (detectionIntervalRef.current) {
        clearInterval(detectionIntervalRef.current);
        detectionIntervalRef.current = null;
      }

      await ARCoreDepth.stopSession();
      setIsActive(false);
      setDistance(-1);
      setStatus('Stopped');
      setDetectedObjects([]);
      speak('Navigation stopped');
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
        {detectionMode !== 'Unknown' && (
          <Text style={styles.modeIndicator}>
            {detectionMode === 'ARCore' ? '📱 ARCore Mode' : '📷 Camera Fallback'}
          </Text>
        )}
        {isListening && (
          <Text style={styles.listeningIndicator}>🎤 Listening...</Text>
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
        {distance > 0 && distance < 2.5 && (
          <Text style={styles.warning}>⚠️ OBSTACLE DETECTED</Text>
        )}
      </View>

      {detectedObjects.length > 0 && (
        <View style={styles.objectsCard}>
          <Text style={styles.objectsLabel}>Detected Objects:</Text>
          {detectedObjects.slice(0, 5).map((obj, index) => (
            <View key={index} style={styles.objectItem}>
              <Text style={styles.objectText}>
                {obj.label} - {Math.round(obj.confidence * 100)}%
              </Text>
            </View>
          ))}
        </View>
      )}

      <TouchableOpacity
        style={styles.voiceButton}
        onPress={isListening ? stopVoiceListening : startVoiceListening}
        disabled={!isActive}
      >
        <Text style={styles.voiceButtonText}>
          {isListening ? '🎤 Stop Listening' : '🎤 Voice Command'}
        </Text>
      </TouchableOpacity>

      <Text style={styles.instructions}>
        {isActive
          ? 'Voice listening is active. Say "Hey Nav" followed by your question.'
          : 'Tap Start to begin AR navigation with voice-guided object detection'}
      </Text>
      
      {voiceCommand && (
        <Text style={styles.commandText}>Last: {voiceCommand}</Text>
      )}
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
  listeningIndicator: {
    color: '#16c79a',
    fontSize: 14,
    fontWeight: 'bold',
    marginTop: 8,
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
  objectsCard: {
    backgroundColor: '#16213e',
    padding: 15,
    borderRadius: 10,
    marginBottom: 16,
    maxHeight: 150,
  },
  objectsLabel: {
    color: '#999',
    fontSize: 12,
    marginBottom: 8,
  },
  objectItem: {
    paddingVertical: 4,
  },
  objectText: {
    color: '#16c79a',
    fontSize: 13,
  },
  voiceButton: {
    backgroundColor: '#4a69bd',
    padding: 15,
    borderRadius: 10,
    alignItems: 'center',
    marginBottom: 16,
  },
  voiceButtonText: {
    color: '#fff',
    fontSize: 16,
    fontWeight: 'bold',
  },
  instructions: {
    color: '#888',
    textAlign: 'center',
    fontSize: 14,
    lineHeight: 20,
    marginBottom: 8,
  },
  commandText: {
    color: '#16c79a',
    textAlign: 'center',
    fontSize: 11,
    fontStyle: 'italic',
  },
});
