const CHAR_MAP: Record<string, string> = {
  a: 'á',
  b: 'ƀ',
  c: 'ç',
  d: 'đ',
  e: 'é',
  f: 'ƒ',
  g: 'ĝ',
  h: 'ĥ',
  i: 'í',
  j: 'ĵ',
  k: 'ķ',
  l: 'ĺ',
  m: 'ṁ',
  n: 'ñ',
  o: 'ó',
  p: 'ṕ',
  q: 'ɋ',
  r: 'ř',
  s: 'š',
  t: 'ŧ',
  u: 'ú',
  v: 'ṽ',
  w: 'ŵ',
  x: 'ẋ',
  y: 'ý',
  z: 'ž',
  A: 'Á',
  B: 'Ɓ',
  C: 'Ç',
  D: 'Đ',
  E: 'É',
  F: 'Ƒ',
  G: 'Ĝ',
  H: 'Ĥ',
  I: 'Í',
  J: 'Ĵ',
  K: 'Ķ',
  L: 'Ĺ',
  M: 'Ṁ',
  N: 'Ñ',
  O: 'Ó',
  P: 'Ṕ',
  Q: 'Ɋ',
  R: 'Ř',
  S: 'Š',
  T: 'Ŧ',
  U: 'Ú',
  V: 'Ṽ',
  W: 'Ŵ',
  X: 'Ẋ',
  Y: 'Ý',
  Z: 'Ž',
};

const PLACEHOLDER_RE = /(\{[a-zA-Z0-9_]+\})/g;

function pseudoSegment(segment: string): string {
  let out = '';
  for (const ch of segment) {
    out += CHAR_MAP[ch] ?? ch;
  }
  return out;
}

/**
 * Converts a UI template into a readable pseudo-localized string (~30% longer)
 * wrapped in brackets while preserving `{placeholder}` tokens intact.
 */
export function toPseudoLocale(text: string): string {
  if (!text) return '[]';
  const parts = text.split(PLACEHOLDER_RE);
  let visibleLen = 0;
  const transformed = parts
    .map((part) => {
      if (part.startsWith('{') && part.endsWith('}') && /^\{[a-zA-Z0-9_]+\}$/.test(part)) {
        return part;
      }
      visibleLen += part.length;
      return pseudoSegment(part);
    })
    .join('');

  const extra = visibleLen > 0 ? Math.max(2, Math.ceil(visibleLen * 0.3)) : 0;
  return `[${transformed}${'~'.repeat(extra)}]`;
}
