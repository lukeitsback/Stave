import type { Locale } from './types';

const numberCache = new Map<string, Intl.NumberFormat>();
const dateCache = new Map<string, Intl.DateTimeFormat>();
const collatorCache = new Map<Locale, Intl.Collator>();

function getNumberFormatter(
  locale: Locale,
  options?: Intl.NumberFormatOptions,
): Intl.NumberFormat {
  const key = options ? `${locale}:${JSON.stringify(options)}` : locale;
  let fmt = numberCache.get(key);
  if (!fmt) {
    fmt = new Intl.NumberFormat(locale, options);
    numberCache.set(key, fmt);
  }
  return fmt;
}

function getDateFormatter(
  locale: Locale,
  options: Intl.DateTimeFormatOptions,
): Intl.DateTimeFormat {
  const key = `${locale}:${JSON.stringify(options)}`;
  let fmt = dateCache.get(key);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat(locale, options);
    dateCache.set(key, fmt);
  }
  return fmt;
}

export function formatNumber(
  value: number,
  locale: Locale,
  options?: Intl.NumberFormatOptions,
): string {
  const safe = Number.isFinite(value) ? value : 0;
  return getNumberFormatter(locale, options).format(safe);
}

export function formatDecimal(
  value: number,
  locale: Locale,
  fractionDigits = 1,
): string {
  const safe = Number.isFinite(value) ? value : 0;
  return getNumberFormatter(locale, {
    minimumFractionDigits: fractionDigits,
    maximumFractionDigits: fractionDigits,
  }).format(safe);
}

export function formatPercent(value: number, locale: Locale): string {
  const safe = Number.isFinite(value) ? Math.max(0, value) : 0;
  return getNumberFormatter(locale, {
    style: 'percent',
    maximumFractionDigits: 0,
  }).format(safe / 100);
}

export function formatDate(
  input: Date | number | string,
  locale: Locale,
  options: Intl.DateTimeFormatOptions = { dateStyle: 'medium' },
): string {
  const date = input instanceof Date ? input : new Date(input);
  if (Number.isNaN(date.getTime())) return '';
  return getDateFormatter(locale, options).format(date);
}

export function formatDateTime(
  input: Date | number | string,
  locale: Locale,
): string {
  return formatDate(input, locale, {
    dateStyle: 'short',
    timeStyle: 'short',
  });
}

const ISO_DAY_RE = /^(\d{4})-(\d{2})-(\d{2})$/;
const ISO_MONTH_RE = /^(\d{4})-(\d{2})$/;

export function formatShortMonthDay(isoDate: string, locale: Locale): string {
  const trimmed = isoDate.trim();
  const dayMatch = ISO_DAY_RE.exec(trimmed);
  if (dayMatch) {
    const year = Number(dayMatch[1]);
    const month = Number(dayMatch[2]);
    const day = Number(dayMatch[3]);
    const utcDate = new Date(Date.UTC(year, month - 1, day));
    if (Number.isNaN(utcDate.getTime())) return trimmed;
    return getDateFormatter(locale, {
      day: 'numeric',
      month: 'short',
      timeZone: 'UTC',
    }).format(utcDate);
  }
  const monthMatch = ISO_MONTH_RE.exec(trimmed);
  if (monthMatch) {
    const year = Number(monthMatch[1]);
    const month = Number(monthMatch[2]);
    const utcDate = new Date(Date.UTC(year, month - 1, 1));
    if (Number.isNaN(utcDate.getTime())) return trimmed;
    return getDateFormatter(locale, {
      month: 'short',
      year: '2-digit',
      timeZone: 'UTC',
    }).format(utcDate);
  }
  return trimmed;
}

export function compareStrings(a: string, b: string, locale: Locale): number {
  let collator = collatorCache.get(locale);
  if (!collator) {
    collator = new Intl.Collator(locale, { sensitivity: 'base' });
    collatorCache.set(locale, collator);
  }
  return collator.compare(a, b);
}
