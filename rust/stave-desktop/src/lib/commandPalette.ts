import { compareStrings } from './i18n/format';
import type { Locale } from './i18n/types';
import type { Album, Playlist, Track } from './types';

export type PaletteItemKind = 'command' | 'playlist' | 'album' | 'track' | 'search';

export interface PaletteItem {
  id: string;
  kind: PaletteItemKind;
  title: string;
  subtitle: string;
  keywords?: string;
  actionId?: string;
  playlist?: Playlist;
  album?: Album;
  track?: Track;
  query?: string;
}

export interface PaletteFormatOptions {
  locale?: Locale;
  playlistSubtitle?: (count: number) => string;
  albumSubtitle?: (artist: string) => string;
  searchTitle?: (query: string) => string;
  searchSubtitle?: string;
}

function normalize(text: string): string {
  return text
    .toLowerCase()
    .normalize('NFD')
    .replace(/\p{Diacritic}/gu, '')
    .trim();
}

function scoreMatch(item: PaletteItem, normalizedQuery: string): number {
  if (!normalizedQuery) {
    return item.kind === 'command' ? 100 : item.kind === 'playlist' ? 80 : 60;
  }
  const title = normalize(item.title);
  const subtitle = normalize(item.subtitle);
  const keywords = normalize(item.keywords ?? '');
  if (title === normalizedQuery) return 1000;
  if (title.startsWith(normalizedQuery)) return 800;
  if (title.includes(normalizedQuery)) return 600;
  if (subtitle.includes(normalizedQuery)) return 400;
  if (keywords.includes(normalizedQuery)) return 300;
  return 0;
}

export function buildAndFilterPaletteItems(
  rawQuery: string,
  commands: readonly PaletteItem[],
  playlists: readonly Playlist[],
  savedAlbums: readonly Album[],
  tracks: readonly Track[],
  limit = 16,
  options?: PaletteFormatOptions,
): PaletteItem[] {
  const locale: Locale = options?.locale ?? 'it';
  const q = normalize(rawQuery);
  const all: PaletteItem[] = [...commands];

  for (const pl of playlists) {
    const count = pl.trackCount || pl.tracks.length;
    all.push({
      id: `pl:${pl.id}`,
      kind: 'playlist',
      title: pl.title,
      subtitle: options?.playlistSubtitle
        ? options.playlistSubtitle(count)
        : `Playlist · ${count === 1 ? '1 brano' : `${count} brani`}`,
      keywords: pl.description,
      playlist: pl,
    });
  }

  for (const album of savedAlbums) {
    all.push({
      id: `alb:${album.id}`,
      kind: 'album',
      title: album.title,
      subtitle: options?.albumSubtitle
        ? options.albumSubtitle(album.artist)
        : `Album · ${album.artist}`,
      keywords: album.releaseYear,
      album,
    });
  }

  const seenTracks = new Set<string>();
  for (const track of tracks) {
    if (seenTracks.has(track.id)) continue;
    seenTracks.add(track.id);
    all.push({
      id: `trk:${track.id}`,
      kind: 'track',
      title: track.title,
      subtitle: `${track.artist}${track.album ? ` · ${track.album}` : ''}`,
      track,
    });
  }

  const scored = all
    .map((item) => ({ item, score: scoreMatch(item, q) }))
    .filter((entry) => entry.score > 0)
    .sort((a, b) => b.score - a.score || compareStrings(a.item.title, b.item.title, locale))
    .slice(0, limit)
    .map((entry) => entry.item);

  const trimmed = rawQuery.trim();
  if (trimmed.length >= 2) {
    scored.push({
      id: `search:${trimmed}`,
      kind: 'search',
      title: options?.searchTitle
        ? options.searchTitle(trimmed)
        : `Cerca "${trimmed}" nel catalogo`,
      subtitle: options?.searchSubtitle ?? 'Apri ricerca globale',
      query: trimmed,
    });
  }

  return scored;
}
