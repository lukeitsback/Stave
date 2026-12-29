import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as esbuild from 'esbuild';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const desktopRoot = path.resolve(__dirname, '..');
const outPath = path.resolve(
  desktopRoot,
  'src-tauri/tests/fixtures/playback_golden.json',
);

const virtualEntry = `
import {
  appendToQueue,
  buildShuffleOrder,
  clearUpcomingQueue,
  cycleRepeatMode,
  getUpcomingIndices,
  insertPlayNext,
  moveQueueItem,
  removeQueueItem,
  resolveNextIndex,
  resolvePrevIndex,
} from './src/lib/queueEngine.ts';
import {
  SLEEP_TIMER_OFF,
  formatSleepTimerRemaining,
  startDurationTimer,
  startEndOfTrackTimer,
  tickSleepTimer,
} from './src/lib/sleepTimer.ts';

function clamp(v, min, max) {
  return Math.min(max, Math.max(min, v));
}

function makeTrack(id, dur = 200) {
  return {
    id,
    title: 'Title ' + id,
    artist: 'Artist ' + id,
    album: 'Album ' + id,
    coverUrl: '',
    durationSeconds: dur,
    isLiked: false,
    streamUrl: null,
    albumId: null,
    artistId: null,
    addedAt: 0,
  };
}

function makeState(ids, currentIndex, overrides = {}) {
  const queue = ids.map((id) => makeTrack(id, 200));
  return {
    queue,
    currentIndex,
    shuffleEnabled: false,
    repeatMode: 'off',
    shuffleOrder: queue.map((_, i) => i),
    shuffleCursor: currentIndex,
    ...overrides,
  };
}

function snap(state) {
  return {
    queueIds: state.queue.map((t) => t.id),
    currentIndex: state.currentIndex,
    shuffleEnabled: state.shuffleEnabled,
    repeatMode: state.repeatMode,
    shuffleOrder: state.shuffleOrder,
    shuffleCursor: state.shuffleCursor,
  };
}

function makeRng(seq) {
  let i = 0;
  return () => seq[i++ % seq.length];
}

function resolvePrevAction(state, currentTime) {
  const hasCurrent = state.currentIndex >= 0 && state.currentIndex < state.queue.length;
  if (hasCurrent && currentTime > 3) {
    return { action: 'seekZero', targetIndex: state.currentIndex };
  }
  const prevIdx = resolvePrevIndex(state);
  if (prevIdx >= 0) {
    return { action: 'playIndex', targetIndex: prevIdx };
  }
  if (hasCurrent) {
    return { action: 'seekZero', targetIndex: state.currentIndex };
  }
  return { action: 'none', targetIndex: -1 };
}

function classifyListeningEvent(listenedSeconds, durationSeconds, endedNaturally, isErrorSkip) {
  if (isErrorSkip) return null;
  const listened = Math.round(listenedSeconds);
  if (listened < 3) return null;
  const dur = Math.max(0, durationSeconds);
  const ratio = dur > 0 ? listened / dur : 0;
  if (endedNaturally || (dur > 0 && ratio >= 0.9)) return 'complete';
  if (listened >= 30 || (dur > 0 && ratio >= 0.5)) return 'partial';
  return 'skip';
}

function shouldPrefetch(input) {
  if (!input.isPlaying || input.repeatMode === 'one' || input.duration <= 0) return false;
  if (input.nextIdx < 0 || input.nextIdx === input.currentIndex) return false;
  const remaining = input.duration - input.currentTime;
  const ratio = input.currentTime / input.duration;
  return remaining <= 15 || ratio >= 0.75;
}

function evaluatePartyGuestSync(input) {
  if (!input.isConnected) {
    return {
      action: 'none',
      effectiveRate: input.userPlaybackRate,
      targetMs: null,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }
  if (!input.listenAlongEnabled) {
    return {
      action: 'none',
      effectiveRate: input.userPlaybackRate,
      targetMs: null,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }
  if (!input.currentItemTrackId) {
    return {
      action: input.localIsPlaying ? 'pause' : 'none',
      effectiveRate: input.userPlaybackRate,
      targetMs: null,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }
  const serverNowMs = input.nowMs - input.ntpOffsetMs;
  const elapsedMs = input.remoteIsPlaying
    ? clamp(serverNowMs - input.playbackUpdatedAtMs, 0, 10000)
    : 0;
  const targetMs = Math.max(0, input.positionMs + elapsedMs);

  if (input.localTrackId !== input.currentItemTrackId) {
    if (input.lastPartySyncedTrackId !== input.currentItemTrackId) {
      return {
        action: 'loadTrack',
        effectiveRate: input.userPlaybackRate,
        targetMs,
        fadeFactor: null,
        restoreAfterMs: null,
      };
    }
    return {
      action: 'none',
      effectiveRate: input.userPlaybackRate,
      targetMs,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }

  if (!input.remoteIsPlaying) {
    return {
      action: input.localIsPlaying ? 'pause' : 'none',
      effectiveRate: input.userPlaybackRate,
      targetMs,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }

  if (!input.localIsPlaying && !input.loadingTrack) {
    return {
      action: 'play',
      effectiveRate: input.userPlaybackRate,
      targetMs,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }

  const driftMs = targetMs - input.localPositionMs;
  const absDrift = Math.abs(driftMs);
  if (absDrift <= 80) {
    return {
      action: 'rateOnly',
      effectiveRate: input.userPlaybackRate,
      targetMs,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }
  if (absDrift <= 1200) {
    const stretch = driftMs > 0 ? 1.015 : 0.985;
    return {
      action: 'rateOnly',
      effectiveRate: clamp(input.userPlaybackRate * stretch, 0.5, 2.0),
      targetMs,
      fadeFactor: null,
      restoreAfterMs: null,
    };
  }
  if (input.nowMs - input.lastPartyHardSeekMs >= 3000) {
    return {
      action: 'fadeSeek',
      effectiveRate: input.userPlaybackRate,
      targetMs,
      fadeFactor: 0.1,
      restoreAfterMs: 40,
    };
  }
  return {
    action: 'suppressedCooldown',
    effectiveRate: input.userPlaybackRate,
    targetMs,
    fadeFactor: null,
    restoreAfterMs: null,
  };
}

// 1. Queue cases
const qEmpty = makeState([], -1);
const qMid = makeState(['a', 'b', 'c', 'd'], 1);
const qEnd = makeState(['a', 'b', 'c'], 2);
const qStart = makeState(['a', 'b', 'c'], 0);
const qSingle = makeState(['a'], 0);

const remCurrentMid = removeQueueItem(qMid, 1);
const remCurrentMidFallback =
  remCurrentMid.state.queue.length > 0
    ? Math.min(qMid.currentIndex, remCurrentMid.state.queue.length - 1)
    : -1;
const remLastCurrent = removeQueueItem(qSingle, 0);

const queueCases = {
  cycleRepeat: [
    { input: 'off', expected: cycleRepeatMode('off') },
    { input: 'all', expected: cycleRepeatMode('all') },
    { input: 'one', expected: cycleRepeatMode('one') },
  ],
  insertPlayNext: [
    {
      name: 'empty_queue',
      initial: snap(qEmpty),
      trackId: 'x',
      expected: snap(insertPlayNext(qEmpty, makeTrack('x'))),
    },
    {
      name: 'middle_new_track',
      initial: snap(qMid),
      trackId: 'x',
      expected: snap(insertPlayNext(qMid, makeTrack('x'))),
    },
    {
      name: 'same_as_current_noop',
      initial: snap(qMid),
      trackId: 'b',
      expected: snap(insertPlayNext(qMid, makeTrack('b'))),
    },
    {
      name: 'dedupe_existing_before_current',
      initial: snap(qMid),
      trackId: 'a',
      expected: snap(insertPlayNext(qMid, makeTrack('a'))),
    },
    {
      name: 'dedupe_existing_after_current',
      initial: snap(qMid),
      trackId: 'd',
      expected: snap(insertPlayNext(qMid, makeTrack('d'))),
    },
  ],
  appendToQueue: [
    {
      name: 'empty_queue',
      initial: snap(qEmpty),
      trackId: 'x',
      expected: snap(appendToQueue(qEmpty, makeTrack('x'))),
    },
    {
      name: 'new_track',
      initial: snap(qMid),
      trackId: 'x',
      expected: snap(appendToQueue(qMid, makeTrack('x'))),
    },
    {
      name: 'same_as_current_noop',
      initial: snap(qMid),
      trackId: 'b',
      expected: snap(appendToQueue(qMid, makeTrack('b'))),
    },
    {
      name: 'dedupe_existing_moved_to_end',
      initial: snap(qMid),
      trackId: 'a',
      expected: snap(appendToQueue(qMid, makeTrack('a'))),
    },
  ],
  moveQueueItem: [
    {
      name: 'move_forward',
      initial: snap(qMid),
      fromIndex: 0,
      toIndex: 2,
      expected: snap(moveQueueItem(qMid, 0, 2)),
    },
    {
      name: 'move_backward',
      initial: snap(qMid),
      fromIndex: 3,
      toIndex: 0,
      expected: snap(moveQueueItem(qMid, 3, 0)),
    },
    {
      name: 'move_current_forward',
      initial: snap(qMid),
      fromIndex: 1,
      toIndex: 3,
      expected: snap(moveQueueItem(qMid, 1, 3)),
    },
    {
      name: 'move_current_backward',
      initial: snap(makeState(['a', 'b', 'c', 'd'], 2)),
      fromIndex: 2,
      toIndex: 0,
      expected: snap(moveQueueItem(makeState(['a', 'b', 'c', 'd'], 2), 2, 0)),
    },
    {
      name: 'same_index_noop',
      initial: snap(qMid),
      fromIndex: 1,
      toIndex: 1,
      expected: snap(moveQueueItem(qMid, 1, 1)),
    },
    {
      name: 'out_of_bounds_noop',
      initial: snap(qMid),
      fromIndex: 0,
      toIndex: 9,
      expected: snap(moveQueueItem(qMid, 0, 9)),
    },
  ],
  removeQueueItem: [
    {
      name: 'before_current',
      initial: snap(qMid),
      index: 0,
      expectedState: snap(removeQueueItem(qMid, 0).state),
      expectedRemovedCurrent: removeQueueItem(qMid, 0).removedCurrent,
      expectedFallbackIndex: null,
    },
    {
      name: 'after_current',
      initial: snap(qMid),
      index: 3,
      expectedState: snap(removeQueueItem(qMid, 3).state),
      expectedRemovedCurrent: removeQueueItem(qMid, 3).removedCurrent,
      expectedFallbackIndex: null,
    },
    {
      name: 'current_with_fallback',
      initial: snap(qMid),
      index: 1,
      expectedState: snap(remCurrentMid.state),
      expectedRemovedCurrent: remCurrentMid.removedCurrent,
      expectedFallbackIndex: remCurrentMidFallback,
    },
    {
      name: 'last_track_when_current',
      initial: snap(qSingle),
      index: 0,
      expectedState: snap(remLastCurrent.state),
      expectedRemovedCurrent: remLastCurrent.removedCurrent,
      expectedFallbackIndex: -1,
    },
  ],
  clearUpcomingQueue: [
    {
      name: 'with_active_track',
      initial: snap(qMid),
      expected: snap(clearUpcomingQueue(qMid)),
    },
    {
      name: 'with_no_active_track',
      initial: snap(makeState(['a', 'b'], -1)),
      expected: snap(clearUpcomingQueue(makeState(['a', 'b'], -1))),
    },
  ],
  prevAction: [
    {
      name: 'above_3s_seeks_zero',
      state: snap(qMid),
      currentTime: 3.01,
      expected: resolvePrevAction(qMid, 3.01),
    },
    {
      name: 'at_3s_goes_prev',
      state: snap(qMid),
      currentTime: 3.0,
      expected: resolvePrevAction(qMid, 3.0),
    },
    {
      name: 'start_repeat_off_seeks_zero',
      state: snap(qStart),
      currentTime: 1.0,
      expected: resolvePrevAction(qStart, 1.0),
    },
    {
      name: 'start_repeat_all_wraps_last',
      state: snap({ ...qStart, repeatMode: 'all' }),
      currentTime: 1.0,
      expected: resolvePrevAction({ ...qStart, repeatMode: 'all' }, 1.0),
    },
  ],
  nextAction: [
    {
      name: 'end_repeat_off_auto',
      state: snap(qEnd),
      reason: 'auto',
      expected: resolveNextIndex(qEnd, 'auto'),
    },
    {
      name: 'end_repeat_off_manual',
      state: snap(qEnd),
      reason: 'manual',
      expected: resolveNextIndex(qEnd, 'manual'),
    },
    {
      name: 'end_repeat_all_auto',
      state: snap({ ...qEnd, repeatMode: 'all' }),
      reason: 'auto',
      expected: resolveNextIndex({ ...qEnd, repeatMode: 'all' }, 'auto'),
    },
    {
      name: 'end_repeat_one_auto',
      state: snap({ ...qEnd, repeatMode: 'one' }),
      reason: 'auto',
      expected: resolveNextIndex({ ...qEnd, repeatMode: 'one' }, 'auto'),
    },
    {
      name: 'end_repeat_one_manual',
      state: snap({ ...qEnd, repeatMode: 'one' }),
      reason: 'manual',
      expected: resolveNextIndex({ ...qEnd, repeatMode: 'one' }, 'manual'),
    },
    {
      name: 'mid_repeat_one_auto',
      state: snap({ ...qMid, repeatMode: 'one' }),
      reason: 'auto',
      expected: resolveNextIndex({ ...qMid, repeatMode: 'one' }, 'auto'),
    },
    {
      name: 'mid_repeat_one_manual',
      state: snap({ ...qMid, repeatMode: 'one' }),
      reason: 'manual',
      expected: resolveNextIndex({ ...qMid, repeatMode: 'one' }, 'manual'),
    },
  ],
};

// 2. Shuffle cases
const rngSeq = [0.2, 0.8, 0.1, 0.5, 0.35, 0.9, 0.05];
const shufBase = makeState(['a', 'b', 'c', 'd', 'e'], 2, {
  shuffleEnabled: true,
  shuffleOrder: [2, 0, 4, 1, 3],
  shuffleCursor: 0,
  repeatMode: 'off',
});
const shufAtEnd = { ...shufBase, currentIndex: 3, shuffleCursor: 4 };

const shuffleCases = {
  buildDeterministic: [
    {
      name: 'empty',
      length: 0,
      currentIndex: -1,
      rngSeq,
      expected: buildShuffleOrder(0, -1, makeRng(rngSeq)),
    },
    {
      name: 'len5_pinned_idx2',
      length: 5,
      currentIndex: 2,
      rngSeq,
      expected: buildShuffleOrder(5, 2, makeRng(rngSeq)),
    },
    {
      name: 'len5_no_current',
      length: 5,
      currentIndex: -1,
      rngSeq,
      expected: buildShuffleOrder(5, -1, makeRng(rngSeq)),
    },
  ],
  toggleMidQueue: [
    {
      name: 'shuffle_on_mid_queue',
      ids: ['a', 'b', 'c', 'd', 'e'],
      currentIndex: 2,
      rngSeq,
      expectedOrder: buildShuffleOrder(5, 2, makeRng(rngSeq)).order,
      expectedCursor: buildShuffleOrder(5, 2, makeRng(rngSeq)).cursor,
    },
    {
      name: 'shuffle_off_mid_queue',
      ids: ['a', 'b', 'c', 'd', 'e'],
      currentIndex: 2,
      expectedOrder: [0, 1, 2, 3, 4],
      expectedCursor: 2,
    },
  ],
  mutationsWhileShuffled: [
    {
      name: 'insert_play_next_new',
      initial: snap(shufBase),
      op: 'insertPlayNext',
      trackId: 'x',
      expected: snap(insertPlayNext(shufBase, makeTrack('x'))),
    },
    {
      name: 'insert_play_next_existing_dedupe',
      initial: snap(shufBase),
      op: 'insertPlayNext',
      trackId: 'a',
      expected: snap(insertPlayNext(shufBase, makeTrack('a'))),
    },
    {
      name: 'append_new',
      initial: snap(shufBase),
      op: 'appendToQueue',
      trackId: 'z',
      expected: snap(appendToQueue(shufBase, makeTrack('z'))),
    },
    {
      name: 'remove_before_cursor',
      initial: snap({ ...shufBase, currentIndex: 4, shuffleCursor: 2 }),
      op: 'removeQueueItem',
      index: 2,
      expected: snap(removeQueueItem({ ...shufBase, currentIndex: 4, shuffleCursor: 2 }, 2).state),
    },
    {
      name: 'remove_at_cursor',
      initial: snap(shufBase),
      op: 'removeQueueItem',
      index: 2,
      expected: snap(removeQueueItem(shufBase, 2).state),
    },
    {
      name: 'remove_after_cursor',
      initial: snap(shufBase),
      op: 'removeQueueItem',
      index: 3,
      expected: snap(removeQueueItem(shufBase, 3).state),
    },
  ],
  boundaries: [
    {
      name: 'start_prev_off',
      state: snap(shufBase),
      expectedPrev: resolvePrevIndex(shufBase),
      expectedUpcoming: getUpcomingIndices(shufBase),
    },
    {
      name: 'start_prev_all',
      state: snap({ ...shufBase, repeatMode: 'all' }),
      expectedPrev: resolvePrevIndex({ ...shufBase, repeatMode: 'all' }),
      expectedUpcoming: getUpcomingIndices({ ...shufBase, repeatMode: 'all' }),
    },
    {
      name: 'end_next_off',
      state: snap(shufAtEnd),
      expectedNextAuto: resolveNextIndex(shufAtEnd, 'auto'),
      expectedNextManual: resolveNextIndex(shufAtEnd, 'manual'),
      expectedUpcoming: getUpcomingIndices(shufAtEnd),
    },
    {
      name: 'end_next_all',
      state: snap({ ...shufAtEnd, repeatMode: 'all' }),
      expectedNextAuto: resolveNextIndex({ ...shufAtEnd, repeatMode: 'all' }, 'auto'),
      expectedNextManual: resolveNextIndex({ ...shufAtEnd, repeatMode: 'all' }, 'manual'),
      expectedUpcoming: getUpcomingIndices({ ...shufAtEnd, repeatMode: 'all' }),
    },
    {
      name: 'end_next_one',
      state: snap({ ...shufAtEnd, repeatMode: 'one' }),
      expectedNextAuto: resolveNextIndex({ ...shufAtEnd, repeatMode: 'one' }, 'auto'),
      expectedNextManual: resolveNextIndex({ ...shufAtEnd, repeatMode: 'one' }, 'manual'),
      expectedUpcoming: getUpcomingIndices({ ...shufAtEnd, repeatMode: 'one' }),
    },
  ],
};

// 3. Sleep timer cases
function fadeFactorFor(next, expired) {
  if (expired) return 1.0;
  if (next.mode === 'duration' && next.remainingSeconds <= 3) {
    return next.remainingSeconds / 4;
  }
  return 1.0;
}

let tFade = { mode: 'duration', remainingSeconds: 5, selectedMinutes: 1 };
const fadeSequence = [];
for (let i = 0; i < 5; i++) {
  const step = tickSleepTimer(tFade);
  fadeSequence.push({
    inputRemaining: tFade.remainingSeconds,
    next: step.next,
    expired: step.expired,
    tempVolumeFactor: fadeFactorFor(step.next, step.expired),
    formatted: formatSleepTimerRemaining(step.next),
  });
  tFade = step.next;
}

const sleepTimerCases = {
  startClamping: [
    { inputMinutes: 1, expected: startDurationTimer(1) },
    { inputMinutes: 0, expected: startDurationTimer(0) },
    { inputMinutes: -5, expected: startDurationTimer(-5) },
    { inputMinutes: 15, expected: startDurationTimer(15) },
    { inputMinutes: 2.6, expected: startDurationTimer(2.6) },
    { inputMinutes: null, expected: startDurationTimer(Number.NaN) },
  ],
  durationFadeSequence: fadeSequence,
  endOfTrack: {
    initial: startEndOfTrackTimer(),
    ticked: tickSleepTimer(startEndOfTrackTimer()),
    formatted: formatSleepTimerRemaining(startEndOfTrackTimer()),
    onEndedExpectedState: SLEEP_TIMER_OFF,
    onEndedShouldPause: true,
    onEndedShouldAdvance: false,
  },
  off: {
    initial: SLEEP_TIMER_OFF,
    ticked: tickSleepTimer(SLEEP_TIMER_OFF),
    formatted: formatSleepTimerRemaining(SLEEP_TIMER_OFF),
    tempVolumeFactor: 1.0,
  },
  trackChangePreservesDuration: {
    before: { mode: 'duration', remainingSeconds: 42, selectedMinutes: 1 },
    afterTrackChange: { mode: 'duration', remainingSeconds: 42, selectedMinutes: 1 },
    afterNextTick: tickSleepTimer({ mode: 'duration', remainingSeconds: 42, selectedMinutes: 1 }),
  },
};

// 4. Stats cases
const statsCases = {
  thresholds: [
    { name: 'under_3s_ignored', listenedSeconds: 2.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(2.0, 200, false, false) },
    { name: 'at_3s_skip', listenedSeconds: 3.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(3.0, 200, false, false) },
    { name: 'at_29s_skip', listenedSeconds: 29.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(29.0, 200, false, false) },
    { name: 'at_30s_ratio_015_partial', listenedSeconds: 30.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(30.0, 200, false, false) },
    { name: 'short_interlude_50pct_partial', listenedSeconds: 15.0, durationSeconds: 25, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(15.0, 25, false, false) },
    { name: 'at_40s_ratio_020_partial', listenedSeconds: 40.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(40.0, 200, false, false) },
    { name: 'at_179s_partial', listenedSeconds: 179.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(179.0, 200, false, false) },
    { name: 'at_180s_ratio_090_complete', listenedSeconds: 180.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(180.0, 200, false, false) },
    { name: 'short_ended_naturally_complete', listenedSeconds: 5.0, durationSeconds: 200, endedNaturally: true, isErrorSkip: false, expected: classifyListeningEvent(5.0, 200, true, false) },
    { name: 'zero_duration_30s_partial', listenedSeconds: 30.0, durationSeconds: 0, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(30.0, 0, false, false) },
    { name: 'zero_duration_29s_skip', listenedSeconds: 29.0, durationSeconds: 0, endedNaturally: false, isErrorSkip: false, expected: classifyListeningEvent(29.0, 0, false, false) },
    { name: 'error_skip_never_counts', listenedSeconds: 10.0, durationSeconds: 200, endedNaturally: false, isErrorSkip: true, expected: classifyListeningEvent(10.0, 200, false, true) },
  ],
  recordPlayRules: {
    normalLoad: true,
    repeatOneLoop: true,
    recoveryLoad: false,
    prefetchHitActivated: true,
  },
};

// 5. Autoplay & Prefetch cases
const autoplayPrefetchCases = {
  prefetchTtlMs: 240000,
  ttlChecks: [
    { ageMs: 239999, expectedFresh: true },
    { ageMs: 240000, expectedFresh: false },
    { ageMs: 300000, expectedFresh: false },
  ],
  prefetchTriggers: [
    { name: 'not_playing', input: { isPlaying: false, repeatMode: 'off', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: false, repeatMode: 'off', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 1 }) },
    { name: 'repeat_one', input: { isPlaying: true, repeatMode: 'one', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'one', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 1 }) },
    { name: 'zero_duration', input: { isPlaying: true, repeatMode: 'off', duration: 0, currentTime: 10, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 0, currentTime: 10, currentIndex: 0, nextIdx: 1 }) },
    { name: 'no_next_track', input: { isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: -1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: -1 }) },
    { name: 'next_is_current', input: { isPlaying: true, repeatMode: 'all', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 0 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'all', duration: 200, currentTime: 190, currentIndex: 0, nextIdx: 0 }) },
    { name: 'early_no_trigger', input: { isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 149, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 149, currentIndex: 0, nextIdx: 1 }) },
    { name: 'ratio_75pct_triggers', input: { isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 150, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 200, currentTime: 150, currentIndex: 0, nextIdx: 1 }) },
    { name: 'remaining_15s_triggers_short_track', input: { isPlaying: true, repeatMode: 'off', duration: 30, currentTime: 15, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 30, currentTime: 15, currentIndex: 0, nextIdx: 1 }) },
    { name: 'remaining_15s_long_track_before_75pct', input: { isPlaying: true, repeatMode: 'off', duration: 400, currentTime: 385, currentIndex: 0, nextIdx: 1 }, expected: shouldPrefetch({ isPlaying: true, repeatMode: 'off', duration: 400, currentTime: 385, currentIndex: 0, nextIdx: 1 }) },
  ],
  endOfQueueAutoplay: [
    { name: 'autoplay_on_triggers_radio', autoplayEnabled: true, nextIdx: -1, hasCurrentTrack: true, expectedAction: 'fetchRadioAndContinue' },
    { name: 'autoplay_off_stops', autoplayEnabled: false, nextIdx: -1, hasCurrentTrack: true, expectedAction: 'stop' },
    { name: 'has_next_advances_normally', autoplayEnabled: true, nextIdx: 2, hasCurrentTrack: true, expectedAction: 'advanceQueue' },
  ],
  appendUnique: {
    existingIds: ['a', 'b'],
    candidateIds: ['b', 'c', 'a', 'd', 'c'],
    expectedQueueIds: ['a', 'b', 'c', 'd'],
    expectedAddedCount: 2,
  },
};

// 6. Party cases
const baseParty = {
  isConnected: true,
  listenAlongEnabled: true,
  currentItemTrackId: 't1',
  localTrackId: 't1',
  lastPartySyncedTrackId: 't1',
  remoteIsPlaying: true,
  localIsPlaying: true,
  loadingTrack: false,
  positionMs: 10000,
  playbackUpdatedAtMs: 100000,
  nowMs: 101000,
  ntpOffsetMs: 0,
  localPositionMs: 11000,
  userPlaybackRate: 1.0,
  lastPartyHardSeekMs: 0,
};

const partyInputs = [
  { name: 'disconnected', input: { ...baseParty, isConnected: false, userPlaybackRate: 1.25 } },
  { name: 'listen_along_off', input: { ...baseParty, listenAlongEnabled: false, userPlaybackRate: 1.25 } },
  { name: 'no_current_item_playing', input: { ...baseParty, currentItemTrackId: null, localIsPlaying: true } },
  { name: 'no_current_item_paused', input: { ...baseParty, currentItemTrackId: null, localIsPlaying: false } },
  { name: 'track_change_with_ntp_and_elapsed', input: { ...baseParty, localTrackId: 't0', lastPartySyncedTrackId: 't0', ntpOffsetMs: 200, nowMs: 102200, playbackUpdatedAtMs: 100000, positionMs: 5000 } },
  { name: 'track_change_clamped_10s', input: { ...baseParty, localTrackId: 't0', lastPartySyncedTrackId: 't0', ntpOffsetMs: 0, nowMs: 120000, playbackUpdatedAtMs: 100000, positionMs: 5000 } },
  { name: 'remote_paused_pauses_local', input: { ...baseParty, remoteIsPlaying: false, localIsPlaying: true } },
  { name: 'remote_playing_starts_local', input: { ...baseParty, remoteIsPlaying: true, localIsPlaying: false } },
  { name: 'drift_deadband_80ms', input: { ...baseParty, localPositionMs: 10920 } },
  { name: 'drift_ahead_stretch_up_250ms', input: { ...baseParty, localPositionMs: 10750 } },
  { name: 'drift_behind_stretch_down_400ms', input: { ...baseParty, localPositionMs: 11400 } },
  { name: 'drift_stretch_clamped_max_2x', input: { ...baseParty, localPositionMs: 10750, userPlaybackRate: 2.0 } },
  { name: 'drift_stretch_with_user_15x', input: { ...baseParty, localPositionMs: 10750, userPlaybackRate: 1.5 } },
  { name: 'drift_stretch_clamped_min_05x', input: { ...baseParty, localPositionMs: 11400, userPlaybackRate: 0.5 } },
  { name: 'hard_fade_seek_over_1200ms', input: { ...baseParty, localPositionMs: 9700, nowMs: 101000, lastPartyHardSeekMs: 90000 } },
  { name: 'hard_fade_seek_suppressed_cooldown', input: { ...baseParty, localPositionMs: 9700, nowMs: 101000, lastPartyHardSeekMs: 99000 } },
];

const partyCases = {
  hostHeartbeatIntervalMs: 2500,
  hostHeartbeatRequires: ['isConnected', 'isHost', 'isPlaying'],
  guestSync: partyInputs.map(({ name, input }) => ({
    name,
    input,
    expected: evaluatePartyGuestSync(input),
  })),
};

console.log(JSON.stringify({
  schemaVersion: 1,
  queueCases,
  shuffleCases,
  sleepTimerCases,
  statsCases,
  autoplayPrefetchCases,
  partyCases,
}, null, 2));
`;

