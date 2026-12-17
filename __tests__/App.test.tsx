/**
 * @format
 */

import React from 'react';
import { DeviceEventEmitter, Vibration } from 'react-native';
import ReactTestRenderer from 'react-test-renderer';

jest.mock('react-native-tts', () => ({
  __esModule: true,
  default: { speak: jest.fn(), stop: jest.fn() },
}));

jest.mock('../src/ARCoreDepth', () => ({
  __esModule: true,
  default: {
    startSession: jest.fn(() => Promise.resolve('ARCore depth')),
    stopSession: jest.fn(() => Promise.resolve('stopped')),
    getCurrentDepth: jest.fn(() => Promise.resolve(-1)),
  },
}));

import Tts from 'react-native-tts';
import ARCoreDepth from '../src/ARCoreDepth';
import App from '../App';

const flatten = (node: ReactTestRenderer.ReactTestInstance): string =>
  node.children.map(c => (typeof c === 'string' ? c : flatten(c))).join(' ');

describe('App', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    jest.spyOn(Vibration, 'vibrate').mockImplementation(() => {});
    jest.spyOn(Vibration, 'cancel').mockImplementation(() => {});
  });

  test('starts sensing, then vibrates and speaks for an obstacle ahead', async () => {
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await ReactTestRenderer.act(async () => {
      tree = ReactTestRenderer.create(<App />);
    });

    const start = tree.root.findByProps({ accessibilityLabel: 'Start navigation' });
    await ReactTestRenderer.act(async () => {
      start.props.onPress();
    });
    expect(ARCoreDepth.startSession).toHaveBeenCalledTimes(1);

    await ReactTestRenderer.act(async () => {
      DeviceEventEmitter.emit('ObjectsDetected', {
        objects: [],
        aheadLabel: 'chair',
        aheadDistanceMeters: 1.2,
      });
      DeviceEventEmitter.emit('DepthUpdate', { distanceMeters: 1.2, mode: 'ARCore' });
    });

    expect(Vibration.vibrate).toHaveBeenCalledWith(500); // level 6 pulse
    expect(Tts.speak).toHaveBeenCalledWith('Stop. chair, 1.2 meters');
    expect(flatten(tree.root)).toContain('1.2 meters');
    expect(flatten(tree.root)).toContain('Level 6 of 6');

    const stop = tree.root.findByProps({ accessibilityLabel: 'Stop navigation' });
    await ReactTestRenderer.act(async () => {
      await stop.props.onPress();
    });
    expect(ARCoreDepth.stopSession).toHaveBeenCalledTimes(1);
    expect(flatten(tree.root)).toContain('no reading');
  });
});
