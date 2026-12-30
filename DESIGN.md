# Stave Design System (`DESIGN.md`)

> **Versione**: 2.1.0 (Token cromatici congelati prima di M2a)  
> **Identità**: *Stave Obsidian Monolith × Apple Music Editorial Language*  
> **Principi**: Minimalismo editoriale, artwork protagonista, grandi titoli, separatori hairline `0.5.dp`, doppia CTA `Riproduci` / `Casuale`, mini-player flottante traslucido, impostazioni raggruppate e monocromia assoluta.  
> **Framework UI**: Jetpack Compose (Material Design 3 + Custom `StaveColors` / `SmokeGlass` / `Hairline` Tokens)  
> **Tipografia Primaria**: **Satoshi** (`app/src/main/res/font/satoshi.ttf`, Variable Font 300–900)  
> **Brand**: Wordmark lowercase **`stave`** in Satoshi Bold + logo monocromatico **C3 Harmonic Stave** (`StaveLogo.kt`)  
> **Riferimento Strutturale Figma**: `Apple Music UI Kit (Community)` (`Cw1jCHHc2sPakuqVY5vwEK`, pagina `1:3` `◈ APPLE MUSIC` — 5 frame ispezionati: Now Playing `1:20738`, Home `1:20527`, Album Detail `1:20694`, Library `1:20622`, Playing Next `1:20759`). Estratti esclusivamente proporzioni, gerarchia, spaziature, raggi e separatori; colori iOS (`#FF375F`, `#000000`) e font SF Pro scartati e rimappati al 100% su **Stave Obsidian Monolith**.

---

## 1. Palette Cromatica Monocromatica (Dark & Light Mode)

Stave supporta dinamicamente **Dark Mode** (Obsidian Monolith predefinito) e **Light Mode** ad alto contrasto editoriale. Nessun accento cromatico fisso rosso, verde, ciano o viola può comparire nella UI core.

### Dark Theme — Obsidian Monolith (Default)

| Token | Valore Hex / Alpha | Utilizzo |
|---|---|---|
| `BackgroundDark` (`--stave-bg`) | `#121414` | Sfondo ossidiana primario di tutte le schermate (corregge il drift `#0A0A0C`) |
| `SurfaceSmokeLow` (`--stave-surface-low`) | `#181919` | Sotto-superfici, container secondari, header card Top Picks |
| `SurfaceSmoke` (`--stave-surface`) | `#1F201F` | Smoke Glass cards, Grouped Settings, Bottom Sheet, Mini-Player base |
| `SurfaceSmokeElevated` (`--stave-surface-elevated`) | `#2A2A29` | CTA secondaria `Casuale`, pill/chip non selezionati, track attiva |
| `AccentPrimary` (`--stave-accent`) | `#FFFFFF` | **Accento Brand Primario** (al posto del rosso Apple `#FF375F`): CTA `Riproduci`, tab/icone attive, titolo brano in riproduzione, slider fill, switch track attivo |
| `OnAccentPrimary` (`--stave-on-accent`) | `#121414` | Testo e icone ad alto contrasto sopra pulsanti `#FFFFFF` (`18.49:1`) |
| `TextHeroDark` (`--stave-text-hero`) | `#FFFFFF` | Large Title e hero (`18.49:1` su `#121414`) |
| `TextPrimaryDark` (`--stave-text-primary`) | `#E4E2E0` | Platinum per titoli tracce e corpo principale (`14.31:1` / `12.65:1` / `11.12:1`) |
| `TextSecondaryDark` (`--stave-text-secondary`) | `#A3A2A0` | Artisti, sottotitoli, metadati, didascalie, section overline (`7.25:1` / `6.41:1` / `5.63:1`) |
| `TextTertiaryDark` (`--stave-text-tertiary`) | `#939290` | Placeholder, chevron di navigazione, label terziarie (`5.95:1` / `5.26:1` / `4.62:1`) |
| `DisabledBgDark` (`--stave-disabled-bg`) | `#2A2A29` | Sfondo CTA/controlli disattivi opachi |
| `DisabledFgDark` (`--stave-disabled-fg`) | `#A3A2A0` | Testo/icone controlli disattivi (`5.63:1` su `#2A2A29`) |
| `ControlBorderDark` (`--stave-control-border`) | `#737371` | Bordi controlli interattivi non testuali (`3.89:1` / `3.44:1`) |
| `SliderTrackDark` (`--stave-slider-track`) | `#737371` | Track slider inattiva su surface (`3.44:1` su `#1F201F`) |
| `SliderTrackElevatedDark` (`--stave-slider-track-elevated`) | `#7C7C7A` | Track slider inattiva su elevated (`3.44:1` su `#2A2A29`) |
| `HairlineDark` (`--stave-hairline`) | `rgba(255, 255, 255, 0.08)` | Divisori `0.5.dp`, bordi Smoke Glass, dock top border |
| `HairlineStrongDark` (`--stave-hairline-strong`) | `rgba(255, 255, 255, 0.14)` | Bordi superfici flottanti (Mini-Player, Bottom Sheet top edge, Dialog) |
| `FocusRingDark` (`--stave-focus-ring`) | `#FFFFFF` | Anello focus accessibilità (`18.49:1` / `16.35:1`) |
| `DestructiveDark` (`--stave-destructive`) | `#FF6961` | Esclusivamente azioni distruttive esplicite (`6.55:1` / `5.80:1`) |
| `OnDestructiveDark` (`--stave-on-destructive`) | `#121414` | Testo/icone sopra azioni distruttive `#FF6961` (`6.55:1`) |

