# LEVEL PLAYER

Android media-player app for phones and Android TV, with a black-and-red interface and Arabic/English UI.

## Included
- Login screen with exactly three fields: server URL, username, and password.
- Supports both `http://` and `https://` server and stream URLs.
- Xtream authentication and HLS (`.m3u8`) live channels at sign-in; movies and series load only when their sections are opened to reduce memory use on phones.
- Xtream short EPG and XMLTV (including gzip-compressed feeds) guides for M3U playlists that provide `url-tvg`/`x-tvg-url` and channel `tvg-id` values.
- M3U playlist loading, grouping, and basic live/movie/series classification.
- Home, live TV, movies, series/episodes, search, favorites, and continue-watching screens.
- Media3 playback for progressive and HLS streams, with playback-position restore, favorites, and history stored locally.
- Direct-file downloads and live-stream recordings with transfer status and local playback. HLS offline downloads/recordings are not supported.
- Android TV launcher support and a GitHub Actions debug-APK build.

EPG availability depends on the playlist/provider. Downloads and recordings are limited to direct streams; interrupted transfers are reconciled on the next app start. Scheduled DVR, HLS offline capture, and provider-specific features beyond the common Xtream API are not included.
Provider catalog responses are parsed incrementally, bounded to 128 MiB and 30,000 entries per section. The app requests a larger Android heap and keeps only episodes in its auxiliary item cache to reduce duplicate catalog memory.

## Build locally
Open the repository root in Android Studio with JDK 17 and Android SDK 35, or use the checked-in Gradle 8.9 wrapper:

```bash
./gradlew assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Build from GitHub on mobile
1. Push the repository to GitHub.
2. Open **Actions** and run **Android APK**, or push a commit to `main`/`master`. The workflow uses the repository's Gradle wrapper.
3. Open the completed workflow run and download the `LEVEL-PLAYER-debug-apk` artifact.

## Important
- Use only playlists and streams you own or are authorized to access.
- M3U URLs may already contain credentials or use `{username}` and `{password}` placeholders; do not share credential-bearing URLs.
- HTTP is enabled to support servers that do not offer TLS. HTTP sends credentials and video traffic without encryption; prefer HTTPS whenever available.
- Login credentials are held only in the active app session and are not saved to preferences. Favorite/history identifiers and watch positions are stored locally.
- Transfer metadata and files are stored in app-private storage; interrupted direct downloads are not resumable.
- Xtream stream URLs include credentials as required by the common API; the app does not log those URLs.
