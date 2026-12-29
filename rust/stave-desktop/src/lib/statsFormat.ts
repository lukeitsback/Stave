import {
  formatDecimal,
  formatNumber,
  formatPercent as intlFormatPercent,
  formatShortMonthDay,
} from './i18n/format';
import type { Locale } from './i18n/types';
import type { DailyListeningBucket, ListeningStats } from './types';

export const DAY_NAMES_SHORT = ['Lun', 'Mar', 'Mer', 'Gio', 'Ven', 'Sab', 'Dom'] as const;
export const DAY_NAMES_LONG = [
  'Lunedì',
  'Martedì',
  'Mercoledì',
  'Giovedì',
  'Venerdì',
  'Sabato',
  'Domenica',
] as const;

const DAY_NAMES_SHORT_EN = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'] as const;
const DAY_NAMES_LONG_EN = [
  'Monday',
  'Tuesday',
  'Wednesday',
  'Thursday',
  'Friday',
  'Saturday',
  'Sunday',
] as const;

export const TIME_SLOT_LABELS = ['00–06', '06–12', '12–18', '18–24'] as const;
export const TIME_SLOT_NAMES = [
  'Notte (00–06)',
  'Mattina (06–12)',
  'Pomeriggio (12–18)',
  'Sera (18–24)',
] as const;

const TIME_SLOT_NAMES_EN = [
  'Night (00–06)',
  'Morning (06–12)',
  'Afternoon (12–18)',
  'Evening (18–24)',
] as const;

export const KPI_TOOLTIPS = {
  totalTime:
    'Tempo effettivo ascoltato nei soli play validi (esclusi gli skip < 30 s e < 50% della durata).',
  totalPlays:
    'Riproduzioni valide: almeno 30 s ascoltati, oppure ≥ 50% della durata, o fine naturale del brano.',
  uniqueTracks:
    'Brani distinti con almeno 1 riproduzione valida nel periodo (sempre ≤ riproduzioni valide).',
  uniqueArtists:
    'Artisti distinti (normalizzati senza distinzione maiuscole/minuscole) con almeno 1 riproduzione valida.',
  completionRate:
    'Quota di riproduzioni valide ascoltate fino al ≥ 90% della durata (o concluse naturalmente).',
  skipRate:
    'Percentuale di eventi registrati (≥ 3 s) interrotti prima della soglia di play valido (< 30 s e < 50%).',
  sessions:
    'Sessioni di ascolto separate da almeno 30 minuti di pausa tra la fine di un brano e il successivo.',
  streak:
    'Giorni calendario locali consecutivi con almeno 1 riproduzione valida (calcolata fino a oggi o ieri).',
} as const;

const KPI_TOOLTIPS_EN: Record<keyof typeof KPI_TOOLTIPS, string> = {
  totalTime:
    'Actual time listened across valid plays only (excluding skips under 30 s and under 50% of duration).',
  totalPlays:
    'Valid plays: at least 30 s listened, or ≥ 50% of duration, or reached natural track end.',
  uniqueTracks:
    'Distinct tracks with at least 1 valid play in the period (always ≤ valid plays).',
  uniqueArtists:
    'Distinct artists (case-insensitive) with at least 1 valid play.',
  completionRate:
    'Share of valid plays listened to at least 90% of duration (or finished naturally).',
  skipRate:
    'Percentage of recorded events (≥ 3 s) stopped before the valid play threshold (< 30 s and < 50%).',
  sessions:
    'Listening sessions separated by at least a 30-minute break between tracks.',
  streak:
    'Consecutive local calendar days with at least 1 valid play (counted up to today or yesterday).',
};

export function getDayNamesShort(locale: Locale = 'it'): readonly string[] {
  return locale === 'en' ? DAY_NAMES_SHORT_EN : DAY_NAMES_SHORT;
}

export function getDayNamesLong(locale: Locale = 'it'): readonly string[] {
  return locale === 'en' ? DAY_NAMES_LONG_EN : DAY_NAMES_LONG;
}

