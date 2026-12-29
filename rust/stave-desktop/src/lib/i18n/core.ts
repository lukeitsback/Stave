import { toPseudoLocale } from './pseudo';
import type { Locale, LocalePreference, MessageEntry, PluralMessage } from './types';

const pluralRulesCache = new Map<Locale, Intl.PluralRules>();

function getPluralRules(locale: Locale): Intl.PluralRules {
  let rules = pluralRulesCache.get(locale);
  if (!rules) {
    rules = new Intl.PluralRules(locale);
    pluralRulesCache.set(locale, rules);
  }
  return rules;
}

export function normalizeLocalePreference(raw: unknown): LocalePreference {
  if (typeof raw !== 'string') return 'system';
  const normalized = raw.trim().toLowerCase();
  if (normalized === 'it' || normalized === 'en') {
    return normalized;
  }
  return 'system';
}

export function resolveSystemLocale(
  navLanguages?: readonly string[] | string | null,
): Locale {
  const candidates: readonly string[] =
    typeof navLanguages === 'string'
      ? [navLanguages]
      : Array.isArray(navLanguages)
        ? navLanguages
        : [];
  const first = candidates.find((entry) => typeof entry === 'string' && entry.trim().length > 0);
  if (!first) return 'en';
  const tag = first.trim().toLowerCase();
  if (tag === 'it' || tag.startsWith('it-') || tag.startsWith('it_')) {
    return 'it';
  }
  return 'en';
}

export function resolveLocale(
  pref: LocalePreference,
  navLanguages?: readonly string[] | string | null,
): Locale {
  if (pref === 'it' || pref === 'en') {
    return pref;
  }
  return resolveSystemLocale(navLanguages);
}

export function interpolate(
  template: string,
  params?: Record<string, string | number>,
): string {
  return template.replace(/\{([a-zA-Z0-9_]+)\}/g, (_match, name: string) => {
    if (!params || !Object.prototype.hasOwnProperty.call(params, name)) {
      return '';
    }
    const val = params[name];
    return val === undefined || val === null ? '' : String(val);
  });
}

export function isPluralMessage(entry: MessageEntry): entry is PluralMessage {
  return typeof entry === 'object' && entry !== null && 'one' in entry && 'other' in entry;
}

export function selectPluralTemplate(
  entry: PluralMessage,
  count: number,
  locale: Locale,
): string {
  const safeCount = Number.isFinite(count) ? count : 0;
  if (safeCount === 0 && entry.zero !== undefined) {
    return entry.zero;
  }
  const category = getPluralRules(locale).select(safeCount);
  switch (category) {
    case 'zero':
      return entry.zero ?? entry.other;
    case 'one':
      return entry.one;
    case 'few':
      return entry.few ?? entry.other;
    case 'many':
      return entry.many ?? entry.other;
    default:
      return entry.other;
  }
}

export function formatEntry(
  entry: MessageEntry,
  locale: Locale,
  params?: Record<string, string | number>,
  pseudo = false,
): string {
  const template = isPluralMessage(entry)
    ? selectPluralTemplate(
        entry,
        typeof params?.count === 'number' ? params.count : Number(params?.count ?? 0),
        locale,
      )
    : entry;
  const rendered = pseudo ? toPseudoLocale(template) : template;
  return interpolate(rendered, params);
}

export function translateFromDict(
  dict: Record<string, MessageEntry>,
  fallbackDict: Record<string, MessageEntry> | null,
  key: string,
  locale: Locale,
  params?: Record<string, string | number>,
  pseudo = false,
  safeFallback?: string,
): string {
  const entry =
    (Object.prototype.hasOwnProperty.call(dict, key) ? dict[key] : undefined) ??
    (fallbackDict && Object.prototype.hasOwnProperty.call(fallbackDict, key)
      ? fallbackDict[key]
      : undefined);

  if (entry !== undefined) {
    return formatEntry(entry, locale, params, pseudo);
  }
  if (safeFallback !== undefined) {
    return pseudo ? toPseudoLocale(safeFallback) : safeFallback;
  }
  const errEntry =
    (Object.prototype.hasOwnProperty.call(dict, 'common.errorFallback')
      ? dict['common.errorFallback']
      : undefined) ??
    (fallbackDict && Object.prototype.hasOwnProperty.call(fallbackDict, 'common.errorFallback')
      ? fallbackDict['common.errorFallback']
      : undefined);
  if (errEntry !== undefined) {
    return formatEntry(errEntry, locale, undefined, pseudo);
  }
  return '';
}