### Light Theme — Editorial High-Contrast Monochrome

| Token | Valore Hex / Alpha | Utilizzo |
|---|---|---|
| `BackgroundLight` (`--stave-bg`) | `#EEF0F5` | Sfondo neutro principale e canvas delle Grouped Settings |
| `SurfaceLowLight` (`--stave-surface-low`) | `#F6F7FA` | Sotto-superfici e container secondari chiari |
| `SurfaceLight` (`--stave-surface`) | `#FFFFFF` | Card raggruppate Settings, Mini-Player, Bottom Sheet, Top Picks footer |
| `SurfaceElevatedLight` (`--stave-surface-elevated`) | `#E2E5EC` | Chip non selezionati, pill secondarie su superfici chiare |
| `AccentPrimaryLight` (`--stave-accent`) | `#121414` | **Accento Primario Light**: CTA `Riproduci`, tab/icona attiva, slider fill, switch attivo |
| `OnAccentPrimaryLight` (`--stave-on-accent`) | `#FFFFFF` | Testo e icone sopra pulsanti `#121414` (`18.49:1`) |
| `TextHeroLight` (`--stave-text-hero`) | `#121414` | Large Title e hero (`16.21:1` su `#EEF0F5`) |
| `TextPrimaryLight` (`--stave-text-primary`) | `#121414` | Titoli, etichette, testi principali (`16.21:1` / `18.49:1` / `14.66:1`) |
| `TextSecondaryLight` (`--stave-text-secondary`) | `#52565E` | Artisti, sottotitoli, metadati, section overline (`6.46:1` / `7.36:1` / `5.84:1`) |
| `TextTertiaryLight` (`--stave-text-tertiary`) | `#5E626B` | Placeholder, chevron, label terziarie (`5.36:1` / `6.11:1`) |
| `DisabledBgLight` (`--stave-disabled-bg`) | `#E2E5EC` | Sfondo CTA/controlli disattivi opachi |
| `DisabledFgLight` (`--stave-disabled-fg`) | `#52565E` | Testo/icone controlli disattivi (`5.84:1` su `#E2E5EC`) |
| `ControlBorderLight` (`--stave-control-border`) | `#767B85` | Bordi controlli interattivi non testuali (`3.73:1` / `4.25:1`) |
| `SliderTrackLight` (`--stave-slider-track`) | `#767B85` | Track slider inattiva su surface (`4.25:1` su `#FFFFFF`) |
| `SliderTrackElevatedLight` (`--stave-slider-track-elevated`) | `#6C717B` | Track slider inattiva su elevated (`3.89:1` su `#E2E5EC`) |
| `HairlineLight` (`--stave-hairline`) | `rgba(18, 20, 20, 0.08)` | Divisori `0.5.dp` e bordi superfici |
| `HairlineStrongLight` (`--stave-hairline-strong`) | `rgba(18, 20, 20, 0.14)` | Bordi superfici flottanti e Bottom Sheet |
| `FocusRingLight` (`--stave-focus-ring`) | `#121414` | Anello focus accessibilità (`16.21:1` / `18.49:1`) |
| `DestructiveLight` (`--stave-destructive`) | `#C40014` | Azioni distruttive esplicite (`5.49:1` / `6.26:1`) |
| `OnDestructiveLight` (`--stave-on-destructive`) | `#FFFFFF` | Testo/icone sopra azioni distruttive `#C40014` (`6.26:1`) |

## 1.1 Tabella Token Congelati & Contrasti WCAG 2.1 (v2.1.0)

> [!IMPORTANT]
> I vecchi token basati su alpha (`40%` terziario, CTA disabilitate `1.55:1`, bottoni secondari bianco su bianco in Light Mode) sono **definitivamente sostituiti** dai token opachi verificati WCAG 2.1 qui sotto (verificati via script Python sui valori sRGB esatti). I divisori `hairline` restano decorativi.