export function getTimeSlotNames(locale: Locale = 'it'): readonly string[] {
  return locale === 'en' ? TIME_SLOT_NAMES_EN : TIME_SLOT_NAMES;
}

export function getKpiTooltips(locale: Locale = 'it'): Record<keyof typeof KPI_TOOLTIPS, string> {
  return locale === 'en' ? KPI_TOOLTIPS_EN : KPI_TOOLTIPS;
}

export function formatListeningTime(seconds: number): string {
  const safe = Math.max(0, Math.round(seconds));
  if (safe === 0) return '0 min';
  if (safe < 60) return `${safe} s`;
  const totalMinutes = Math.floor(safe / 60);
  if (totalMinutes < 60) return `${totalMinutes} min`;
  const hours = Math.floor(totalMinutes / 60);
  const rem = totalMinutes % 60;
  return rem === 0 ? `${hours}h` : `${hours}h ${rem}m`;
}

export function formatListeningTimeLong(seconds: number, locale: Locale = 'it'): string {
  const safe = Math.max(0, Math.round(seconds));
  if (locale === 'en') {
    if (safe < 60) {
      return safe === 1 ? '1 second' : `${safe} seconds`;
    }
    const totalMinutes = Math.floor(safe / 60);
    if (totalMinutes < 60) {
      return totalMinutes === 1 ? '1 minute' : `${totalMinutes} minutes`;
    }
    const hours = Math.floor(totalMinutes / 60);
    const rem = totalMinutes % 60;
    const hourWord = hours === 1 ? '1 hour' : `${hours} hours`;
    if (rem === 0) return hourWord;
    const minWord = rem === 1 ? '1 minute' : `${rem} minutes`;
    return `${hourWord} and ${minWord}`;
  }
  if (safe < 60) {
    return safe === 1 ? '1 secondo' : `${safe} secondi`;
  }
  const totalMinutes = Math.floor(safe / 60);
  if (totalMinutes < 60) {
    return totalMinutes === 1 ? '1 minuto' : `${totalMinutes} minuti`;
  }
  const hours = Math.floor(totalMinutes / 60);
  const rem = totalMinutes % 60;
  const hourWord = hours === 1 ? '1 ora' : `${hours} ore`;
  if (rem === 0) return hourWord;
  const minWord = rem === 1 ? '1 minuto' : `${rem} minuti`;
  return `${hourWord} e ${minWord}`;
}

export function formatAvgMinutes(seconds: number, locale: Locale = 'it'): string {
  const safe = Math.max(0, seconds);
  if (safe === 0) return '0 min';
  if (safe < 60) return `${Math.round(safe)} s`;
  const mins = safe / 60;
  if (mins >= 60) return formatListeningTime(safe);
  return `${formatDecimal(mins, locale, 1)} min`;
}

export function formatPlayCount(count: number, locale: Locale = 'it'): string {
  const n = Math.max(0, Math.round(count));
  if (locale === 'en') return n === 1 ? '1 play' : `${formatNumber(n, locale)} plays`;
  return n === 1 ? '1 ascolto' : `${formatNumber(n, locale)} ascolti`;
}

export function formatTrackCount(count: number, locale: Locale = 'it'): string {
  const n = Math.max(0, Math.round(count));
  if (locale === 'en') return n === 1 ? '1 track' : `${formatNumber(n, locale)} tracks`;
  return n === 1 ? '1 brano' : `${formatNumber(n, locale)} brani`;
}

export function formatArtistCount(count: number, locale: Locale = 'it'): string {
  const n = Math.max(0, Math.round(count));
  if (locale === 'en') return n === 1 ? '1 artist' : `${formatNumber(n, locale)} artists`;
  return n === 1 ? '1 artista' : `${formatNumber(n, locale)} artisti`;
}

export function formatDayCount(count: number, locale: Locale = 'it'): string {
  const n = Math.max(0, Math.round(count));
  if (locale === 'en') return n === 1 ? '1 day' : `${formatNumber(n, locale)} days`;
  return n === 1 ? '1 giorno' : `${formatNumber(n, locale)} giorni`;
}

