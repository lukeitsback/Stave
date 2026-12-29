export const EQ_FREQUENCIES = [60, 230, 910, 3600, 14000] as const;

export const EQ_LABELS = ['60 Hz', '230 Hz', '910 Hz', '3.6 kHz', '14 kHz'] as const;

export const EQ_MIN_GAIN_DB = -12;
export const EQ_MAX_GAIN_DB = 12;

export const LOUDNESS_MIN_GAIN_DB = -15;
export const LOUDNESS_MAX_GAIN_DB = 3;

export type EqGains = readonly [number, number, number, number, number];

export const EQ_PRESETS = {
  Flat: [0, 0, 0, 0, 0],
  Bass: [6, 4, 0, -1, 1],
  Vocal: [-2, 0, 4, 3, 1],
  Electronic: [5, 2, -1, 2, 5],
  Acoustic: [2, 1, 2, 3, 2],
} as const satisfies Record<string, EqGains>;

export type EqPresetName = keyof typeof EQ_PRESETS;

export function clamp(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min;
  return Math.min(max, Math.max(min, value));
}

export function dbToLinearGain(db: number): number {
  if (!Number.isFinite(db)) return 1.0;
  return 10 ** (db / 20);
}

export function effectiveLoudnessLinearGain(
  loudnessDb: number | null | undefined,
  recommendedGainDb: number,
  enabled: boolean,
): number {
  if (!enabled || loudnessDb == null || !Number.isFinite(loudnessDb)) {
    return 1.0;
  }
  if (!Number.isFinite(recommendedGainDb)) {
    return 1.0;
  }
  const clampedDb = Math.min(
    LOUDNESS_MAX_GAIN_DB,
    Math.max(LOUDNESS_MIN_GAIN_DB, recommendedGainDb),
  );
  return dbToLinearGain(clampedDb);
}

export function formatDuration(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) {
    return '0:00';
  }
  const totalSeconds = Math.floor(seconds);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const secs = totalSeconds % 60;
  const paddedSecs = secs.toString().padStart(2, '0');
  if (hours > 0) {
    const paddedMins = minutes.toString().padStart(2, '0');
    return `${hours}:${paddedMins}:${paddedSecs}`;
  }
  return `${minutes}:${paddedSecs}`;
}
