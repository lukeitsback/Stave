import { describe, expect, it } from 'vitest';
import tokensCss from '../../styles/tokens.css?raw';

interface TokenPair {
  light: string;
  dark: string;
}

function parseHexTokenPairs(css: string): Map<string, TokenPair> {
  const map = new Map<string, TokenPair>();
  const re =
    /(--stave-[a-z0-9-]+)\s*:\s*light-dark\(\s*(#[0-9a-fA-F]{6})\s*,\s*(#[0-9a-fA-F]{6})\s*\)\s*;/g;
  let match: RegExpExecArray | null;
  while ((match = re.exec(css)) !== null) {
    map.set(match[1], {
      light: match[2].toUpperCase(),
      dark: match[3].toUpperCase(),
    });
  }
  return map;
}

function relativeLuminance(hex: string): number {
  const clean = hex.replace('#', '');
  const r = Number.parseInt(clean.slice(0, 2), 16) / 255;
  const g = Number.parseInt(clean.slice(2, 4), 16) / 255;
  const b = Number.parseInt(clean.slice(4, 6), 16) / 255;
  const linearize = (c: number) =>
    c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  return 0.2126 * linearize(r) + 0.7152 * linearize(g) + 0.0722 * linearize(b);
}

function contrastRatio(hexA: string, hexB: string): number {
  const lumA = relativeLuminance(hexA);
  const lumB = relativeLuminance(hexB);
  const lighter = Math.max(lumA, lumB);
  const darker = Math.min(lumA, lumB);
  return (lighter + 0.05) / (darker + 0.05);
}

describe('tokens.css frozen WCAG 2.1 contrast guarantees', () => {
  const css = tokensCss;
  const tokens = parseHexTokenPairs(css);

  it('contains all frozen hex token pairs in light-dark() syntax', () => {
    const requiredTokens = [
      '--stave-bg',
      '--stave-surface-low',
      '--stave-surface',
      '--stave-surface-elevated',
      '--stave-accent',
      '--stave-on-accent',
      '--stave-text-hero',
      '--stave-text-primary',
      '--stave-text-secondary',
      '--stave-text-tertiary',
      '--stave-disabled-bg',
      '--stave-disabled-fg',
      '--stave-control-border',
      '--stave-slider-track',
      '--stave-slider-track-elevated',
      '--stave-focus-ring',
      '--stave-destructive',
      '--stave-on-destructive',
    ];
    for (const name of requiredTokens) {
      expect(tokens.has(name), `missing token ${name}`).toBe(true);
    }
  });

  it('meets WCAG 2.1 AA contrast for all text, disabled, and destructive pairs in both themes', () => {
    const textPairs: Array<[string, string, number]> = [
      ['--stave-on-accent', '--stave-accent', 4.5],
      ['--stave-text-hero', '--stave-bg', 4.5],
      ['--stave-text-primary', '--stave-bg', 4.5],
      ['--stave-text-primary', '--stave-surface', 4.5],
      ['--stave-text-primary', '--stave-surface-elevated', 4.5],
      ['--stave-text-secondary', '--stave-bg', 4.5],
      ['--stave-text-secondary', '--stave-surface', 4.5],
      ['--stave-text-secondary', '--stave-surface-elevated', 4.5],
      ['--stave-text-tertiary', '--stave-bg', 4.5],
      ['--stave-text-tertiary', '--stave-surface', 4.5],
      ['--stave-text-tertiary', '--stave-surface-elevated', 4.5],
      ['--stave-disabled-fg', '--stave-disabled-bg', 4.5],
      ['--stave-destructive', '--stave-bg', 4.5],
      ['--stave-destructive', '--stave-surface', 4.5],
      ['--stave-on-destructive', '--stave-destructive', 4.5],
    ];

    for (const mode of ['light', 'dark'] as const) {
      for (const [fgName, bgName, minRatio] of textPairs) {
        const fg = tokens.get(fgName)![mode];
        const bg = tokens.get(bgName)![mode];
        const ratio = contrastRatio(fg, bg);
        expect(
          ratio,
          `${mode}: ${fgName} (${fg}) vs ${bgName} (${bg}) = ${ratio.toFixed(2)}:1 < ${minRatio}:1`,
        ).toBeGreaterThanOrEqual(minRatio);
      }
    }
  });

  it('meets WCAG 2.1 3:1 non-text contrast for borders, slider tracks, and focus rings', () => {
    const uiPairs: Array<[string, string, number]> = [
      ['--stave-control-border', '--stave-bg', 3.0],
      ['--stave-control-border', '--stave-surface', 3.0],
      ['--stave-slider-track', '--stave-surface', 3.0],
      ['--stave-slider-track-elevated', '--stave-surface-elevated', 3.0],
      ['--stave-focus-ring', '--stave-bg', 3.0],
      ['--stave-focus-ring', '--stave-surface', 3.0],
    ];

    for (const mode of ['light', 'dark'] as const) {
      for (const [fgName, bgName, minRatio] of uiPairs) {
        const fg = tokens.get(fgName)![mode];
        const bg = tokens.get(bgName)![mode];
        const ratio = contrastRatio(fg, bg);
        expect(
          ratio,
          `${mode}: ${fgName} (${fg}) vs ${bgName} (${bg}) = ${ratio.toFixed(2)}:1 < ${minRatio}:1`,
        ).toBeGreaterThanOrEqual(minRatio);
      }
    }
  });

  it('includes dialog scroll containment, forced-colors mode, meta color-scheme mapping, and separate slider blocks', () => {
    expect(css).toContain('dialog:modal');
    expect(css).toContain('dialog::backdrop');
    expect(css).toContain('overscroll-behavior: contain');
    expect(css).toContain('overflow: hidden');
    expect(css).toContain('@media (forced-colors: active)');
    expect(css).toContain('meta[name="color-scheme"][content="dark"]');
    expect(css).toContain('meta[name="color-scheme"][content="light"]');
    expect(css).toContain('::-webkit-slider-runnable-track');
    expect(css).toContain('::-moz-range-track');
    // Ensure WebKit and Firefox pseudo-elements are never combined in a comma selector
    expect(css).not.toMatch(/::-webkit-slider-[a-z-]+,\s*::-moz-range-/);
  });
});
