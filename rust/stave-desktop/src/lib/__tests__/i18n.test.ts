import { describe, expect, it } from 'vitest';
import {
  formatEntry,
  isPluralMessage,
  normalizeLocalePreference,
  resolveLocale,
  resolveSystemLocale,
  translateFromDict,
} from '../i18n/core';
import {
  compareStrings,
  formatDecimal,
  formatNumber,
  formatPercent,
  formatShortMonthDay,
} from '../i18n/format';
import { decodeRustMessageWithDict } from '../i18n/decodeRustMessage';
import { en } from '../i18n/locales/en';
import { it as itDict } from '../i18n/locales/it';
import { toPseudoLocale } from '../i18n/pseudo';
import type { MessageEntry } from '../i18n/types';

function extractPlaceholders(template: string): string[] {
  const names = new Set<string>();
  const re = /\{([a-zA-Z0-9_]+)\}/g;
  let match: RegExpExecArray | null;
  while ((match = re.exec(template)) !== null) {
    names.add(match[1]);
  }
  return [...names].sort();
}

describe('i18n dictionaries parity', () => {
  it('has identical keys in Italian and English dictionaries', () => {
    const itKeys = Object.keys(itDict).sort();
    const enKeys = Object.keys(en).sort();
    expect(enKeys).toEqual(itKeys);
  });

  it('matches message shape and placeholder tokens for every key', () => {
    for (const key of Object.keys(itDict) as Array<keyof typeof itDict>) {
      const itEntry: MessageEntry = itDict[key];
      const enEntry: MessageEntry = en[key];
      expect(isPluralMessage(enEntry)).toBe(isPluralMessage(itEntry));
      if (isPluralMessage(itEntry) && isPluralMessage(enEntry)) {
        expect(extractPlaceholders(enEntry.one)).toEqual(extractPlaceholders(itEntry.one));
        expect(extractPlaceholders(enEntry.other)).toEqual(extractPlaceholders(itEntry.other));
      } else if (typeof itEntry === 'string' && typeof enEntry === 'string') {
        expect(extractPlaceholders(enEntry)).toEqual(extractPlaceholders(itEntry));
      }
    }
  });
});

describe('i18n locale detection & normalization', () => {
  it('normalizes stored preferences safely', () => {
    expect(normalizeLocalePreference('it')).toBe('it');
    expect(normalizeLocalePreference(' EN ')).toBe('en');
    expect(normalizeLocalePreference('fr')).toBe('system');
    expect(normalizeLocalePreference(null)).toBe('system');
  });

  it('maps it* system locales to Italian and all others to English', () => {
    expect(resolveSystemLocale(['it-IT', 'en-US'])).toBe('it');
    expect(resolveSystemLocale('it')).toBe('it');
    expect(resolveSystemLocale('it-CH')).toBe('it');
    expect(resolveSystemLocale('it_IT')).toBe('it');
    expect(resolveSystemLocale('en-US')).toBe('en');
    expect(resolveSystemLocale('en-GB')).toBe('en');
    expect(resolveSystemLocale('fr-FR')).toBe('en');
    expect(resolveSystemLocale('de-DE')).toBe('en');
    expect(resolveSystemLocale('')).toBe('en');
    expect(resolveSystemLocale([])).toBe('en');
  });

  it('respects explicit preference over system locale', () => {
    expect(resolveLocale('en', 'it-IT')).toBe('en');
    expect(resolveLocale('it', 'en-US')).toBe('it');
    expect(resolveLocale('system', 'it-IT')).toBe('it');
    expect(resolveLocale('system', 'en-US')).toBe('en');
  });
});

