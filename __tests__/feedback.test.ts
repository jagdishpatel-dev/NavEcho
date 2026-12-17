import {
  FeedbackController,
  FeedbackIO,
  LEVEL_UPPER_BOUNDS_M,
  MIN_SPEECH_GAP_MS,
  describe as describeLevel,
  levelForDistance,
  periodMs,
  pulseMs,
} from '../src/feedback';

function makeIO() {
  const state = { t: 0, pulses: [] as number[], spoken: [] as string[] };
  const io: FeedbackIO = {
    vibrate: ms => state.pulses.push(ms),
    speak: text => state.spoken.push(text),
    now: () => state.t,
  };
  return { io, state };
}

describe('levelForDistance', () => {
  test('six levels from 4 m to under 1.5 m', () => {
    expect(LEVEL_UPPER_BOUNDS_M).toEqual([4.0, 3.5, 3.0, 2.5, 2.0, 1.5]);
    expect(levelForDistance(3.8)).toBe(1);
    expect(levelForDistance(3.2)).toBe(2);
    expect(levelForDistance(2.7)).toBe(3);
    expect(levelForDistance(2.2)).toBe(4);
    expect(levelForDistance(1.7)).toBe(5);
    expect(levelForDistance(1.49)).toBe(6);
    expect(levelForDistance(0.3)).toBe(6);
  });

  test('edges belong to the farther level, except 1.5 m which is still level 5', () => {
    expect(levelForDistance(4.0)).toBe(1);
    expect(levelForDistance(3.5)).toBe(2);
    expect(levelForDistance(1.5)).toBe(5);
  });

  test('no feedback beyond 4 m or without a reading', () => {
    expect(levelForDistance(4.01)).toBe(0);
    expect(levelForDistance(-1)).toBe(0);
    expect(levelForDistance(0)).toBe(0);
    expect(levelForDistance(NaN)).toBe(0);
  });

  test('closer means a longer pulse and a shorter wait', () => {
    for (let level = 1; level < 6; level++) {
      expect(pulseMs((level + 1) as 2)).toBeGreaterThan(pulseMs(level as 1));
      expect(periodMs((level + 1) as 2)).toBeLessThan(periodMs(level as 1));
    }
  });
});

describe('FeedbackController haptics', () => {
  test('pulses on the first reading, then waits for the period of the level', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(3.7);
    expect(state.pulses).toEqual([pulseMs(1)]);
    state.t = periodMs(1) - 1;
    fb.update(3.7);
    expect(state.pulses).toHaveLength(1);
    state.t = periodMs(1);
    fb.update(3.7);
    expect(state.pulses).toHaveLength(2);
  });

  test('no pulses when nothing is within 4 m', () => {
    const { io, state } = makeIO();
    new FeedbackController(io).update(6);
    expect(state.pulses).toEqual([]);
  });

  test('pulses faster when the obstacle gets closer', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(3.7);
    state.t = periodMs(6);
    fb.update(1.0);
    expect(state.pulses).toEqual([pulseMs(1), pulseMs(6)]);
  });
});

describe('FeedbackController speech', () => {
  test('announces a new level only after two matching readings', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(2.7, 'chair');
    expect(state.spoken).toEqual(['chair, 2.7 meters']); // a new label is announced right away

    state.t = 2000;
    fb.update(2.2, 'chair'); // first reading at level 4: not announced yet
    expect(state.spoken).toHaveLength(1);

    state.t = 2100;
    fb.update(2.2, 'chair'); // second reading at level 4: announced
    expect(state.spoken).toEqual(['chair, 2.7 meters', 'chair, 2.2 meters']);
  });

  test('stays quiet while the level is unchanged', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(2.7);
    fb.update(2.7);
    state.t = 5000;
    fb.update(2.6);
    state.t = 10000;
    fb.update(2.55);
    expect(state.spoken).toEqual(['2.7 meters']);
  });

  test('a single flickering reading does not speak', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(3.0);
    fb.update(3.0);
    const before = state.spoken.length;
    state.t = 3000;
    fb.update(1.9); // one reading at level 5
    state.t = 3100;
    fb.update(3.0); // back to the announced level
    state.t = 6000;
    fb.update(3.0);
    expect(state.spoken.length).toBe(before);
  });

  test('level 6 is announced on the first reading with a warning word', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(1.0, 'person');
    expect(state.spoken).toEqual(['Stop. person, 1.0 meters']);
  });

  test('says "Path clear" after the way clears for two readings', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(2.0);
    fb.update(2.0);
    state.t = 3000;
    fb.update(6);
    state.t = 3100;
    fb.update(6);
    expect(state.spoken[state.spoken.length - 1]).toBe('Path clear');
  });

  test('respects the minimum gap between sentences and speaks the pending change later', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(3.7); // level 1, pending after the second reading
    fb.update(3.7);
    expect(state.spoken).toEqual(['3.7 meters']);
    state.t = 100;
    fb.update(2.2);
    fb.update(2.2); // two readings at level 4, but only 100 ms since the last sentence
    expect(state.spoken).toHaveLength(1);
    state.t = MIN_SPEECH_GAP_MS + 10;
    fb.update(2.2);
    expect(state.spoken).toEqual(['3.7 meters', '2.2 meters']);
  });

  test('announces a new object label ahead', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(2.7, 'chair');
    state.t = 3000;
    fb.update(2.7, 'person');
    expect(state.spoken).toEqual(['chair, 2.7 meters', 'person, 2.7 meters']);
  });

  test('reset forgets the previous session', () => {
    const { io, state } = makeIO();
    const fb = new FeedbackController(io);
    fb.update(2.7, 'chair');
    fb.reset();
    fb.update(2.7, 'chair');
    expect(state.spoken).toHaveLength(2);
  });

  test('describe wording by level', () => {
    expect(describeLevel(3, 2.74, 'table')).toBe('table, 2.7 meters');
    expect(describeLevel(5, 1.74)).toBe('Careful. 1.7 meters');
    expect(describeLevel(6, 0.96, 'wall')).toBe('Stop. wall, 1.0 meters');
  });
});
