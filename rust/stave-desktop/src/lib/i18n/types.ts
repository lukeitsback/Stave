export type Locale = 'it' | 'en';
export type LocalePreference = 'system' | Locale;

export const SUPPORTED_LOCALES = ['it', 'en'] as const satisfies readonly Locale[];
export const LOCALE_STORAGE_KEY = 'stave-locale';

export interface PluralMessage {
  readonly one: string;
  readonly other: string;
  readonly zero?: string;
  readonly few?: string;
  readonly many?: string;
}

export type MessageEntry = string | PluralMessage;

export type ExtractPlaceholderNames<S extends string> =
  S extends `${string}{${infer Param}}${infer Rest}`
    ? Param | ExtractPlaceholderNames<Rest>
    : never;

type PluralPlaceholderNames<P extends PluralMessage> =
  | 'count'
  | ExtractPlaceholderNames<P['one']>
  | ExtractPlaceholderNames<P['other']>
  | (P['zero'] extends string ? ExtractPlaceholderNames<P['zero']> : never)
  | (P['few'] extends string ? ExtractPlaceholderNames<P['few']> : never)
  | (P['many'] extends string ? ExtractPlaceholderNames<P['many']> : never);

export type MessageParamNames<E extends MessageEntry> = E extends string
  ? ExtractPlaceholderNames<E>
  : E extends PluralMessage
    ? PluralPlaceholderNames<E>
    : never;

export type MessageParams<E extends MessageEntry> =
  [MessageParamNames<E>] extends [never]
    ? undefined
    : {
        [K in MessageParamNames<E>]: K extends 'count' ? number : string | number;
      };

export type LocaleDictionary<Schema extends Record<string, MessageEntry>> = {
  readonly [K in keyof Schema]: Schema[K] extends PluralMessage ? PluralMessage : string;
};
