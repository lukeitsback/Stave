# stave — Independent Studio-Grade Music Ecosystem

<p align="center">
  <img src="https://img.shields.io/badge/Desktop-Tauri%202%20%2B%20Svelte%205-121414?style=for-the-badge&logo=tauri&logoColor=white" alt="Stave Desktop" />
  <img src="https://img.shields.io/badge/Core-Rust%20(stave--core%20%2F%20FFI)-121414?style=for-the-badge&logo=rust&logoColor=white" alt="Rust Core" />
  <img src="https://img.shields.io/badge/Android-Kotlin%202.1%20%2B%20Compose%20(API%2024%2B)-121414?style=for-the-badge&logo=android&logoColor=white" alt="Android Platform" />
  <img src="https://img.shields.io/badge/Backend-FastAPI%20Self--Hosted-121414?style=for-the-badge&logo=fastapi&logoColor=white" alt="FastAPI" />
  <img src="https://img.shields.io/badge/Ads-100%25%20Ad--Free-121414?style=for-the-badge" alt="Ad Free" />
  <img src="https://img.shields.io/badge/Design-Obsidian%20Monolith-1F201F?style=for-the-badge" alt="Design System" />
</p>

---

## Stave Desktop Preview

| Home & Charts | Library & Player | Listening Stats |
| :---: | :---: | :---: |
| ![Stave Desktop — Home & Daily Mix](docs/screenshots/desktop_home.png) | ![Stave Desktop — Library & Player](docs/screenshots/desktop_library_player.png) | ![Stave Desktop — Listening Stats](docs/screenshots/desktop_stats.png) |

---

## Overview

**stave** is an independent, **100% ad-free** music ecosystem crafted with a monochrome editorial aesthetic and native architectures focused on performance, privacy, and audio fidelity:

- **Stave Desktop (`rust/stave-desktop/`)**: native desktop client built with **Tauri 2**, **Svelte 5**, and **Rust**, featuring a native audio engine and an ultra-low-footprint tray mode (**~9–12 MiB RAM** with `0` active WebView2 processes).
- **Stave Core & FFI (`rust/stave-core/`, `rust/stave-ffi/`)**: shared Rust core for the SQLite library, listening stats engine, parsing/merge logic, catalog/streaming clients, and mobile FFI bridge.
- **Stave Android (`app/`)**: native Android app (`com.stavemusic.player`, v2.0.0) built with **Kotlin 2.1.0 + Jetpack Compose Material 3** and **Media3 / ExoPlayer**, with direct on-device stream resolution.
- **Self-Hosted Backend (`backend/`)**: **FastAPI** server (Python 3 + SQLite WAL) handling authentication, HMAC-signed audio streaming proxy, cloud library sync, and Party rooms.
- **Web Player PWA (`website/`)**: web client with a dual-engine audio pipeline and IndexedDB storage.

---

## Key Features

### Native & Studio-Grade Audio Engine
- **Native Desktop Audio & Media3 on Android**: native Rust playback on Stave Desktop and ExoPlayer/Media3 on Android, with smart caching and playback rate control.
- **Loudness & True-Peak Normalization**: `-14 LUFS` target with strict True-Peak ceiling (`AES TD1008 / ITU-R BS.1770-5`), without destructive dynamic range compression.
- **DSP Equalizer & Adaptive Quality**: 5-band graphic equalizer (`60 Hz`, `230 Hz`, `910 Hz`, `3.6 kHz`, `14 kHz`), hardware Bass Boost, and adaptive audio quality.
- **Desktop Tray Efficiency**: closing to the system tray completely tears down the WebView while keeping native audio logic ready (~9–12 MiB RAM, `0` WebView2 processes).

### Local Listening Stats
- **Local SQLite v4 Diary**: entirely local event tracking with additive, idempotent migration (`started_at`, `artist_id`, `album_id`, `source`, `is_party`, `playback_rate`).
- **Selectable Periods**: `7 days | 30 days | 90 days | All time`, counting listening time strictly from valid plays with explanatory tooltips.
- **Editorial Visualizations**: summary hero, primary KPIs with previous-period deltas, daily activity chart (**Chart / Table** toggle), and hourly listening heatmap.

