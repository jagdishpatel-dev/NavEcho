/**
 * Haptic + speech feedback for NavEcho.
 *
 * Six levels, one per distance band, from 4 m down to under 1.5 m:
 *
 *   level 1   3.5 - 4.0 m   short, rare pulse
 *   level 2   3.0 - 3.5 m
 *   level 3   2.5 - 3.0 m
 *   level 4   2.0 - 2.5 m
 *   level 5   1.5 - 2.0 m
 *   level 6   under 1.5 m   long, rapid pulses
 *
 * Closer means a longer pulse and a shorter wait between pulses. Speech is kept sparse on purpose:
 * it only fires when the level changes (after two matching readings, so one bad reading is
 * ignored) or when a different object is in front, never continuously.
 */

export type Level = 0 | 1 | 2 | 3 | 4 | 5 | 6;

/** Upper edge of each level, in meters. Index 0 is level 1. */
export const LEVEL_UPPER_BOUNDS_M = [4.0, 3.5, 3.0, 2.5, 2.0, 1.5] as const;

/** Vibration length in ms for levels 1..6. */
const PULSE_MS = [0, 60, 100, 150, 220, 320, 500];
/** Time from the start of one pulse to the start of the next, in ms, for levels 1..6. */
const PERIOD_MS = [0, 1800, 1400, 1100, 800, 550, 350];

export const MIN_SPEECH_GAP_MS = 1200;

export function levelForDistance(meters: number): Level {
  if (!(meters > 0) || meters > LEVEL_UPPER_BOUNDS_M[0]) {
    return 0;
  }
  if (meters > 3.5) return 1;
  if (meters > 3.0) return 2;
  if (meters > 2.5) return 3;
  if (meters > 2.0) return 4;
  if (meters >= 1.5) return 5;
  return 6;
}

export function pulseMs(level: Level): number {
  return PULSE_MS[level];
}

export function periodMs(level: Level): number {
  return PERIOD_MS[level];
}

export interface FeedbackIO {
  /** Vibrate once for this many milliseconds. */
  vibrate(durationMs: number): void;
  speak(text: string): void;
  now(): number;
}

export function describe(level: Level, meters: number, label?: string | null): string {
  const distance = `${meters.toFixed(1)} meters`;
  const what = label ? `${label}, ` : '';
  if (level === 6) return `Stop. ${what}${distance}`;
  if (level === 5) return `Careful. ${what}${distance}`;
  return `${what}${distance}`;
}

export class FeedbackController {
  private lastPulseAt = -Infinity;
  private lastSpeechAt = -Infinity;
  private spokenLevel: Level = 0;
  private candidateLevel: Level = 0;
  private candidateCount = 0;
  private lastSpokenLabel: string | null = null;
  private announcePending = false;

  constructor(private readonly io: FeedbackIO) {}

  /** Call with every new distance reading. `label` is the object straight ahead, if known. */
  update(meters: number, label?: string | null): Level {
    const level = levelForDistance(meters);
    const now = this.io.now();

    // Haptics follow the raw reading so danger is felt immediately.
    if (level > 0 && now - this.lastPulseAt >= periodMs(level)) {
      this.io.vibrate(pulseMs(level));
      this.lastPulseAt = now;
    }

    this.trackLevelChange(level);
    this.trackLabelChange(level, label);
    this.maybeSpeak(level, meters, label, now);
    return level;
  }

  /** Call when the session stops so the next start begins fresh. */
  reset(): void {
    this.lastPulseAt = -Infinity;
    this.lastSpeechAt = -Infinity;
    this.spokenLevel = 0;
    this.candidateLevel = 0;
    this.candidateCount = 0;
    this.lastSpokenLabel = null;
    this.announcePending = false;
  }

  private trackLevelChange(level: Level): void {
    if (level === this.spokenLevel) {
      // Back to the level already announced (a one-off flicker): nothing new to say.
      this.candidateLevel = level;
      this.candidateCount = 0;
      this.announcePending = false;
      return;
    }
    this.candidateCount = level === this.candidateLevel ? this.candidateCount + 1 : 1;
    this.candidateLevel = level;
    // Level 6 is the danger zone, so it is announced on the first reading.
    if (this.candidateCount >= 2 || level === 6) {
      this.announcePending = true;
    }
  }

  private trackLabelChange(level: Level, label?: string | null): void {
    if (level > 0 && label && label !== this.lastSpokenLabel) {
      this.announcePending = true;
    }
  }

  private maybeSpeak(level: Level, meters: number, label: string | null | undefined, now: number): void {
    if (!this.announcePending || now - this.lastSpeechAt < MIN_SPEECH_GAP_MS) {
      return;
    }
    this.announcePending = false;

    if (this.candidateLevel === 0 && this.spokenLevel !== 0) {
      this.io.speak('Path clear');
      this.spokenLevel = 0;
      this.lastSpokenLabel = null;
      this.lastSpeechAt = now;
      return;
    }
    if (level === 0) {
      return;
    }
    this.io.speak(describe(level, meters, label));
    this.spokenLevel = level;
    this.lastSpokenLabel = label ?? null;
    this.lastSpeechAt = now;
  }
}
