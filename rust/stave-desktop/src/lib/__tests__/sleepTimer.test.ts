import { describe, expect, it } from 'vitest';
import { SLEEP_TIMER_OFF, formatSleepTimerRemaining } from '../sleepTimer';

describe('sleepTimer (UI display formatter)', () => {
  it('formats duration, endOfTrack, and off states', () => {
    expect(formatSleepTimerRemaining(SLEEP_TIMER_OFF)).toBe('');
    expect(
      formatSleepTimerRemaining({
        mode: 'endOfTrack',
        remainingSeconds: 0,
        selectedMinutes: null,
      }),
    ).toBe('Fine brano');
    expect(
      formatSleepTimerRemaining(
        {
          mode: 'endOfTrack',
          remainingSeconds: 0,
          selectedMinutes: null,
        },
        'End of track',
      ),
    ).toBe('End of track');
    expect(
      formatSleepTimerRemaining({
        mode: 'duration',
        remainingSeconds: 65,
        selectedMinutes: 2,
      }),
    ).toBe('1:05');
    expect(
      formatSleepTimerRemaining({
        mode: 'duration',
        remainingSeconds: 0,
        selectedMinutes: 1,
      }),
    ).toBe('0:00');
  });
});
