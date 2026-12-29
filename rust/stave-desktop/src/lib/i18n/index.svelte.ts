import {
  normalizeLocalePreference,
  resolveLocale,
  translateFromDict,
} from './core';
import {
  compareStrings,
  formatDate,
  formatDateTime,
  formatDecimal,
  formatNumber,
  formatPercent,
  formatShortMonthDay,
} from './format';
import type { ItMessages, MessageKey } from './locales/it';
import {
  LOCALE_STORAGE_KEY,
  type Locale,
  type LocalePreference,
  type MessageEntry,
  type MessageParams,
} from './types';

export type { Locale, LocalePreference, MessageKey };

const PSEUDO_ALLOWED =
  import.meta.env.DEV || import.meta.env.VITE_STAVE_E2E === '1';

const LOCALE_LOADERS: Record<Locale, () => Promise<Record<string, MessageEntry>>> = {
  it: () => import('./locales/it').then((m) => m.it),
  en: () => import('./locales/en').then((m) => m.en),
};

const loadedDicts: Partial<Record<Locale, Record<string, MessageEntry>>> = {};
let fallbackDict: Record<string, MessageEntry> | null = null;
let loadSeq = 0;

let localePreference = $state<LocalePreference>('system');
let resolvedLocale = $state<Locale>('en');
let pseudoMode = $state(false);
let activeDict = $state<Record<string, MessageEntry>>({});

function readNavigatorLanguages(): readonly string[] | string | null {
  if (typeof navigator === 'undefined') return null;
  if (Array.isArray(navigator.languages) && navigator.languages.length > 0) {
    return navigator.languages;
  }
  return navigator.language ?? null;
}

export function getStoredLocalePreference(): LocalePreference {
  try {
    const raw = localStorage.getItem(LOCALE_STORAGE_KEY);
    return normalizeLocalePreference(raw);
  } catch {
    return 'system';
  }
}

export function storeLocalePreference(pref: LocalePreference): void {
  try {
    if (pref === 'system') {
      localStorage.removeItem(LOCALE_STORAGE_KEY);
    } else {
      localStorage.setItem(LOCALE_STORAGE_KEY, pref);
    }
  } catch {
    // Preference still applies for the current session even if persistence fails.
  }
}

export function applyDocumentLang(locale: Locale): void {
  if (typeof document === 'undefined') return;
  document.documentElement.lang = locale;
}

async function loadLocaleDict(locale: Locale): Promise<Record<string, MessageEntry>> {
  const cached = loadedDicts[locale];
  if (cached) return cached;
  const loaded = await LOCALE_LOADERS[locale]();
  loadedDicts[locale] = loaded;
  if (locale === 'it' && !fallbackDict) {
    fallbackDict = loaded;
  }
  return loaded;
}

export async function initI18n(): Promise<Locale> {
  const pref = getStoredLocalePreference();
  const nextLocale = resolveLocale(pref, readNavigatorLanguages());
  const seq = ++loadSeq;
  const dict = await loadLocaleDict(nextLocale);
  if (seq === loadSeq) {
    localePreference = pref;
    resolvedLocale = nextLocale;
    activeDict = dict;
    applyDocumentLang(nextLocale);
  }
  return resolvedLocale;
}

export async function setLocalePreference(pref: LocalePreference): Promise<Locale> {
  const normalized = normalizeLocalePreference(pref);
  const nextLocale = resolveLocale(normalized, readNavigatorLanguages());
  storeLocalePreference(normalized);
  localePreference = normalized;
  const seq = ++loadSeq;
  const dict = await loadLocaleDict(nextLocale);
  if (seq === loadSeq) {
    resolvedLocale = nextLocale;
    activeDict = dict;
    applyDocumentLang(nextLocale);
  }
  return resolvedLocale;
}

export function setPseudoLocale(enabled: boolean): void {
  if (!PSEUDO_ALLOWED) return;
  pseudoMode = Boolean(enabled);
}

export function getLocalePreference(): LocalePreference {
  return localePreference;
}

export function getLocale(): Locale {
  return resolvedLocale;
}

export function isPseudoLocale(): boolean {
  return pseudoMode;
}

export function t<K extends MessageKey>(
  key: K,
  ...args: MessageParams<ItMessages[K]> extends undefined
    ? []
    : [params: MessageParams<ItMessages[K]>]
): string {
  const params = args[0] as Record<string, string | number> | undefined;
  return translateFromDict(
    activeDict,
    fallbackDict,
    key,
    resolvedLocale,
    params,
    pseudoMode,
  );
}

export function translateDynamic(
  key: string,
  params?: Record<string, string | number>,
  safeFallback?: string,
): string {
  return translateFromDict(
    activeDict,
    fallbackDict,
    key,
    resolvedLocale,
    params,
    pseudoMode,
    safeFallback,
  );
}

export function fmtNumber(
  value: number,
  options?: Intl.NumberFormatOptions,
): string {
  return formatNumber(value, resolvedLocale, options);
}

export function fmtDecimal(value: number, fractionDigits = 1): string {
  return formatDecimal(value, resolvedLocale, fractionDigits);
}

export function fmtPercent(value: number): string {
  return formatPercent(value, resolvedLocale);
}

export function fmtDate(
  input: Date | number | string,
  options?: Intl.DateTimeFormatOptions,
): string {
  return formatDate(input, resolvedLocale, options);
}

export function fmtDateTime(input: Date | number | string): string {
  return formatDateTime(input, resolvedLocale);
}

export function fmtShortMonthDay(isoDate: string): string {
  return formatShortMonthDay(isoDate, resolvedLocale);
}

export function compareLocaleStrings(a: string, b: string): number {
  return compareStrings(a, b, resolvedLocale);
}