describe('i18n plurals & fallback', () => {
  it('formats Intl.PluralRules counts in Italian and English', () => {
    expect(formatEntry(itDict['common.tracks'], 'it', { count: 0 })).toBe('0 brani');
    expect(formatEntry(itDict['common.tracks'], 'it', { count: 1 })).toBe('1 brano');
    expect(formatEntry(itDict['common.tracks'], 'it', { count: 2 })).toBe('2 brani');
    expect(formatEntry(itDict['common.tracks'], 'it', { count: 10 })).toBe('10 brani');

    expect(formatEntry(en['common.tracks'], 'en', { count: 0 })).toBe('0 tracks');
    expect(formatEntry(en['common.tracks'], 'en', { count: 1 })).toBe('1 track');
    expect(formatEntry(en['common.tracks'], 'en', { count: 2 })).toBe('2 tracks');
    expect(formatEntry(en['common.plays'], 'en', { count: 1 })).toBe('1 play');
    expect(formatEntry(en['common.plays'], 'en', { count: 5 })).toBe('5 plays');
  });

  it('never leaks raw message keys when missing at runtime', () => {
    const out1 = translateFromDict({}, null, 'nonexistent.key', 'en');
    expect(out1).toBe('');
    expect(out1).not.toContain('nonexistent.key');

    const out2 = translateFromDict(itDict, null, 'nonexistent.key', 'it');
    expect(out2).toBe(itDict['common.errorFallback']);
    expect(out2).not.toContain('nonexistent.key');

    const out3 = translateFromDict({}, en, 'settings.title', 'it');
    expect(out3).toBe('Settings');
  });
});

describe('i18n pseudo-locale & Intl formatters', () => {
  it('wraps pseudo-localized strings, expands length, and preserves placeholders', () => {
    const source = 'Saved {count} tracks for {name}';
    const pseudo = toPseudoLocale(source);
    expect(pseudo.startsWith('[')).toBe(true);
    expect(pseudo.endsWith(']')).toBe(true);
    expect(pseudo).toContain('{count}');
    expect(pseudo).toContain('{name}');
    expect(pseudo.length).toBeGreaterThan(source.length);
  });

  it('formats numbers, decimals, percents, dates, and sorting with Intl', () => {
    expect(formatDecimal(12.34, 'it', 1)).toBe('12,3');
    expect(formatDecimal(12.34, 'en', 1)).toBe('12.3');
    expect(formatNumber(1234, 'en')).toBe('1,234');
    expect(formatPercent(75, 'en')).toBe('75%');
    expect(formatShortMonthDay('2026-03-05', 'it')).not.toBe(
      formatShortMonthDay('2026-03-05', 'en'),
    );
    expect(compareStrings('àlpha', 'beta', 'it')).toBeLessThan(0);
  });
});

describe('decodeRustMessage', () => {
  it('passes through plain strings untouched', () => {
    expect(decodeRustMessageWithDict('Plain text error', en, itDict, 'en')).toBe(
      'Plain text error',
    );
  });

  it('decodes encoded keys without and with escaped parameters', () => {
    expect(
      decodeRustMessageWithDict('stave_i18n:rust.playback.queueCleared', en, itDict, 'en'),
    ).toBe('Queue cleared');
    expect(
      decodeRustMessageWithDict('stave_i18n:rust.playback.queueCleared', itDict, en, 'it'),
    ).toBe('Coda svuotata');
    expect(
      decodeRustMessageWithDict(
        'stave_i18n:rust.updater.httpError|status=503',
        en,
        itDict,
        'en',
      ),
    ).toBe('Update check failed (HTTP 503).');
    expect(
      decodeRustMessageWithDict(
        'stave_i18n:rust.youtube.saveFailed|error=a%3Db%7Cc%25d%0Ae',
        en,
        itDict,
        'en',
      ),
    ).toBe('Failed to save to OS Keyring: a=b|c%d\ne');
  });

  it('decodes pluralized Rust messages with count via Intl.PluralRules', () => {
    expect(
      decodeRustMessageWithDict(
        'stave_i18n:rust.playback.radioStartedAdded|count=1',
        en,
        itDict,
        'en',
      ),
    ).toBe('Radio started: 1 track added');
    expect(
      decodeRustMessageWithDict(
        'stave_i18n:rust.playback.radioStartedAdded|count=5',
        en,
        itDict,
        'en',
      ),
    ).toBe('Radio started: 5 tracks added');
    expect(
      decodeRustMessageWithDict(
        'stave_i18n:rust.playback.radioStartedAdded|count=1',
        itDict,
        en,
        'it',
      ),
    ).toBe('Radio avviata: 1 brano aggiunto');
  });

  it('never leaks raw stave_i18n keys for unknown messages', () => {
    const out = decodeRustMessageWithDict('stave_i18n:rust.unknown.key', en, itDict, 'en');
    expect(out).not.toContain('stave_i18n:');
    expect(out).not.toContain('rust.unknown.key');
    expect(out).toBe(en['common.errorFallback']);
  });
});