export function formatSessionCount(count: number, locale: Locale = 'it'): string {
  const n = Math.max(0, Math.round(count));
  if (locale === 'en') return n === 1 ? '1 session' : `${formatNumber(n, locale)} sessions`;
  return n === 1 ? '1 sessione' : `${formatNumber(n, locale)} sessioni`;
}

export function formatPercent(value: number, locale: Locale = 'it'): string {
  return intlFormatPercent(value, locale);
}

export function formatDeltaPct(
  current: number,
  previous: number | null | undefined,
  locale: Locale = 'it',
): string {
  if (previous === null || previous === undefined) {
    return locale === 'en' ? 'First period' : 'Primo periodo';
  }
  if (previous === 0) {
    return current > 0 ? (locale === 'en' ? 'New' : 'Nuovo') : '—';
  }
  const pct = Math.round(((current - previous) / previous) * 100);
  if (pct === 0) return locale === 'en' ? '= vs prev.' : '= vs prec.';
  const suffix = locale === 'en' ? 'vs prev.' : 'vs prec.';
  return pct > 0 ? `+${pct}% ${suffix}` : `${pct}% ${suffix}`;
}

export function formatDeltaPoints(
  current: number,
  previous: number | null | undefined,
): string | null {
  if (previous === null || previous === undefined) return null;
  const diff = Math.round(current - previous);
  if (diff === 0) return '=';
  return diff > 0 ? `+${diff} pt` : `${diff} pt`;
}

export function formatRankDelta(
  rankDelta: number | null | undefined,
  isNew: boolean,
  locale: Locale = 'it',
): string {
  if (isNew) return locale === 'en' ? 'NEW' : 'NUOVO';
  if (rankDelta === null || rankDelta === undefined) return '';
  if (rankDelta === 0) return '=';
  return rankDelta > 0 ? `▲${rankDelta}` : `▼${Math.abs(rankDelta)}`;
}

export function formatPeriodLabel(rangeDays: number, locale: Locale = 'it'): string {
  if (locale === 'en') {
    if (rangeDays === 7) return 'In the last 7 days';
    if (rangeDays === 30) return 'In the last 30 days';
    if (rangeDays === 90) return 'In the last 90 days';
    return 'All time';
  }
  if (rangeDays === 7) return 'Negli ultimi 7 giorni';
  if (rangeDays === 30) return 'Negli ultimi 30 giorni';
  if (rangeDays === 90) return 'Negli ultimi 90 giorni';
  return 'In tutto lo storico';
}

export function formatPeriodEyebrow(rangeDays: number, locale: Locale = 'it'): string {
  if (locale === 'en') {
    if (rangeDays === 7) return 'LAST 7 DAYS';
    if (rangeDays === 30) return 'LAST 30 DAYS';
    if (rangeDays === 90) return 'LAST 90 DAYS';
    return 'ALL TIME';
  }
  if (rangeDays === 7) return 'ULTIMI 7 GIORNI';
  if (rangeDays === 30) return 'ULTIMI 30 GIORNI';
  if (rangeDays === 90) return 'ULTIMI 90 GIORNI';
  return 'TUTTO LO STORICO';
}

export function formatPeakSlot(
  dayOfWeek: number | null,
  slot: number | null,
  locale: Locale = 'it',
): string {
  const slotNames = getTimeSlotNames(locale);
  const dayNames = getDayNamesLong(locale);
  if (slot === null || slot < 0 || slot >= slotNames.length) {
    return locale === 'en' ? 'Not enough data' : 'Nessun dato sufficiente';
  }
  const slotLabel = slotNames[slot];
  if (dayOfWeek === null || dayOfWeek < 0 || dayOfWeek >= dayNames.length) {
    return slotLabel;
  }
  return `${dayNames[dayOfWeek]} · ${slotLabel}`;
}

