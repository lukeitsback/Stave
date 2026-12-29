export type ThemePreference = 'system' | 'light' | 'dark';

export const THEME_STORAGE_KEY = 'stave-color-scheme';

function applyMetaColorScheme(pref: ThemePreference): void {
  if (typeof document === 'undefined') return;
  const meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
  if (!meta) return;
  meta.content = pref === 'system' ? 'light dark' : pref;
}

export function getThemePreference(): ThemePreference {
  try {
    const raw = localStorage.getItem(THEME_STORAGE_KEY);
    if (raw === 'light' || raw === 'dark') {
      return raw;
    }
  } catch {
    // Ignore storage access errors (e.g. restricted webview contexts).
  }
  return 'system';
}

export function setThemePreference(pref: ThemePreference): void {
  applyMetaColorScheme(pref);
  try {
    if (pref === 'system') {
      localStorage.removeItem(THEME_STORAGE_KEY);
    } else {
      localStorage.setItem(THEME_STORAGE_KEY, pref);
    }
  } catch {
    // Preference still applies for the current session even if persistence fails.
  }
}
