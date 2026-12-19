# DavexMovies — Android app

The native Android app for **DavexMovies** (the movie site at
freemovieboxhd.com), built to full parity with the web version: same
catalogue, same sections, same music experience, same design language —
native Kotlin + Jetpack Compose.

- **Package:** `com.davex.movies`
- **Version:** 2.1.9 (versionCode 219)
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
- **Required updates** — a startup version check blocks navigation while
  checking; when an update is available, users must download and install it
  before returning to the app. The prompt shows no release notes or version
  details and displays download progress when available.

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

The repository-root `.github/workflows/build.yml` runs tests and builds
release APKs on push or manual dispatch using JDK 17 and Gradle 8.7. It
uploads APK artifacts and publishes them to `pesh-254/davexmovies` using
the version name in `app/build.gradle.kts` for the release tag/name. A
repo-scoped `RELEASES_TOKEN` is required for cross-repository publishing;
`KEYSTORE_B64` and `KEYSTORE_PASSWORD` select the existing release signing
configuration when present.

Release builds use ABI splits (arm64-v8a, armeabi-v7a, x86_64 +
universal APK). Minification and resource shrinking are currently disabled
in `app/build.gradle.kts`.

> **Size note:** the full feature set (Media3, Coil, Compose, extended
> icons) puts real pressure on the 10 MB arm64 gate. The build is
> configured to give it the best chance (splits + minify + shrink), but
> if CI reports the gate failing, that is a deliberate, visible signal —
> no features were cut to fit.

## Signing

When `KEYSTORE_B64` and `KEYSTORE_PASSWORD` are configured in repository
Actions secrets, CI uses the existing `releaseCi` signing configuration;
without them it creates a debug-signed build. Keep the existing keystore
backed up because updates must use the same signing identity.

## Config

Supabase URL + publishable key are client-public values (the website ships
the same ones in its bundle). They are compiled in as BuildConfig fields
from `supabase.properties` (gitignored), with the site's public values as
defaults. The MovieBox signing key is read from the
`MOVIEBOX_HMAC_KEY_B64` environment variable in CI or from the ignored
`secrets.properties` file for local builds; it is not stored in source.
Because this value is used by the Android client, it is present in the
installed APK and can be extracted. For a key that must remain confidential,
move signing to the API server and have the app call that server instead.