| Variabile CSS | Dark (`Obsidian Monolith`) | Contrasto Dark (bg / surface / elevated) | Light (`Editorial High-Contrast Monochrome`) | Contrasto Light (bg / surface / elevated) | Target WCAG 2.1 |
|---|---|---|---|---|---|
| `--stave-bg` | `#121414` | — | `#EEF0F5` | — | Canvas |
| `--stave-surface-low` | `#181919` | — | `#F6F7FA` | — | Superficie |
| `--stave-surface` | `#1F201F` | — | `#FFFFFF` | — | Superficie |
| `--stave-surface-elevated` | `#2A2A29` | — | `#E2E5EC` | — | Superficie |
| `--stave-accent` | `#FFFFFF` | — | `#121414` | — | Accento |
| `--stave-on-accent` | `#121414` | `18.49:1` su accent | `#FFFFFF` | `18.49:1` su accent | AAA (`>=7:1`) |
| `--stave-text-hero` | `#FFFFFF` | `18.49:1` su bg | `#121414` | `16.21:1` su bg | AAA (`>=7:1`) |
| `--stave-text-primary` | `#E4E2E0` | `14.31:1` / `12.65:1` / `11.12:1` | `#121414` | `16.21:1` / `18.49:1` / `14.66:1` | AAA (`>=7:1`) |
| `--stave-text-secondary` | `#A3A2A0` | `7.25:1` / `6.41:1` / `5.63:1` | `#52565E` | `6.46:1` / `7.36:1` / `5.84:1` | AA (`>=4.5:1`) |
| `--stave-text-tertiary` | `#939290` | `5.95:1` / `5.26:1` / `4.62:1` | `#5E626B` | `5.36:1` / `6.11:1` / `4.85:1` | AA (`>=4.5:1`) |
| `--stave-disabled-bg` | `#2A2A29` | — | `#E2E5EC` | — | Superficie disattiva |
| `--stave-disabled-fg` | `#A3A2A0` | `5.63:1` su disabled-bg | `#52565E` | `5.84:1` su disabled-bg | AA (`>=4.5:1`) |
| `--stave-control-border` | `#737371` | `3.89:1` / `3.44:1` | `#767B85` | `3.73:1` / `4.25:1` | AA UI (`>=3:1`) |
| `--stave-slider-track` | `#737371` | `3.44:1` su surface | `#767B85` | `4.25:1` su surface | AA UI (`>=3:1`) |
| `--stave-slider-track-elevated` | `#7C7C7A` | `3.44:1` su elevated | `#6C717B` | `3.89:1` su elevated | AA UI (`>=3:1`) |
| `--stave-hairline` | `rgba(255, 255, 255, 0.08)` | Decorativo | `rgba(18, 20, 20, 0.08)` | Decorativo | Decorativo |
| `--stave-hairline-strong` | `rgba(255, 255, 255, 0.14)` | Decorativo | `rgba(18, 20, 20, 0.14)` | Decorativo | Decorativo |
| `--stave-focus-ring` | `#FFFFFF` | `18.49:1` / `16.35:1` | `#121414` | `16.21:1` / `18.49:1` | AA UI (`>=3:1`) |
| `--stave-destructive` | `#FF6961` | `6.55:1` / `5.80:1` | `#C40014` | `5.49:1` / `6.26:1` | AA (`>=4.5:1`) |
| `--stave-on-destructive` | `#121414` | `6.55:1` su destructive | `#FFFFFF` | `6.26:1` su destructive | AA (`>=4.5:1`) |

### Addendum Desktop CSS (`rust/stave-desktop/src/styles/tokens.css`, Batch D)

Token aggiuntivi codificati per il client Desktop mantenendo `--disable-gpu-compositing` (zero `backdrop-filter`/blur/`will-change`):

- **Scala tipografica compatta** (minimo `11px` riservato a badge/kbd): `--stave-text-xs: 11px`, `--stave-text-sm: 12px`, `--stave-text-base: 13px`, `--stave-text-md: 14px`, `--stave-text-lg: 16px`, `--stave-text-xl: 20px`, `--stave-text-2xl: 28px` + eredita globale `button { font: inherit; }`.
- **Micro-spacing codificato**: `--stave-space-0-5: 2px`, `--stave-space-1-5: 6px` (in aggiunta alla scala `4/8/12/16/20/24px`).
- **Elevation / scrim / foreground su artwork** (rimappati a `none` / `Canvas` / `CanvasText` in `@media (forced-colors: active)`):
  - `--stave-shadow-card`: `light-dark(0 4px 12px rgb(0 0 0 / 0.12), 0 4px 14px rgb(0 0 0 / 0.24))`
  - `--stave-shadow-raised`: `light-dark(0 8px 24px rgb(0 0 0 / 0.16), 0 10px 28px rgb(0 0 0 / 0.34))`
  - `--stave-shadow-modal`: `light-dark(0 18px 48px rgb(0 0 0 / 0.24), 0 24px 64px rgb(0 0 0 / 0.45))`
  - `--stave-scrim`: `rgb(0 0 0 / 0.52)`, `--stave-scrim-strong`: `rgb(0 0 0 / 0.72)`
  - `--stave-on-artwork`: `#ffffff`, `--stave-on-artwork-muted`: `rgb(255 255 255 / 0.78)`

### Token Legacy da Deprecare e Migrazione Non Distruttiva
Durante le ondate di refactoring vanno eliminati:
- Accenti e gradienti non monocromatici: `LiquidTeal` (`#00F2FE`), `LiquidViolet` (`#9D4EDD`), `PrismaticBorderGradient`, `heroLiquidPlay`, `liquidGlassSurface` prismatico, `#15803D` (vecchio `PrimaryLight` verde), `#34D399` (badge/dot verdi), `#141D18` / `#263A2F` (promo card verde), `#D4A5FF` / `#2E1C2F` (badge viola Pro) e `#FFD700` (oro classifiche).
- Emoji decorative nei titoli/etichette UI (`👑`, `🏆`, `🎧`, `🎚️`, `🚀`, `❤️`).
- Gli alias semantici `SpotifyGreen`, `BrandNeonGreen`, `SonicProPurple` e tutti i vecchi helper di `Neomorphic.kt` restano presenti nell'Ondata 1 annotati come `@Deprecated` (senza essere cancellati) affinché le schermate delle Ondate 2–6 continuino a compilare senza errori, e vengono rimossi definitivamente nella pulizia finale dell'Ondata 6.

---

## 2. Scala Tipografica Satoshi

Tutta l'interfaccia utilizza esclusivamente la font family variabile **Satoshi** (`app/src/main/res/font/satoshi.ttf`), mappando la gerarchia editoriale di Apple Music sulle proporzioni Android Compose:

