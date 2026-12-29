import { describe, expect, it } from 'vitest';
import { en } from '../i18n/locales/en';
import { it as itDict } from '../i18n/locales/it';
import { isPluralMessage } from '../i18n/core';
import type { MessageEntry } from '../i18n/types';

const SRC_TS_AND_SVELTE = import.meta.glob(
  ['../../**/*.ts', '../../**/*.svelte'],
  { query: '?raw', import: 'default', eager: true },
) as Record<string, string>;

const RUST_SOURCES = import.meta.glob('../../../src-tauri/src/**/*.rs', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>;

function stripCommentsFromJs(source: string): string {
  return source
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/^\s*\/\/.*$/gm, '');
}

function stripRustCommentsAndTests(source: string): string {
  const lines = source.split(/\r?\n/);
  const kept: string[] = [];
  let inCfgTest = false;
  let inBlockComment = false;
  for (const rawLine of lines) {
    if (rawLine.includes('#[cfg(test)]')) {
      inCfgTest = true;
    }
    if (inCfgTest) continue;
    let line = rawLine;
    if (inBlockComment) {
      const end = line.indexOf('*/');
      if (end === -1) continue;
      line = line.slice(end + 2);
      inBlockComment = false;
    }
    const stripped = line.trim();
    if (stripped.startsWith('//')) continue;
    line = line.replace(/\/\*[\s\S]*?\*\//g, '');
    const open = line.indexOf('/*');
    if (open !== -1) {
      line = line.slice(0, open);
      inBlockComment = true;
    }
    kept.push(line);
  }
  return kept.join('\n');
}

function extractPlaceholders(template: string): string[] {
  const names = new Set<string>();
  const re = /\{([a-zA-Z0-9_]+)\}/g;
  let match: RegExpExecArray | null;
  while ((match = re.exec(template)) !== null) {
    names.add(match[1]);
  }
  return [...names].sort();
}

function isSkippedSrcPath(relPath: string): boolean {
  return (
    relPath.includes('/locales/') ||
    relPath.includes('/__tests__/') ||
    relPath.includes('/styles/')
  );
}

const ITALIAN_UI_WORD_RE =
  /\b(riproduzione|riproduci|precedente|successivo|impostazioni|libreria|cerca brani|nessun brano|nessun ascolto|nessuna playlist|brani preferiti|coda svuotata|aggiunto alla coda|ripetizione|ripeti tutto|ripeti brano|riapertura|esci|mostra stave|scegli copertina|esporta playlist|connessione al relay|stanza party|non sei connesso|errore stream|impossibile avviare|recupero stream|scaduto|annullato|arrestato|consecutivi|non valido|non valida|richiesto https|troppo grande|illeggibile|salvare nel keyring|lettura keyring|rimozione keyring|corrotte|mancante nel cookie|caratteri non validi|inserisci la stringa|inserisci un codice|motore host|accesso rifiutato|artisti preferiti|ascolti recenti|salva backup|importa backup|cartelle locali|copia codice|lascia stanza|crea stanza|entra in stanza|sconosciuto|sconosciuta)\b/i;

// Known protocol/backend literal strings intentionally matched for localization mapping.
const ALLOWED_ITALIAN_LITERALS = new Set([
  'Artista sconosciuto',
  'Brano sconosciuto',
  "L'host ha terminato la sessione Party.",
  'Italiana',
  'Classica',
]);

describe('i18n lint guard', () => {
  it('discovers source files via Vite raw globs', () => {
    expect(Object.keys(SRC_TS_AND_SVELTE).length).toBeGreaterThan(20);
    expect(Object.keys(RUST_SOURCES).length).toBeGreaterThan(10);
  });

  it('enforces non-empty values, exact parity, and user-approved EN copy tweaks', () => {
    const itKeys = Object.keys(itDict).sort();
    const enKeys = Object.keys(en).sort();
    expect(enKeys).toEqual(itKeys);

    for (const key of itKeys as Array<keyof typeof itDict>) {
      const itEntry: MessageEntry = itDict[key];
      const enEntry: MessageEntry = en[key];
      expect(isPluralMessage(enEntry), `shape mismatch for ${key}`).toBe(
        isPluralMessage(itEntry),
      );
      if (isPluralMessage(itEntry) && isPluralMessage(enEntry)) {
        expect(itEntry.one.trim().length, `empty it.one for ${key}`).toBeGreaterThan(0);
        expect(itEntry.other.trim().length, `empty it.other for ${key}`).toBeGreaterThan(0);
        expect(enEntry.one.trim().length, `empty en.one for ${key}`).toBeGreaterThan(0);
        expect(enEntry.other.trim().length, `empty en.other for ${key}`).toBeGreaterThan(0);
        expect(extractPlaceholders(enEntry.one), `placeholders .one for ${key}`).toEqual(
          extractPlaceholders(itEntry.one),
        );
        expect(extractPlaceholders(enEntry.other), `placeholders .other for ${key}`).toEqual(
          extractPlaceholders(itEntry.other),
        );
      } else if (typeof itEntry === 'string' && typeof enEntry === 'string') {
        expect(itEntry.trim().length, `empty it for ${key}`).toBeGreaterThan(0);
        expect(enEntry.trim().length, `empty en for ${key}`).toBeGreaterThan(0);
        expect(extractPlaceholders(enEntry), `placeholders for ${key}`).toEqual(
          extractPlaceholders(itEntry),
        );
      }
    }

    // 4 user-approved EN copy tweaks
    expect(en['home.dailyMix.3.subtitle']).toBe('Liked & rediscoveries');
    expect(en['stats.hero.playTop']).toBe('Play your top tracks');
    expect(en['settings.closeToTray.label']).toBe('Close to system tray');
    expect(en['settings.discord.sub']).toContain('does nothing if Discord is closed');
  });

  it('forbids hardcoded Italian locale formatting in TS/Svelte sources', () => {
    const forbidden: Array<{ name: string; re: RegExp }> = [
      { name: "toLocaleString('it", re: /toLocale(?:Date|Time)?String\s*\(\s*['"]it/i },
      { name: "localeCompare(...'it'", re: /\.localeCompare\s*\([^)]*['"]it/i },
      {
        name: ".toFixed(...).replace('.', ',')",
        re: /\.toFixed\s*\([^)]*\)\s*\.replace\s*\(\s*['"]\.['"]\s*,\s*['"],['"]\s*\)/,
      },
    ];

    const violations: string[] = [];
    for (const [rel, raw] of Object.entries(SRC_TS_AND_SVELTE)) {
      if (isSkippedSrcPath(rel)) continue;
      const content = stripCommentsFromJs(raw);
      for (const rule of forbidden) {
        if (rule.re.test(content)) {
          violations.push(`${rel}: ${rule.name}`);
        }
      }
    }
    expect(violations).toEqual([]);
  });

  it('forbids hardcoded Italian UI strings in Svelte markup and attributes', () => {
    const attrRe = /(?:aria-label|title|placeholder)\s*=\s*"([^"]+)"/g;
    const textNodeRe = />([^<{}\n]{3,})</g;
    const violations: string[] = [];

    for (const [rel, raw] of Object.entries(SRC_TS_AND_SVELTE)) {
      if (!rel.endsWith('.svelte') || isSkippedSrcPath(rel)) continue;
      const content = stripCommentsFromJs(raw);

      let m: RegExpExecArray | null;
      while ((m = attrRe.exec(content)) !== null) {
        const val = m[1].trim();
        if (ALLOWED_ITALIAN_LITERALS.has(val)) continue;
        if (ITALIAN_UI_WORD_RE.test(val)) {
          violations.push(`${rel} [attr]: "${val}"`);
        }
      }

      const markupOnly = content
        .replace(/<script[\s\S]*?<\/script>/g, '')
        .replace(/<style[\s\S]*?<\/style>/g, '');
      while ((m = textNodeRe.exec(markupOnly)) !== null) {
        const val = m[1].trim();
        if (!val || ALLOWED_ITALIAN_LITERALS.has(val)) continue;
        if (ITALIAN_UI_WORD_RE.test(val)) {
          violations.push(`${rel} [text]: "${val}"`);
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it('forbids hardcoded Italian UI strings in Rust desktop source outside i18n.rs', () => {
    const strRe = /"([^"\\]*(?:\\.[^"\\]*)*)"/g;
    const violations: string[] = [];

    for (const [rel, raw] of Object.entries(RUST_SOURCES)) {
      if (rel.endsWith('/i18n.rs')) continue;
      const content = stripRustCommentsAndTests(raw);
      let m: RegExpExecArray | null;
      while ((m = strRe.exec(content)) !== null) {
        const val = m[1];
        if (ALLOWED_ITALIAN_LITERALS.has(val)) continue;
        if (ITALIAN_UI_WORD_RE.test(val)) {
          violations.push(`${rel}: "${val}"`);
        }
      }
    }

    expect(violations).toEqual([]);
  });
});
