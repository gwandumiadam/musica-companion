# Musica Companion (Android)

A companion app for your Pixel + **Poweramp** / **Music Player** that audits what Spotify music you already own locally and shows you exactly what's missing.

**What it does**
- Imports your Spotify library as **metadata only** (Liked Songs, saved albums, playlists) via Spotify's official read-only Web API, or from Spotify's "Download your data" ZIP / a CSV / a pasted list.
- Scans audio files on your phone through Android's MediaStore (MP3, FLAC, M4A, OGG, OPUS, WAV, …).
- Fuzzy-matches artist + title + album to classify every Spotify track as **Owned / Unsure / Missing**, with a confidence score.
- Aggregates results into album-level coverage.
- Lets you jump to a matched local file in Poweramp or your Music Player, search a missing track on Bandcamp / Amazon MP3 / Qobuz, and export the missing list as a text checklist.

**What it does *not* do**
- It never downloads, records, decrypts, or extracts audio from Spotify. Spotify offline files are DRM-protected and stay inside the Spotify app. This app helps you build a legitimately owned DRM-free library instead.

## Setup

Requires **Android 8+ (API 26)** and **JDK 17+**.

1. Open this folder in **Android Studio** (Ladybug or newer), let Gradle sync, and run on your Pixel.
   - Or from a terminal with Android SDK installed: `gradle.bat assembleDebug`
2. Grant **Music/audio access** when prompted so the app can scan `/Music` and `/Download`.

### Connecting Spotify (recommended)

1. Go to <https://developer.spotify.com/dashboard> and **Create an app** (free).
2. In **Settings → Redirect URIs**, add: `musica-companion://callback`
3. Copy the **Client ID** into the app's *Import* sheet and tap **Authorize Spotify (read-only)**.
4. Approve the read-only permissions (`user-library-read`, `playlist-read-private`, `playlist-read-collaborative`).

Personal use of your own account works with a development app (25 user limit). No audio scopes are requested.

### Alternative imports

- **Spotify → Settings → Privacy → Download your data**: request the ZIP, then choose it in *Import → Choose file*. The app reads streaming history and playlist JSONs and deduplicates them into a track list. (Note: Liked Songs are not included in every Spotify data export — the API connection is the most complete source.)
- Any **JSON**, **CSV** (`Artist,Title,Album`), or plain text file with one `Artist - Title` per line.
- Paste a list directly into the *Import* sheet.

Re-importing merges new tracks into the existing snapshot rather than replacing it.

## How matching works

`Matcher.kt` normalizes text (lowercase, de-accent, strip `(Remastered)` / `[Explicit]` tags and punctuation), then computes a weighted similarity of title (token Dice + Levenshtein) and artist (best pairwise match across multi-artist credits), with a small bonus for matching album names. Tracks with a matching title but a different artist are capped below the "Owned" threshold so covers aren't counted as the original recording.

- ≥ 84% → **Owned**
- 68–84% → **Unsure** (usually a live version, remix, or different mastering)
- < 68% → **Missing**
- Albums with ≥ 60% owned tracks are marked as owned albums.

Matching is pure Kotlin in `domain/Matcher.kt` and covered by JVM unit tests (`gradle.bat testDebugUnitTest`).

## Buying DRM-free music

Once you have the missing checklist, buy files from [Bandcamp](https://bandcamp.com) (MP3/FLAC/WAV, no DRM), Amazon MP3, Qobuz, or the iTunes Store. Put the downloaded files in `/Music` on your Pixel, tap **Rescan** in the app, and Poweramp will see them.

## Planned next

- Export Spotify playlists as Poweramp-ready `.m3u` files from the tracks you own
- Purchase-progress tracking and album-level shopping list
- Optional album-art display

This is metadata/library tooling only; it is not affiliated with Spotify AB.