| Token `Typography` / Ruolo | Size | Line Height | Weight (Satoshi) | Letter Spacing | Utilizzo |
|---|---|---|---|---|---|
| `displayLarge` (Large Title) | `34.sp` (`32.sp` su `<360.dp`) | `40.sp` | `FontWeight.Bold` (700) | `-0.6.sp` | Titoli top-level (`Home`, `Cerca`, `Libreria`, `Impostazioni`) |
| `headlineLarge` (Editorial Hero) | `24.sp` | `30.sp` | `FontWeight.Bold` (700) | `-0.4.sp` | Titolo profilo artista, hero banner |
| `headlineMedium` (Section Header) | `22.sp` (`20.sp` compatto) | `28.sp` | `FontWeight.Bold` (700) | `-0.3.sp` | Intestazioni sezioni Home/Libreria, titolo Album/Playlist Detail (`20.sp` SemiBold/Bold) |
| `titleLarge` (Now Playing Title) | `20–22.sp` | `26.sp` | `FontWeight.Bold` (700) | `-0.3.sp` | Titolo brano in `PlayerScreen` e header `StaveBottomSheet` |
| `titleMedium` (Track / Row Title) | `15–16.sp` | `20–22.sp` | `FontWeight.Medium` (500) / `SemiBold` (600) se attivo | `-0.2.sp` | `16.sp` in `TrackRow`, Settings e Mini-Player (`15.sp` SemiBold); `15.sp` nelle Frameless Card |
| `bodyLarge` (CTA & Body) | `15–16.sp` | `22.sp` | `FontWeight.SemiBold` (600) CTA / `Normal` (400) body | `-0.2.sp` | Label bottoni `Riproduci` / `Casuale`, testi descrittivi estesi |
| `bodyMedium` (Subtitle & Artist) | `13.sp` | `18.sp` | `FontWeight.Normal` (400) / `Medium` (500) | `0.sp` | Nome artista, sottotitoli card/row, sottotitoli Settings (`TextSecondary` 60% alpha) |
| `bodySmall` (Metadata & Time) | `12.sp` | `16.sp` | `FontWeight.Medium` (500) | `0.sp` | Durate, timestamp player (`fontFeatureSettings = "tnum"`), numeri traccia |
| `labelMedium` (Grouped Overline) | `12.sp` | `16.sp` | `FontWeight.SemiBold` (600) | `0.6.sp` | Intestazioni uppercase esterne sopra le card Grouped Settings (`60%` alpha) |
| `labelSmall` (Tab & Micro-Badge) | `10.sp` | `12.sp` | `FontWeight.Medium` (500) / `Bold` (700) se selezionato | `0.2.sp` | Label Bottom Tab Bar e micro-badge tecnici (`LOSSLESS`, `HI-RES`, `E`) |

---

## 3. Griglia di Spaziatura, Raggi & Regola Hairline

### Griglia Spaziale Rigida (`4 / 8 / 12 / 16 / 20 / 24.dp`)
È vietato introdurre valori arbitrari fuori scala (`6.dp`, `9.dp`, `11.dp`, `14.dp`) per margini o gap tra componenti:
- `4.dp`: Micro-gap tra icona e testo dentro chip/CTA o tra titolo e sottotitolo compatto.
- `8.dp`: Spazio tra artwork e titolo sotto una card; padding verticale compatto tra righe vicine; margine verticale Mini-Player.
- `12.dp`: Spazio orizzontale tra card nei caroselli `LazyRow`; gap tra bottoni `Riproduci` e `Casuale`; gap interno tra thumbnail e colonna testo nelle `TrackRow` e nel `MiniPlayer`.
- `16.dp`: Margine orizzontale standard di tutte le schermate (`padding(horizontal = 16.dp)`); gap tra colonne nelle griglie a 2 colonne; padding interno card Grouped Settings.
- `20.dp`: Spazio verticale sopra le sezioni di impostazioni o tra blocchi editoriali principali.
- `24.dp`: Spazio verticale tra sezioni distinte in Home/Libreria/Dettaglio; margine orizzontale hero artwork in `PlayerScreen`.

### Scala Corner Radii
- `6.dp`: Thumbnail `48×48.dp` in `TrackRow`.
- `8.dp`: Thumbnail `44×44.dp` nel `MiniPlayer`.
- `10.dp`: Artwork `1:1` nelle `FramelessCard` (`160.dp` / griglia 2 colonne).
- `12.dp`: Hero artwork in `AlbumDetailScreen` e `PlayerScreen`; bottoni `Riproduci` e `Casuale` (`48.dp` height); `TopPicksCard` editoriale.
- `14.dp`: Container `FloatingMiniPlayer` e `GroupedSettingsCard`.
- `20.dp`: `StaveDialog` (conferme compatte).
- `24.dp`: Angoli superiori `StaveBottomSheet` (`topStart`, `topEnd`).
- `CircleShape`: Avatar artisti, drag handle (`36×4.dp`), badge circolari top bar (`36.dp`), indicatori inline.

### Regola Hairline (`0.5.dp`)
Tutti i divisori di lista, i bordi delle superfici Smoke Glass e la linea superiore della Tab Bar devono usare rigorosamente **`0.5.dp`** con colore `HairlineDark` (`#FFFFFF` 8% alpha) o `HairlineLight` (`#121414` 8% alpha). Non usare bordi `1.dp`–`1.5.dp` o gradienti prismatici attorno alle card.

