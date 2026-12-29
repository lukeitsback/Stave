import type { LyricLine } from './types';

export function actualLyricTimestampMs(line: LyricLine): number {
  if (line.timestampMs > 0) {
    return line.timestampMs;
  }
  return line.timestampSeconds * 1000;
}

export function findActiveLyricIndex(
  lines: readonly LyricLine[],
  currentTimeMs: number,
  synced: boolean,
): number {
  if (!synced || lines.length === 0 || !Number.isFinite(currentTimeMs)) {
    return -1;
  }
  if (currentTimeMs < actualLyricTimestampMs(lines[0])) {
    return -1;
  }

  let low = 0;
  let high = lines.length - 1;
  let result = 0;

  while (low <= high) {
    const mid = (low + high) >> 1;
    const midTs = actualLyricTimestampMs(lines[mid]);
    if (midTs <= currentTimeMs) {
      result = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }

  return result;
}
