import { describe, expect, it } from 'vitest';
import {
  artistInitials,
  buildHeroSummary,
  formatArtistCount,
  formatAvgMinutes,
  formatDayCount,
  formatDeltaPct,
  formatListeningTime,
  formatListeningTimeLong,
  formatPeakSlot,
  formatPlayCount,
  formatRankDelta,
  formatSessionCount,
  formatTrackCount,
} from '../statsFormat';
import type { ListeningStats } from '../types';

describe('statsFormat Italian formatters and helpers', () => {
  it('formats durations cleanly across seconds, minutes, and hours', () => {
    expect(formatListeningTime(0)).toBe('0 min');
    expect(formatListeningTime(45)).toBe('45 s');
    expect(formatListeningTime(1320)).toBe('22 min');
    expect(formatListeningTime(3600)).toBe('1h');
    expect(formatListeningTime(5460)).toBe('1h 31m');
    expect(formatListeningTimeLong(45)).toBe('45 secondi');
    expect(formatListeningTimeLong(60)).toBe('1 minuto');
    expect(formatListeningTimeLong(1380)).toBe('23 minuti');
    expect(formatListeningTimeLong(3600)).toBe('1 ora');
    expect(formatListeningTimeLong(7320)).toBe('2 ore e 2 minuti');
    expect(formatAvgMinutes(0)).toBe('0 min');
    expect(formatAvgMinutes(42)).toBe('42 s');
    expect(formatAvgMinutes(450)).toBe('7,5 min');
  });

  it('pluralizes Italian nouns accurately', () => {
    expect(formatPlayCount(0)).toBe('0 ascolti');
    expect(formatPlayCount(1)).toBe('1 ascolto');
    expect(formatPlayCount(4)).toBe('4 ascolti');
    expect(formatTrackCount(1)).toBe('1 brano');
    expect(formatTrackCount(5)).toBe('5 brani');
    expect(formatArtistCount(1)).toBe('1 artista');
    expect(formatArtistCount(3)).toBe('3 artisti');
    expect(formatDayCount(1)).toBe('1 giorno');
    expect(formatDayCount(11)).toBe('11 giorni');
    expect(formatSessionCount(1)).toBe('1 sessione');
    expect(formatSessionCount(6)).toBe('6 sessioni');
  });

  it('formats deltas, rank deltas, peak labels, and initials', () => {
    expect(formatDeltaPct(100, null)).toBe('Primo periodo');
    expect(formatDeltaPct(100, 0)).toBe('Nuovo');
    expect(formatDeltaPct(120, 100)).toBe('+20% vs prec.');
    expect(formatDeltaPct(80, 100)).toBe('-20% vs prec.');
    expect(formatDeltaPct(100, 100)).toBe('= vs prec.');
    expect(formatRankDelta(null, true)).toBe('NUOVO');
    expect(formatRankDelta(2, false)).toBe('▲2');
    expect(formatRankDelta(-1, false)).toBe('▼1');
    expect(formatRankDelta(0, false)).toBe('=');
    expect(formatPeakSlot(5, 3)).toBe('Sabato · Sera (18–24)');
    expect(formatPeakSlot(null, null)).toBe('Nessun dato sufficiente');
    expect(artistInitials('tha Supreme')).toBe('TS');
    expect(artistInitials('Lazza')).toBe('La');
  });

  it('builds cohesive hero copy for scarce data', () => {
    const sample: ListeningStats = {
      totalSeconds: 1427,
      totalPlays: 12,
      uniqueTracks: 11,
      uniqueArtists: 2,
      completedPlays: 8,
      skippedPlays: 9,
      completionRatePct: 66.7,
      skipRatePct: 42.9,
      sessionCount: 6,
      avgSessionSeconds: 237,
      currentStreakDays: 2,
      longestStreakDays: 2,
      activeDays: 2,
      periodDays: 30,
      hasAnyHistoricalPlays: true,
      previousPeriod: null,
      activityGranularity: 'day',
      activityAvgSeconds: 47,
      heatmap: [],
      peakDayOfWeek: 1,
      peakSlot: 3,
      topArtists: [
        {
          artist: 'tha Supreme',
          artistId: '11621109',
          imageUrl: '',
          playCount: 10,
          totalSeconds: 1179,
          sharePct: 82.6,
          rankDelta: null,
          isNew: false,
          uniqueTracks: 9,
        },
      ],
      topTracks: [],
      topAlbums: [],
      dailyMinutes: [],
      discovery: {
        newArtistsCount: 2,
        newTracksCount: 11,
        replayPlays: 1,
        replaySharePct: 8.3,
        mostRepeatedInDay: null,
      },
    };
    const hero = buildHeroSummary(sample, 30);
    expect(hero.eyebrow).toBe('SINTESI DEL PERIODO · ULTIMI 30 GIORNI');
    expect(hero.headline).toContain('23 minuti');
    expect(hero.headline).toContain('tha Supreme');
    expect(hero.subline).toContain('83% del tuo ascolto');
    expect(hero.subline).toContain('12 riproduzioni valide');
    expect(hero.subline).toContain('6 sessioni');
    expect(hero.subline).toContain('serie di 2 giorni');
  });

  it('formats English stats copy, plurals, decimals, and deltas', () => {
    expect(formatListeningTimeLong(45, 'en')).toBe('45 seconds');
    expect(formatListeningTimeLong(60, 'en')).toBe('1 minute');
    expect(formatListeningTimeLong(7320, 'en')).toBe('2 hours and 2 minutes');
    expect(formatAvgMinutes(450, 'en')).toBe('7.5 min');
    expect(formatPlayCount(1, 'en')).toBe('1 play');
    expect(formatPlayCount(4, 'en')).toBe('4 plays');
    expect(formatTrackCount(1, 'en')).toBe('1 track');
    expect(formatTrackCount(5, 'en')).toBe('5 tracks');
    expect(formatDeltaPct(100, null, 'en')).toBe('First period');
    expect(formatDeltaPct(120, 100, 'en')).toBe('+20% vs prev.');
    expect(formatRankDelta(null, true, 'en')).toBe('NEW');
    expect(formatPeakSlot(5, 3, 'en')).toBe('Saturday · Evening (18–24)');
    expect(formatPeakSlot(null, null, 'en')).toBe('Not enough data');
  });
});
