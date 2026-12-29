import { translateFromDict } from './core';
import { t, translateDynamic } from './index.svelte';
import type { Locale, MessageEntry } from './types';

export const I18N_MSG_PREFIX = 'stave_i18n:';

export interface NativeLocaleStrings {
  trayPaused: string;
  trayReopening: string;
  trayPlayPause: string;
  trayPlay: string;
  trayPause: string;
  trayPrev: string;
  trayNext: string;
  trayShow: string;
  trayQuit: string;
  trayStoppedTitle: string;
  dialogChooseCover: string;
  dialogImagesFilter: string;
  dialogExportM3u: string;
  dialogM3uFilter: string;
  dialogPlaylistFilter: string;
  importedPlaylistTitle: string;
  discordPlayingFallback: string;
}

export function buildNativeLocaleStrings(): NativeLocaleStrings {
  return {
    trayPaused: t('native.trayPaused'),
    trayReopening: t('native.trayReopening'),
    trayPlayPause: t('native.trayPlayPause'),
    trayPlay: t('native.trayPlay'),
    trayPause: t('native.trayPause'),
    trayPrev: t('native.trayPrev'),
    trayNext: t('native.trayNext'),
    trayShow: t('native.trayShow'),
    trayQuit: t('native.trayQuit'),
    trayStoppedTitle: t('native.trayStoppedTitle'),
    dialogChooseCover: t('native.dialogChooseCover'),
    dialogImagesFilter: t('native.dialogImagesFilter'),
    dialogExportM3u: t('native.dialogExportM3u'),
    dialogM3uFilter: t('native.dialogM3uFilter'),
    dialogPlaylistFilter: t('native.dialogPlaylistFilter'),
    importedPlaylistTitle: t('native.importedPlaylistTitle'),
    discordPlayingFallback: t('native.discordPlayingFallback'),
  };
}

function unescapeParamValue(raw: string): string {
  return raw
    .replace(/%0A/g, '\n')
    .replace(/%0D/g, '\r')
    .replace(/%3D/g, '=')
    .replace(/%7C/g, '|')
    .replace(/%25/g, '%');
}

export function parseEncodedRustMessage(raw: string): {
  key: string;
  params: Record<string, string | number>;
} | null {
  if (!raw.startsWith(I18N_MSG_PREFIX)) return null;
  const body = raw.slice(I18N_MSG_PREFIX.length);
  const parts = body.split('|');
  const key = (parts[0] ?? '').trim();
  if (!key) return null;
  const params: Record<string, string | number> = {};
  for (let i = 1; i < parts.length; i += 1) {
    const part = parts[i] ?? '';
    const eqIdx = part.indexOf('=');
    if (eqIdx <= 0) continue;
    const paramKey = part.slice(0, eqIdx);
    const paramVal = unescapeParamValue(part.slice(eqIdx + 1));
    if (paramKey === 'count') {
      const asNum = Number(paramVal);
      params[paramKey] = Number.isFinite(asNum) ? asNum : 0;
    } else {
      params[paramKey] = paramVal;
    }
  }
  return { key, params };
}

export function decodeRustMessage(raw: string): string {
  const parsed = parseEncodedRustMessage(raw);
  if (!parsed) return raw;
  return translateDynamic(parsed.key, parsed.params);
}

export function decodeRustMessageWithDict(
  raw: string,
  dict: Record<string, MessageEntry>,
  fallbackDict: Record<string, MessageEntry> | null,
  locale: Locale,
  pseudo = false,
): string {
  const parsed = parseEncodedRustMessage(raw);
  if (!parsed) return raw;
  return translateFromDict(dict, fallbackDict, parsed.key, locale, parsed.params, pseudo);
}
