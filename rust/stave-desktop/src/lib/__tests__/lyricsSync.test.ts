import { describe, expect, it } from 'vitest';
import { actualLyricTimestampMs, findActiveLyricIndex } from '../lyricsSync';
import type { LyricLine } from '../types';

const SAMPLE_LINES: LyricLine[] = [
  { timestampSeconds: 5, timestampMs: 5200, text: 'Line 0' },
  { timestampSeconds: 10, timestampMs: 10000, text: 'Line 1' },
  { timestampSeconds: 15, timestampMs: 0, text: 'Line 2 (seconds fallback)' },
  { timestampSeconds: 22, timestampMs: 22500, text: 'Line 3' },
];

describe('lyricsSync', () => {
  it('prefers positive timestampMs and falls back to timestampSeconds * 1000', () => {
    expect(actualLyricTimestampMs(SAMPLE_LINES[0])).toBe(5200);
    expect(actualLyricTimestampMs(SAMPLE_LINES[2])).toBe(15000);
  });

  it('returns -1 when empty, unsynced, NaN, or before first line', () => {
    expect(findActiveLyricIndex([], 5000, true)).toBe(-1);
    expect(findActiveLyricIndex(SAMPLE_LINES, 12000, false)).toBe(-1);
    expect(findActiveLyricIndex(SAMPLE_LINES, Number.NaN, true)).toBe(-1);
    expect(findActiveLyricIndex(SAMPLE_LINES, 0, true)).toBe(-1);
    expect(findActiveLyricIndex(SAMPLE_LINES, 5199, true)).toBe(-1);
  });

  it('matches exact timestamp boundaries', () => {
    expect(findActiveLyricIndex(SAMPLE_LINES, 5200, true)).toBe(0);
    expect(findActiveLyricIndex(SAMPLE_LINES, 10000, true)).toBe(1);
    expect(findActiveLyricIndex(SAMPLE_LINES, 15000, true)).toBe(2);
    expect(findActiveLyricIndex(SAMPLE_LINES, 22500, true)).toBe(3);
  });

  it('advances mid-track and supports backward seek', () => {
    expect(findActiveLyricIndex(SAMPLE_LINES, 9999, true)).toBe(0);
    expect(findActiveLyricIndex(SAMPLE_LINES, 18400, true)).toBe(2);
    expect(findActiveLyricIndex(SAMPLE_LINES, 99000, true)).toBe(3);
    // Backward seek
    expect(findActiveLyricIndex(SAMPLE_LINES, 6000, true)).toBe(0);
    expect(findActiveLyricIndex(SAMPLE_LINES, 3000, true)).toBe(-1);
  });

  it('returns the last index when duplicate timestamps occur', () => {
    const dupes: LyricLine[] = [
      { timestampSeconds: 4, timestampMs: 4000, text: 'First' },
      { timestampSeconds: 4, timestampMs: 4000, text: 'Second' },
      { timestampSeconds: 8, timestampMs: 8000, text: 'Third' },
    ];
    expect(findActiveLyricIndex(dupes, 4000, true)).toBe(1);
  });
});
