import { describe, expect, it } from 'vitest';
import { buildAndFilterPaletteItems, type PaletteItem } from '../commandPalette';

describe('commandPalette', () => {
  const commands: PaletteItem[] = [
    { id: 'cmd:eq', kind: 'command', title: 'Apri Equalizzatore', subtitle: 'Audio DSP', keywords: 'eq bassi' },
    { id: 'cmd:party', kind: 'command', title: 'Stave Party', subtitle: 'Ascolto sincronizzato' },
  ];

  it('ranks accent-insensitive matches and appends global catalog search', () => {
    const tracks = [
      {
        id: 't1',
        title: 'Caffé Amaro',
        artist: 'Artista Test',
        album: '',
        coverUrl: '',
        durationSeconds: 180,
        isLiked: true,
        streamUrl: null,
        albumId: null,
        artistId: null,
        addedAt: 0,
      },
    ];
    const results = buildAndFilterPaletteItems('caffe', commands, [], [], tracks);
    expect(results[0].id).toBe('trk:t1');
    expect(results[results.length - 1].kind).toBe('search');
    expect(results[results.length - 1].query).toBe('caffe');
  });

  it('matches command keywords cleanly', () => {
    const results = buildAndFilterPaletteItems('bassi', commands, [], [], []);
    expect(results[0].id).toBe('cmd:eq');
  });
});
