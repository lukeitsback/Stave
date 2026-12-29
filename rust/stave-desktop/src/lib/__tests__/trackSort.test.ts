import { describe, expect, it } from 'vitest';
import { sortTracks } from '../trackSort';
import type { Track } from '../types';

function makeTrack(id: string, title: string, artist: string, durationSeconds: number, addedAt: number): Track {
  return {
    id,
    title,
    artist,
    album: '',
    coverUrl: '',
    durationSeconds,
    isLiked: false,
    streamUrl: null,
    albumId: null,
    artistId: null,
    addedAt,
  };
}

describe('sortTracks', () => {
  const sample = [
    makeTrack('1', 'Zeta', 'Marco', 210, 100),
    makeTrack('2', 'Alfa', 'Luca', 120, 300),
    makeTrack('3', 'Beta', 'Luca', 300, 200),
  ];

  it('preserves original order on default without mutating input', () => {
    const out = sortTracks(sample, 'default');
    expect(out.map((t) => t.id)).toEqual(['1', '2', '3']);
    expect(out).not.toBe(sample);
  });

  it('sorts by title, artist (tie-break title), duration, and recent', () => {
    expect(sortTracks(sample, 'title').map((t) => t.id)).toEqual(['2', '3', '1']);
    expect(sortTracks(sample, 'artist').map((t) => t.id)).toEqual(['2', '3', '1']);
    expect(sortTracks(sample, 'durationAsc').map((t) => t.id)).toEqual(['2', '1', '3']);
    expect(sortTracks(sample, 'durationDesc').map((t) => t.id)).toEqual(['3', '1', '2']);
    expect(sortTracks(sample, 'recent').map((t) => t.id)).toEqual(['2', '3', '1']);
    expect(sortTracks(sample, 'title', 'en').map((t) => t.id)).toEqual(['2', '3', '1']);
  });
});