---

## 4. Superfici Traslucide Android-Safe (Zero Blur Live in Scroll)

> [!IMPORTANT]
> Su Android (`minSdk 24`, `compileSdk 36`), `Modifier.blur()` su liste o elementi dinamici genera overdraw GPU, jank nei LazyList e divergenza visiva tra API `<31` e `>=31`.

### Regole Obbligatorie
1. **Divieto assoluto di `Modifier.blur()` live** su:
   - Card e item dentro `LazyColumn` / `LazyRow`
   - `MiniPlayer` e `BottomNavigationBar`
   - Header collassanti in scroll
   - Backdrop full-screen dinamici in `LyricsScreen.kt` (rimuovere `Modifier.blur(24.dp)` a riga 219 e affidarsi esclusivamente ad `AuroraBackground` con `drawWithCache`)
2. **Ricetta `Modifier.smokeGlass(...)` Android-Safe**:
   - **Dark Mode**: fill `Color(0xFF1F201F).copy(alpha = 0.90f)` (`0.94f` per `MiniPlayer` e `BottomTabBar`) + bordo `0.5.dp` `HairlineDark` (o `HairlineStrongDark` per elementi flottanti) + opzionale sheen verticale sottile (`Color.White.copy(0.04f)` -> `Color.Transparent`) per dare profondità senza blur reale.
   - **Light Mode**: fill `Color(0xFFFFFFFF).copy(alpha = 0.94f)` (`0.96f` per elementi flottanti) + bordo `0.5.dp` `HairlineLight` + soft shadow `4.dp` (`ambientColor = Color.Black.copy(alpha = 0.06f)`).
3. **Atmosphere Backdrop (`PlayerScreen` & `LyricsScreen`)**:
   - Mantenere l'architettura `drawWithCache` di `AuroraBackground` (2 gradienti radiali soft + scrim verticale verso `#121414` tra il `30%` e l'`85%` dell'altezza), riducendo la saturazione dei toni estratti dalla copertina affinché il controllo resti leggibile in stile Apple Music senza interferire con la palette monocromatica.

---

## 5. Specifiche Standard dei Componenti Core

### A. Frameless Album / Playlist Card (`FramelessMediaCard`)
Sostituisce `MusicCard`, `AlbumSearchCard`, `RecentlyPlayedTrackCard`, `CuratedPlaylistCard` e `DailyMixCard` nella versione boxata:
- **Zero contenitore esterno**: nessun background fill dietro il blocco testo, nessun bordo `1.dp` attorno alla card intera, nessun padding interno superfluo.
- **Zero overlay invasivi sull'artwork**: nessun pulsante Play circolare sovrapposto in basso a destra, nessun badge categoria in capsula in alto a sinistra, nessuna sfumatura scura artificiale sopra l'immagine.
- **Dimensioni**: `160.dp` di larghezza nei caroselli `LazyRow` (`spacedBy(12.dp)`); `Modifier.weight(1f)` nelle griglie a 2 colonne (`spacedBy(16.dp)`).
- **Artwork**: `aspectRatio(1f)`, `RoundedCornerShape(10.dp)`, `0.5.dp` `Hairline` border interno sottile per definire copertine molto scure su sfondo `#121414`.
- **Tipografia sotto artwork (`Spacer(8.dp)`)**:
  - Titolo: `15.sp`, `FontWeight.Medium`, `maxLines = 1`, `TextOverflow.Ellipsis`, `TextPrimary`.
  - Sottotitolo: `13.sp`, `FontWeight.Normal`, `maxLines = 1` (o `2` per descrizioni playlist), `TextSecondary` (`60%` alpha).
- **Variante Editorial Top Picks (`TopPicksEditorialCard`, solo Home hero)**:
  - Larghezza `264.dp`, caption superiore `13.sp` `60%` alpha (`Spacer(8.dp)` sopra la card), blocco unito `RoundedCornerShape(12.dp)` con `0.5.dp` hairline composto da artwork `1:1` sopra + footer compatto `SurfaceSmoke` (`#1F201F`, `padding = 12.dp`) con titolo, artista e anno.

### B. Hairline TrackRow (`0.5.dp`) (`StaveTrackRow`)
Sostituisce `TrackListItem` e `TopChartTrackCard` (eliminando i box `RoundedCornerShape(16.dp)` intorno a ogni riga):
- **Geometria**: `fillMaxWidth()`, altezza minima `56.dp` (variante standard con artwork) o `52.dp` (variante album numerata), `padding(horizontal = 16.dp, vertical = 8.dp)`.
- **Slot Leading**:
  - *Standard / Search / Playlist / Queue*: artwork `48×48.dp`, `RoundedCornerShape(6.dp)`, hairline `0.5.dp`. Se in riproduzione: lieve scrim `#121414` 55% + `SoundwaveBarIndicator` `#FFFFFF` al centro.
  - *Album Detail (numerata)*: nessuna thumbnail ripetuta; colonna fissa `28.dp` con numero traccia `15.sp` `tnum` `60%` alpha (o `SoundwaveBarIndicator` `#FFFFFF` se in riproduzione; discreto indicatore `★` `11.sp` per tracce popolari se disponibile).
