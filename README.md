# LEVEL PLAYER

Android starter project for a black/red IPTV media player UI targeting Android phones and Android TV.

## Current starter scope
- Compose login UI with exactly three fields: server URL, username, password.
- Automatic source detection: Xtream (`player_api.php`) or M3U (`.m3u`, `get.php`, `output=m3u`).
- Basic Xtream authentication check.
- Basic M3U download and `#EXTINF` parsing.
- Media3 ExoPlayer dependencies included for the next playback milestone.
- GitHub Actions workflow builds a debug APK and uploads it as an artifact.

## Build
Open this folder in Android Studio (JDK 17, Android SDK 35), sync Gradle, then run `app` or use:

```bash
gradle assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## GitHub mobile workflow
1. Create a new GitHub repository named `LEVEL-PLAYER`.
2. Upload the contents of this folder (not the outer folder itself if the GitHub UI asks for files).
3. Open **Actions** and run **Android APK** (or push to `main`).
4. Download the `LEVEL-PLAYER-debug-apk` artifact from the workflow run.

## Important implementation notes
- Use only playlists and streams you own or are authorized to access.
- M3U URLs can contain credentials already, or use `{username}` and `{password}` placeholders; avoid sharing credential-bearing URLs.
- This is a starter scaffold, not a finished player: channel/movie/series catalogs, EPG, favorites, resume playback, TV focus navigation, and full ExoPlayer screen remain planned milestones.
- For production, store credentials using Android Keystore-backed encryption, avoid logging URLs, validate TLS certificates, and review server-specific API behavior.
