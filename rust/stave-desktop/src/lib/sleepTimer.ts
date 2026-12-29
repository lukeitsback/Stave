import type { SleepTimerMode, SleepTimerState } from './types';

export type { SleepTimerMode, SleepTimerState };

export const SLEEP_TIMER_OFF: SleepTimerState = {
  mode: 'off',
  remainingSeconds: 0,
  selectedMinutes: null,
};

export const SLEEP_TIMER_PRESETS_MINUTES = [15, 30, 45, 60] as const;

export function formatSleepTimerRemaining(
  state: SleepTimerState,
  endOfTrackLabel = 'Fine brano',
): string {
  if (state.mode === 'off') return '';
  if (state.mode === 'endOfTrack') return endOfTrackLabel;
  const total = Math.max(0, Math.floor(state.remainingSeconds));
  const mins = Math.floor(total / 60);
  const secs = total % 60;
  return `${mins}:${secs.toString().padStart(2, '0')}`;
}