- **Slot Testo (`Modifier.weight(1f)`, `Spacer(12.dp)`)**:
  - Titolo: `16.sp`, `FontWeight.Medium` (`SemiBold` `#FFFFFF` se in riproduzione), `maxLines = 1`.
  - Sottotitolo: `13.sp`, `TextSecondary` (`60%` alpha), `maxLines = 1` (omesso in `AlbumDetailScreen` quando l'artista della traccia coincide con l'artista dell'album).
- **Slot Trailing**: un singolo `IconButton` `MoreHoriz` (`...`, touch target minimo **`48.dp`**, icona visiva `20.dp` `60%` alpha) che apre `StaveBottomSheet`. Rimosso il doppio bottone Cuore + MoreVert in lista e rimosso `DropdownMenu` Material.
- **Separatore**: `HorizontalDivider(thickness = 0.5.dp, color = Hairline)` con `padding(start = 76.dp)` (variante artwork: `16 + 48 + 12`) o `padding(start = 56.dp)` (variante numerata: `16 + 28 + 12`), omesso sull'ultima riga della lista.

### C. Dual CTA Bar (`Riproduci` / `Casuale`) (`DualPlaybackCtaBar`)
Utilizzata in `AlbumDetailScreen`, `PlaylistDetailScreen`, `LikedSongsScreen`, `ArtistProfileScreen`:
- **Layout Hero Centrato (Album / Playlist)**:
  - Top bar trasparente (`statusBarsPadding()`, altezza `48.dp`): a sinistra bottone `Indietro` circolare `36.dp` Smoke Glass; a destra azioni secondarie compatte (`Salva/Aggiungi +`, `Scarica ↓`, `Altro ...`) in pill circolari `36.dp` (`#1F201F` 80% alpha + `0.5.dp` hairline).
  - Artwork hero centrato `240.dp` (o `220.dp` su viewport compatti), `aspectRatio(1f)`, `RoundedCornerShape(12.dp)`, ombra morbida nera (`16.dp`), nessuna cornice colorata.
  - Titolo centrato `20.sp` Bold (`maxLines = 2`, `TextAlign.Center`), Sottotitolo artista centrato `16.sp` Medium `TextPrimary` cliccabile (`#FFFFFF`), Metadati `12.sp` uppercase `60%` alpha (`ANNO · N BRANI · MIN`).
- **Barra Doppia CTA (`padding(horizontal = 16.dp)`, `spacedBy(12.dp)`)**:
  - **Pulsante `Riproduci`**: `Modifier.weight(1f).height(48.dp)`, `RoundedCornerShape(12.dp)`, fill `AccentPrimary` (`#FFFFFF` Dark / `#121414` Light), contenuto `OnAccentPrimary`, `Icons.Filled.PlayArrow` (`20.dp`) + `"Riproduci"` (`15.sp` Bold).
  - **Pulsante `Casuale`**: `Modifier.weight(1f).height(48.dp)`, `RoundedCornerShape(12.dp)`, fill `SurfaceSmokeElevated` (`#2A2A29` Dark / `#FFFFFF` Light), bordo `0.5.dp` `Hairline`, contenuto `TextPrimary`, `Icons.Filled.Shuffle` (`20.dp`) + `"Casuale"` (`15.sp` Bold).
- **Eliminazione**: rimozione definitiva del `FloatingActionButton` circolare Play (`52.dp`) in stile Spotify e dei bottoni circolari sparsi sotto la copertina.

### D. Floating Mini-Player, Party Floating Bar & Bottom Tab Bar
- **Floating Mini-Player (`MiniPlayer.kt`)**:
  - Posizionato sopra la Bottom Tab Bar con `padding(horizontal = 12.dp, vertical = 8.dp)`, altezza container `60.dp` (`76.dp` totali coerenti con `LocalBottomControlsPadding`), `RoundedCornerShape(14.dp)`.
  - Superficie: `smokeGlass(cornerRadiusDp = 14.dp, isFloating = true)` (`#1F201F` 94% Dark / `#FFFFFF` 96% Light, bordo `0.5.dp` `HairlineStrong`) + shadow `8.dp`.
  - Contenuto (`padding(start = 12.dp, end = 4.dp)` allineato alla griglia `4/8/12`):
    - Artwork `44×44.dp`, `RoundedCornerShape(8.dp)`, `0.5.dp` hairline.
    - Colonna testo (`Modifier.weight(1f)`, `Spacer(12.dp)`): Titolo `15.sp` SemiBold (`basicMarquee()`) + Artista `13.sp` `60%` alpha (`maxLines = 1`).
    - **Solo 2 controlli essenziali a destra** con touch target minimo **`48.dp`**: `Play/Pausa` (icona visiva `26.dp` `#FFFFFF` / `TextPrimary`, **rimosso** il cerchio bianco `42.dp` `heroLiquidPlay`) + `SkipNext` (icona visiva `24.dp`, touch target `48.dp`). Rimossi Like e MoreVert dal Mini-Player (menu completo accessibile via long-press con `StaveBottomSheet`; swipe orizzontale Prev/Next preservato).
    - Micro-progress bar `2.dp` sul bordo inferiore interno: track `Hairline`, fill `AccentPrimary` al `90%` alpha (nessun gradiente `LiquidTeal`).
- **Party Floating Bar (`PartyFloatingBar.kt`)**:
  - Posizionata sopra il `MiniPlayer` con `padding(horizontal = 12.dp, vertical = 4.dp)`, altezza minima `48.dp` (`56.dp` totali coerenti con `MainActivity.kt`), `RoundedCornerShape(14.dp)`.
  - Superficie: `smokeGlass(cornerRadiusDp = 14.dp, isFloating = true)`, icona `Group` in cerchio `32.dp` `SurfaceSmokeElevated`, codice stanza con `tnum`, pulsante `Close` con touch target minimo **`48.dp`** (icona visiva `18.dp`).
- **Bottom Tab Bar (`BottomNavigationBar.kt`)**:
  - Dock full-width ancorata in basso (`NavigationBar` standard `80.dp` + `NavigationBarDefaults.windowInsets`), background `staveDockSurface()` (`#121414` 94% Dark / `#EEF0F5` 94% Light) + solo bordo superiore `0.5.dp` `Hairline`.
  - **Zero pill indicator Material 3** (`indicatorColor = Color.Transparent`).
  - Icone `24.dp` + label `10.sp`: `AccentPrimary` (`FontWeight.Bold`) quando selezionato, `TextTertiary` (`40%` alpha) quando non selezionato.

### E. Now Playing Full-Screen (`PlayerScreen.kt`) & Lyrics (`LyricsScreen.kt`)
- **Top Handle**: drag handle centrato `36×4.dp` (`CircleShape`, `#FFFFFF` 30% alpha). Rimossa la `PlayerTopBar` pesante con 3 pulsanti `liquidGlassButton` e testo uppercase `IN RIPRODUZIONE`.
- **Hero Artwork**: `fillMaxWidth()` dentro `padding(horizontal = 24.dp)`, `aspectRatio(1f)`, `RoundedCornerShape(12.dp)`, animazione `scale` (`1.0f` in play, `0.88f` in pausa con spring fluido), ombra `20.dp` nera morbida. Rimossi `PrismaticBorderGradient`, glow circolare artificiale e sheen diagonale statico.
- **Metadata & Azioni Compatte**:
  - Titolo `20–22.sp` Bold (`basicMarquee()`), Artista `16.sp` `60%` alpha cliccabile.
  - A destra: icona `Like` nuda (`24.dp`, `#FFFFFF` se attivo / `60%` alpha) + bottone `...` circolare `32.dp` (`#FFFFFF` 12% alpha) che apre `StaveBottomSheet` con Download, Aggiungi a playlist, Vai all'album, Avvia Radio, Qualità Audio, Sleep Timer, Condividi.
- **Scrubbing Bar**: track orizzontale `4.dp` (`6.dp` espanso durante il drag), senza thumb fisso pesante; etichette temporali `12.sp` `tnum` `60%` alpha. Micro-badge qualità (`LOSSLESS`, `HI-RES`) discreto `10.sp` centrato sotto la barra.
- **Transport Row**: `gap = 40.dp`, centrato — Precedente (`34.dp`), Play/Pausa (`48.dp` icona nuda dentro touch target `64.dp`, zero `heroLiquidPlay` `72.dp`), Successivo (`34.dp`).
- **Bottom Utility Bar**: 4 icone pulite `22.dp` equamente spaziate (`Testi`, `EQ DSP`, `Cast/DLNA`, `Coda / Playing Next`) con stato attivo in pill `#FFFFFF` 14% alpha. `Shuffle`, `Repeat` e `Autoplay` vivono nella testa della vista `Playing Next` (Coda) come in Apple Music. `AudioVisualizer` e `LyricsPeekCard` vengono rimossi dal layout principale del player per dare massima aria all'artwork.
- **Lyrics (`LyricsScreen.kt`)**: sfondo `AuroraBackground` (zero `Modifier.blur`), versi centrati/allineati a sinistra `24–28.sp` Bold con verso attivo `#FFFFFF` (100% alpha), versi passati/futuri `30%` alpha, controlli playback flottanti minimi in basso.

### F. Grouped Settings Card (`SettingsScreen.kt`)
Sostituisce `BentoGlassCard` (header con icona colorata + bordo `1.dp` + emoji):
- **Header schermata**: `Large Title` `34.sp` Bold (`Impostazioni`) + back button circolare `36.dp` pulito.
- **Section Label esterna**: sopra ogni card (`12.sp` SemiBold uppercase, `60%` alpha, `padding(start = 32.dp, top = 20.dp, bottom = 8.dp)`).
- **Card Raggruppata**: `padding(horizontal = 16.dp)`, `RoundedCornerShape(14.dp)`, fill `SurfaceSmoke` (`#1F201F` Dark / `#FFFFFF` Light), bordo `0.5.dp` `Hairline`. Zero header ripetuto all'interno della card.
- **Righe Interne**: altezza minima `52.dp`, `padding(horizontal = 16.dp, vertical = 12.dp)`:
  - Icona leading `20.dp` monocromatica (`#E4E2E0` 75% alpha; in Light `#121414` 75% alpha).
  - Titolo `15.sp` Medium (`TextPrimary`) + Sottotitolo opzionale `13.sp` (`60%` alpha).
  - Trailing: valore testuale compatto `14.sp` `60%` alpha + `ChevronRight` (`16.dp` `40%` alpha) oppure `Switch` monocromatico (`checkedTrackColor = AccentPrimary`, `checkedThumbColor = OnAccentPrimary`, `uncheckedTrackColor = SurfaceSmokeElevated`).
- **Divisori interni**: `HorizontalDivider(thickness = 0.5.dp, color = Hairline)` con `padding(start = 48.dp)` (`16 + 20 + 12`, allineato al testo, non all'icona).

### G. Contextual Bottom Sheet (`StaveBottomSheet`) & Dialogs (`StaveDialog`)
- **`StaveBottomSheet`** (`ModalBottomSheet` Material 3): sostituisce tutti i `DropdownMenu` in `Cards.kt`, `MiniPlayer.kt`, `PlayerScreen.kt` e tutti i picker `AlertDialog` di `SettingsScreen.kt` e `PlayerScreen.kt` (Qualità Audio, Qualità Download, Profilo Visivo, Sleep Timer, Loudness):
  - `shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)`
  - `containerColor = SurfaceSmoke` (`#1F201F` / Light `#FFFFFF`), top border `0.5.dp` `HairlineStrong`, `scrimColor = Color.Black.copy(alpha = 0.60f)`
  - Drag handle `36×4.dp` (`CircleShape`, `#FFFFFF` 25% alpha)
  - Header opzionale con miniature traccia/album (`44.dp` art, titolo `16.sp` Bold, sottotitolo `13.sp` 60% alpha) + `HorizontalDivider(0.5.dp)`
  - Voci azione full-width altezza `52.dp` con icona `22.dp` + label `16.sp` Medium + checkmark `#FFFFFF` per selezioni attive, separate da hairline `0.5.dp` indentato.
- **`StaveDialog`** (solo conferme critiche o input codice/profilo: Logout, Riscatta Licenza, Pro Gate):
  - `RoundedCornerShape(20.dp)`, sfondo `SurfaceSmoke` (`#1F201F` / Light `#FFFFFF`), bordo `0.5.dp` `HairlineStrong` (eliminati bordi `1.5.dp` verdi/viola e testi emoji), pulsanti full-width o 50/50 coerenti con la Dual CTA (`#FFFFFF` primario + `#2A2A29` secondario).

---

## 6. Roadmap di Migrazione a 6 Ondate (Copertura Completa — 34 File UI)

> [!NOTE]
> Tutte le ondate seguono una migrazione **non distruttiva**: nell'Ondata 1 gli helper di `Neomorphic.kt` e i token legacy di `Color.kt` restano disponibili come `@Deprecated` per garantire la compilazione continua fino alla pulizia finale nell'Ondata 6.

1. **Ondata 1 — Foundation, Atomic Components & Shell**:
   - Theme & Surfaces: `Color.kt`, `Theme.kt` (Dark `#121414` + Light `#EEF0F5`), `Type.kt` (scala Satoshi con `tnum`), `Surfaces.kt` (`smokeGlass`, `hairlineBorder`, `staveDockSurface`, `StaveHairlineDivider`, zero `Modifier.blur()`), mantenendo `Neomorphic.kt` come `@Deprecated`.
   - Componenti riutilizzabili: `StaveEditorialComponents.kt` (`FramelessMediaCard`, `StaveTrackRow`, `DualPlaybackCtaBar`, `GroupedSettingsCard`), `StaveSheetsAndDialogs.kt` (`StaveBottomSheet`, `StaveDialog`).
   - Shell persistente: `MiniPlayer.kt`, `BottomNavigationBar.kt`, `PartyFloatingBar.kt`.
   - Verifica visiva obbligatoria tramite `@Preview` Dark + Light con `compose-preview`, unit test e Lint.
2. **Ondata 2 — Core Discovery & Detail**:
   - `HomeScreen.kt` (Large Title, rimozione chip/card ridondanti, Top Picks + caroselli Frameless), `AlbumDetailScreen.kt`, `PlaylistDetailScreen.kt`, `ArtistProfileScreen.kt`.
3. **Ondata 3 — Playback Suite**:
   - `QueueScreen.kt` (implementazione controlli `Shuffle`, `Repeat` e `Autoplay` nella testa della coda *prima* di rimuoverli dal layout principale di `PlayerScreen.kt`), `PlayerScreen.kt`, `LyricsScreen.kt` (rimozione `Modifier.blur`), `EqualizerDialog.kt`.
4. **Ondata 4 — Library, Search, Settings & Sheets**:
   - `LibraryScreen.kt`, `SearchScreen.kt`, `SettingsScreen.kt` (Grouped Settings + migrazione `AlertDialog` -> `StaveBottomSheet`).
5. **Ondata 5 — Dettagli Secondari, Party, Profili & Stats**:
   - `GenreDetailScreen.kt`, `CommunityScreen.kt`, `LikedSongsScreen.kt`, `PlaylistImportScreen.kt`, `AddToPlaylistDialog.kt`, `CreatePlaylistDialog.kt`, `PartyScreen.kt`, `PartyCameraScannerDialog.kt`, `ProfileScreen.kt`, `UserProfileScreen.kt`, `EditProfileDialog.kt`, `ListeningStatsScreen.kt`.
6. **Ondata 6 — Onboarding, Auth, Utility Dialog & Pulizia Finale**:
   - `OnboardingScreen.kt`, `AuthWelcomeScreen.kt`, `AuthDialog.kt`, `VerifyEmailDialog.kt`, `ForgotPasswordDialog.kt`, `ConnectedDevicesDialog.kt`, `ProFeatureGateDialog.kt`, `AppUpdateDialog.kt`, `TermsDialog.kt`.
   - Rimozione finale di `Neomorphic.kt` e di tutti i token/helper `@Deprecated`.
