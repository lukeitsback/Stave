import { t } from './index.svelte';
import type { DailyMix } from '../types';

export function localizeDailyMix(mix: DailyMix): {
  title: string;
  subtitle: string;
  accentLabel: string;
} {
  switch (mix.id) {
    case 'daily_mix_1':
      return {
        title: t('home.dailyMix.1.title'),
        subtitle: t('home.dailyMix.1.subtitle'),
        accentLabel: t('home.dailyMix.1.accent'),
      };
    case 'daily_mix_2':
      return {
        title: t('home.dailyMix.2.title'),
        subtitle: t('home.dailyMix.2.subtitle'),
        accentLabel: t('home.dailyMix.2.accent'),
      };
    case 'daily_mix_3':
      return {
        title: t('home.dailyMix.3.title'),
        subtitle: t('home.dailyMix.3.subtitle'),
        accentLabel: t('home.dailyMix.3.accent'),
      };
    case 'daily_mix_4':
      return {
        title: t('home.dailyMix.4.title'),
        subtitle: t('home.dailyMix.4.subtitle'),
        accentLabel: t('home.dailyMix.4.accent'),
      };
    default:
      return {
        title: mix.title,
        subtitle: mix.subtitle,
        accentLabel: mix.accentLabel,
      };
  }
}

export function localizeFallbackMetadata(value: string): string {
  if (value === 'Artista sconosciuto' || value === 'Unknown Artist') {
    return t('catalog.unknownArtist');
  }
  if (value === 'Brano sconosciuto' || value === 'Unknown Track') {
    return t('catalog.unknownTrack');
  }
  return value;
}