const built = await esbuild.build({
  stdin: {
    contents: virtualEntry,
    resolveDir: desktopRoot,
    sourcefile: 'generate_playback_golden_entry.ts',
    loader: 'ts',
  },
  bundle: true,
  platform: 'node',
  format: 'esm',
  write: false,
  target: 'node20',
});

const tmpModule = path.join(__dirname, '.tmp_golden_bundle.mjs');
fs.writeFileSync(tmpModule, built.outputFiles[0].text, 'utf8');
try {
  const { execFileSync } = await import('node:child_process');
  const jsonText = execFileSync(process.execPath, [tmpModule], {
    encoding: 'utf8',
    maxBuffer: 4 * 1024 * 1024,
  });
  const parsed = JSON.parse(jsonText);
  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  fs.writeFileSync(outPath, JSON.stringify(parsed, null, 2) + '\n', 'utf8');
  const totalVectors =
    parsed.queueCases.cycleRepeat.length +
    parsed.queueCases.insertPlayNext.length +
    parsed.queueCases.appendToQueue.length +
    parsed.queueCases.moveQueueItem.length +
    parsed.queueCases.removeQueueItem.length +
    parsed.queueCases.clearUpcomingQueue.length +
    parsed.queueCases.prevAction.length +
    parsed.queueCases.nextAction.length +
    parsed.shuffleCases.buildDeterministic.length +
    parsed.shuffleCases.toggleMidQueue.length +
    parsed.shuffleCases.mutationsWhileShuffled.length +
    parsed.shuffleCases.boundaries.length +
    parsed.sleepTimerCases.startClamping.length +
    parsed.sleepTimerCases.durationFadeSequence.length +
    3 + // endOfTrack + off + trackChange
    parsed.statsCases.thresholds.length +
    parsed.autoplayPrefetchCases.ttlChecks.length +
    parsed.autoplayPrefetchCases.prefetchTriggers.length +
    parsed.autoplayPrefetchCases.endOfQueueAutoplay.length +
    1 + // appendUnique
    parsed.partyCases.guestSync.length;
  console.log(`Generated ${outPath} (${totalVectors} golden vectors)`);
} finally {
  fs.rmSync(tmpModule, { force: true });
}
