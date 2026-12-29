import { describe, expect, it } from 'vitest';
import {
  EQ_FREQUENCIES,
  EQ_LABELS,
  EQ_PRESETS,
  dbToLinearGain,
  effectiveLoudnessLinearGain,
  formatDuration,
} from '../audioMath';

describe('audioMath', () => {
  it('defines the 5 hardware-aligned EQ frequencies and labels', () => {
    expect(EQ_FREQUENCIES).toEqual([60, 230, 910, 3600, 14000]);
    expect(EQ_LABELS).toEqual(['60 Hz', '230 Hz', '910 Hz', '3.6 kHz', '14 kHz']);
  });

  it('defines all 5 EQ presets with bounded finite gains', () => {
    expect(Object.keys(EQ_PRESETS)).toEqual([
      'Flat',
      'Bass',
      'Vocal',
      'Electronic',
      'Acoustic',
    ]);
    for (const gains of Object.values(EQ_PRESETS)) {
      expect(gains).toHaveLength(5);
      for (const g of gains) {
        expect(Number.isFinite(g)).toBe(true);
        expect(g).toBeGreaterThanOrEqual(-12);
        expect(g).toBeLessThanOrEqual(12);
      }
    }
    expect(EQ_PRESETS.Flat).toEqual([0, 0, 0, 0, 0]);
  });

  it('converts decibels to linear gain safely', () => {
    expect(dbToLinearGain(0)).toBeCloseTo(1.0, 6);
    expect(dbToLinearGain(-6.0206)).toBeCloseTo(0.5, 3);
    expect(dbToLinearGain(6.0206)).toBeCloseTo(2.0, 3);
    expect(dbToLinearGain(Number.NaN)).toBe(1.0);
    expect(dbToLinearGain(Number.POSITIVE_INFINITY)).toBe(1.0);
    expect(dbToLinearGain(Number.NEGATIVE_INFINITY)).toBe(1.0);
  });

  it('computes effective loudness linear gain with bypass and [-15, 3] dB clamp', () => {
    expect(effectiveLoudnessLinearGain(-4.0, 3.0, false)).toBe(1.0);
    expect(effectiveLoudnessLinearGain(null, -5.0, true)).toBe(1.0);
    expect(effectiveLoudnessLinearGain(undefined, -5.0, true)).toBe(1.0);
    expect(effectiveLoudnessLinearGain(Number.NaN, -5.0, true)).toBe(1.0);
    expect(effectiveLoudnessLinearGain(Number.POSITIVE_INFINITY, -5.0, true)).toBe(1.0);

    expect(effectiveLoudnessLinearGain(6.0, -6.0, true)).toBeCloseTo(dbToLinearGain(-6.0), 6);
    expect(effectiveLoudnessLinearGain(25.0, -25.0, true)).toBeCloseTo(dbToLinearGain(-15.0), 6);
    expect(effectiveLoudnessLinearGain(-10.0, 10.0, true)).toBeCloseTo(dbToLinearGain(3.0), 6);
    expect(effectiveLoudnessLinearGain(-2.0, Number.NaN, true)).toBe(1.0);
  });

  it('formats durations safely for NaN, negative, standard, and >= 3600s values', () => {
    expect(formatDuration(Number.NaN)).toBe('0:00');
    expect(formatDuration(Number.POSITIVE_INFINITY)).toBe('0:00');
    expect(formatDuration(-12)).toBe('0:00');
    expect(formatDuration(0)).toBe('0:00');
    expect(formatDuration(5)).toBe('0:05');
    expect(formatDuration(65)).toBe('1:05');
    expect(formatDuration(215.9)).toBe('3:35');
    expect(formatDuration(3600)).toBe('1:00:00');
    expect(formatDuration(3665)).toBe('1:01:05');
  });
});
