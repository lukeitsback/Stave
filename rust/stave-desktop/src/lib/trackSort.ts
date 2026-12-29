import { compareStrings } from './i18n/format';
import type { Locale } from './i18n/types';
import type { Track } from './types';

export type TrackSortKey =
  | 'default'
  | 'title'
  | 'artist'
  | 'durationAsc'
  | 'durationDesc'
  | 'recent';

export const TRACK_SORT_OPTIONS: ReadonlyArray<{ value: TrackSortKey; label: string }> = [
  { value: 'default', label: 'Predefinito' },
  { value: 'title', label: 'Titolo (A–Z)' },
  { value: 'artist', label: 'Artista (A–Z)' },
  { value: 'durationAsc', label: 'Durata (breve)' },
  { value: 'durationDesc', label: 'Durata (lunga)' },
  { value: 'recent', label: 'Più recenti' },
];

export function sortTracks(
  tracks: readonly Track[],
  key: TrackSortKey,
  locale: Locale = 'it',
): Track[] {
  if (key === 'default') return [...tracks];
  const copy = [...tracks];
  copy.sort((a, b) => {
    switch (key) {
      case 'title':
        return compareStrings(a.title, b.title, locale);
      case 'artist':
        return (
          compareStrings(a.artist, b.artist, locale) ||
          compareStrings(a.title, b.title, locale)
        );
      case 'durationAsc':
        return a.durationSeconds - b.durationSeconds;
      case 'durationDesc':
        return b.durationSeconds - a.durationSeconds;
      case 'recent':
        return (b.addedAt || 0) - (a.addedAt || 0);
    }
  });
  return copy;
}