### Stave Party (Synchronized Multi-Device Listening)
- Real-time rooms over **bidirectional WebSockets** with NTP clock alignment (RTT spike filtering and clickless drift correction).
- **Host / Guest** roles with explicit permissions (`allowGuestControls`) and a shared queue.

### Synced Lyrics, Library & Offline
- **Karaoke Lyrics (LRC)** synced to the millisecond.
- **Offline Downloads** and **Local Library** with folder scanning, personal playlists, M3U import/export, and local backup.
- **Non-Destructive Cloud Sync**: read-before-write and deep-merge with tombstones to prevent accidental overwrites across devices.
- **Full Privacy**: zero advertising SDKs and zero third-party trackers.

---

## Design System

Defined in [`DESIGN.md`](DESIGN.md) (**v2.1.0** — *Stave Obsidian Monolith × Apple Music Editorial*):

- **Monochrome Palette**:
  - **Dark Mode (default)**: Obsidian background `#121414`, Smoke Glass surfaces `#181919` / `#1F201F` / `#2A2A29`, Platinum text `#E4E2E0`, Pure White accent `#FFFFFF`.
  - **Light Mode**: editorial background `#EEF0F5`, surfaces `#FFFFFF`, accent `#121414`.
- **Typography**: **Satoshi** (`300–900`) for headings and UI.
- **Brand**: lowercase wordmark **`stave`** and monochrome **C3 Harmonic Stave** logo mark.

---

## Repository Architecture

```text
.
├── rust/
│   ├── Cargo.toml             # Rust workspace (stave-core, stave-ffi, stave-desktop)
│   ├── stave-core/            # SQLite library, v4 stats engine, streaming, sync, and models
│   ├── stave-ffi/             # FFI bridge for Android/native integration
│   └── stave-desktop/         # Desktop app (Tauri 2 + Svelte 5 + TypeScript + Vite)
│       ├── src/               # Svelte 5 views, stats components, and design tokens
│       └── src-tauri/         # Tauri 2 runtime, native playback engine, NSIS installer
├── app/                       # Native Android app (Kotlin 2.1 + Jetpack Compose + Media3)
│   └── src/main/java/com/stavemusic/player/
├── backend/                   # Self-hosted FastAPI backend (auth, streaming proxy, Party WS)
├── website/                   # Web Player PWA
├── docs/
│   └── screenshots/           # Current Stave Desktop screenshots
└── DESIGN.md                  # Design System v2.1.0 specification
```

---

## Build & Test from Source

### 1. Rust Core & Stave Desktop

```powershell
# Run tests across the entire Rust workspace (stave-core, stave-ffi, stave-desktop)
cd rust
cargo test --workspace

# Svelte 5 frontend: type check, unit tests, and build
cd stave-desktop
npm install
npm run check
npm run test
npm run build

# Windows NSIS installer (Tauri 2)
npm run tauri build
```

### 2. Android (`com.stavemusic.player`)

Prerequisites: **JDK 21** (`jdk21/jdk-21.0.2`), Android SDK (`compileSdk 36`, `minSdk 24`).

```powershell
$env:JAVA_HOME = "$PWD\jdk21\jdk-21.0.2"

# Build debug APK
.\gradlew.bat :app:assembleDebug

# Run JVM unit tests
.\gradlew.bat :app:testDebugUnitTest
```

### 3. FastAPI Backend (Self-Hosted)

```powershell
cd backend
pip install -r requirements.txt
python main.py

# Run authentication and API tests
python test_auth_api.py
```

---

## License

**Proprietary Software — All Rights Reserved.**

This repository and all associated source code, assets, and binaries are strictly private and proprietary. Stave is **not** open source: copying, redistribution, modification, or commercial use of any part of this project is prohibited without explicit written permission from the author.