export function formatBucketDateLabel(
  bucket: Pick<DailyListeningBucket, 'isoDate' | 'dayKey' | 'rangeLabel'>,
  locale: Locale = 'it',
  preferRange = false,
): string {
  if (bucket.isoDate) {
    const startLabel = formatShortMonthDay(bucket.isoDate, locale);
    if (preferRange && bucket.rangeLabel && /^\d{4}-\d{2}-\d{2}$/.test(bucket.isoDate)) {
      const [y, m, d] = bucket.isoDate.split('-').map(Number);
      const endUtc = new Date(Date.UTC(y, m - 1, d + 6));
      const endIso = `${endUtc.getUTCFullYear()}-${String(endUtc.getUTCMonth() + 1).padStart(2, '0')}-${String(endUtc.getUTCDate()).padStart(2, '0')}`;
      return `${startLabel}–${formatShortMonthDay(endIso, locale)}`;
    }
    return startLabel;
  }
  return preferRange && bucket.rangeLabel ? bucket.rangeLabel : bucket.dayKey;
}

export function artistInitials(name: string): string {
  const clean = name.trim();
  if (!clean) return 'ST';
  const words = clean.split(/\s+/).filter(Boolean);
  if (words.length >= 2) {
    return `${words[0][0] ?? ''}${words[1][0] ?? ''}`.toUpperCase();
  }
  return clean.slice(0, 2);
}

export function buildHeroSummary(
  stats: ListeningStats,
  rangeDays: number,
  locale: Locale = 'it',
): {
  eyebrow: string;
  headline: string;
  subline: string;
} {
  const period = formatPeriodLabel(rangeDays, locale);
  const timeText = formatListeningTimeLong(stats.totalSeconds, locale);
  const topArtist = stats.topArtists[0];
  const topTrack = stats.topTracks[0];

  if (locale === 'en') {
    const headline = topArtist
      ? `${period}, you listened for ${timeText}, mostly ${topArtist.artist}.`
      : topTrack
        ? `${period}, you listened for ${timeText}, with ${topTrack.track.title} on top.`
        : `${period}, you listened for ${timeText}.`;

    const parts: string[] = [];
    if (topArtist && topArtist.sharePct > 0) {
      parts.push(`${formatPercent(topArtist.sharePct, locale)} of your listening`);
    }
    parts.push(
      stats.totalPlays === 1
        ? '1 valid play'
        : `${formatNumber(stats.totalPlays, locale)} valid plays`,
    );
    if (stats.sessionCount > 0) {
      parts.push(formatSessionCount(stats.sessionCount, locale));
    }
    if (stats.currentStreakDays > 0) {
      parts.push(`${stats.currentStreakDays}-day streak`);
    }

    return {
      eyebrow: `PERIOD SUMMARY · ${formatPeriodEyebrow(rangeDays, locale)}`,
      headline,
      subline: parts.join(' · '),
    };
  }

  const headline = topArtist
    ? `${period} hai ascoltato ${timeText}, soprattutto ${topArtist.artist}.`
    : topTrack
      ? `${period} hai ascoltato ${timeText}, con ${topTrack.track.title} in testa.`
      : `${period} hai ascoltato ${timeText}.`;

  const parts: string[] = [];
  if (topArtist && topArtist.sharePct > 0) {
    parts.push(`${formatPercent(topArtist.sharePct, locale)} del tuo ascolto`);
  }
  parts.push(
    stats.totalPlays === 1
      ? '1 riproduzione valida'
      : `${formatNumber(stats.totalPlays, locale)} riproduzioni valide`,
  );
  if (stats.sessionCount > 0) {
    parts.push(formatSessionCount(stats.sessionCount, locale));
  }
  if (stats.currentStreakDays > 0) {
    parts.push(`serie di ${formatDayCount(stats.currentStreakDays, locale)}`);
  }

  return {
    eyebrow: `SINTESI DEL PERIODO · ${formatPeriodEyebrow(rangeDays, locale)}`,
    headline,
    subline: parts.join(' · '),
  };
}
