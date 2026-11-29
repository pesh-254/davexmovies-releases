# DavexMovies — Android app

The native Android app for **DavexMovies** (the movie site at
freemovieboxhd.com), built to full parity with the web version: same
catalogue, same sections, same music experience, same design language —
native Kotlin + Jetpack Compose.

- **Package:** `com.davex.movies`
- **Version:** 2.0.0 (versionCode 200)
- **minSdk 24 · target/compileSdk 34**
- **Backends:** Davex's movie API (`https://davexobitomovieapi.devs.surf`),
  the website's own API layer for Sports/WWE (`https://freemovieboxhd.com/api/…`),
  the YTM provider for radio/lyrics, and Supabase (same project as the site)
  for accounts.

## Features

- **Home** — hero banner carousel, category tabs (All / Movies / Series /
  Anime), Continue Watching rail with resume, catalogue rails.
- **Sections** — Kids, ShortTV, DramaBox, Adults (behind a one-time 18+
  gate), each with family home shelves and section-scoped search.
- **Search** — debounced search with type-ahead suggestions and real
  Popular Searches chips (the API's tracked terms).
- **Details** — backdrop header, meta, genres, overview, season selector
  with episode lists (TVMaze episode titles when the API has them),
  related titles.
- **Video player** (Media3/ExoPlayer) — canonical `/play/{id}` streams,
  quality switching from `available_qualities`, subtitles from
  `/captions/{id}`, resume positions, Continue Watching bookkeeping,
  picture-in-picture, rotation toggle.
- **Live TV** — IPTV channels from the iptv-org index (Kenya first, as on
  the site) plus WWE events and Football/Basketball catalogues via the
  site's `/api/sports` + `/api/wwe` (Davex API first, FrameX fallback) —
  everything plays in the same player.
- **Music** — Davex's native catalogue leads (DAVEX-badged shelves), then
  YouTube Music shelves (songs, albums, playlists, artists); category
  chips and merged search (native first); album/playlist pages; playback
  through a Media3 `MediaSessionService` with notification + lock-screen
  controls, queue, Up Next radio mix (autoplay-next), shuffle/repeat,
  seek, lyrics, and a music-video mode. A persistent now-playing bar sits
  above the bottom navigation, like the website's player.
- **Downloads** — movies, episodes and music saved to the device
  Downloads folder (MediaStore, `Download/DavexMovies`) with progress,
  an in-app Downloads screen and offline playback. **Guests cannot
  download** — the sign-in gate is deliberate product design, same as
  the website.
- **Accounts** — Supabase email sign-in/sign-up (same project as the
  site; email confirmation flow included), persisted session with
  refresh, Profile screen.
- **Languages** — the site's 8 languages (English, Kiswahili, Français,
  Deutsch, हिन्दी, Español, Português, العربية) with the website's own
  52-key dictionary; selection persists and drives the app chrome.

## Design

The UI mirrors the website's design system (from `src/index.css`):
background `#0D0D0D`, card `#141414`, secondary `#1F1F1F`, muted/border
`#262626`, muted text `#8C8C8C`, foreground `#F2F2F2`, primary crimson
`#E41B1B`, 8dp radii, Inter-style type. The bottom navigation reproduces
the site's mobile bar item-for-item and in order: **Home, Search, Kids,
ShortTV, DramaBox, Adults, Music, Downloads, Profile** (scrollable,
20dp icons, 10sp labels, active = crimson on a crimson/10 pill).
The launcher icon is the emerald D/play mark on near-black.

## Architecture

Single-module app (`app/`), manual dependency graph (no DI framework):

```
data/remote      Retrofit services + tolerant DTOs for Davex's API,
                 the site /api layer and the YTM provider
data/repository  DavexRepository (catalogue, playback, families, live),
                 IptvRepository (channel index parsing)
data/local       DataStore: language, Adults gate, resume/Continue
                 Watching, downloads registry, Supabase session
data/auth        Supabase email auth over REST (GoTrue)
data/downloads   MediaStore download manager with progress
music/           MusicRepository, MediaSession PlaybackService,
                 MusicController (queue + Up Next radio)
ui/              Compose screens + ViewModels (StateFlow), theme,
                 navigation, Media3 PlayerActivity, translations
```

API field shapes are unstable upstream, so DTOs are nullable/defaulted
with tolerant serializers and the JSON-passthrough endpoints (families,
sports, captions, YTM collections) are parsed defensively.

## CI

`.github/workflows/build.yml` runs on push and manual dispatch:
JDK 17 → Gradle 8.7 (`gradle/actions/setup-gradle`; the Gradle wrapper
is also committed) → `./gradlew :app:assembleRelease` → prints all APK
sizes → **size gate: the arm64-v8a APK must be ≤ 10 MB (10,485,760
bytes)** → uploads the APKs as workflow artifacts.

Release builds use ABI splits (arm64-v8a, armeabi-v7a, x86_64 +
universal APK), R8 minification and resource shrinking to stay small.

> **Size note:** the full feature set (Media3, Coil, Compose, extended
> icons) puts real pressure on the 10 MB arm64 gate. The build is
> configured to give it the best chance (splits + minify + shrink), but
> if CI reports the gate failing, that is a deliberate, visible signal —
> no features were cut to fit.

## Signing

Release builds are currently **debug-signed** so CI produces installable
test APKs. Before the first public release:

1. Generate the release keystore (fresh — there is no Expo-era keystore
   to reuse; the package id is new).
2. Store it + passwords as CI secrets / `keystore.properties`
   (gitignored), and wire `signingConfigs.release` in
   `app/build.gradle.kts` (marked with a `TODO(RELEASE)` comment).
3. Keep the keystore backed up — losing it means losing the app's
   update identity.

## Config

Supabase URL + publishable key are client-public values (the website
ships the same ones in its bundle). They are compiled in as BuildConfig
fields from `supabase.properties` (gitignored) with the site's public
values as defaults in `app/build.gradle.kts`, so CI builds work out of
the box.
