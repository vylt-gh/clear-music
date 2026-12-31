# Clear Music

<p align="center">
  <img src="app/src/main/res/drawable-nodpi/ic_clear_music_logo.png" alt="Clear Music Logo" width="96" height="96" />
</p>

<p align="center">
  <strong>Local-first Android music player built in the Clear style.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026%2B)-3DDC84?style=flat&logo=android&logoColor=white" alt="Platform: Android" />
  <a href="https://github.com/vylt-gh/clear-music/releases/latest"><img src="https://img.shields.io/badge/Release-v0.1.0-blue?style=flat&logo=github" alt="Release: v0.1.0" /></a>
  <img src="https://img.shields.io/badge/Audio-Media3%20ExoPlayer-4285F4?style=flat" alt="Media3 ExoPlayer" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/License-MIT-green?style=flat" alt="License: MIT" />
</p>


![VIBE-CODED PROJECT](https://github.com/user-attachments/assets/1c8b6895-cbd5-4a23-abf1-683a2427ae5f)

---

**Clear Music** is a minimal local music player for Android using Kotlin, Jetpack Compose, and Media3 (ExoPlayer). It pairs the floating bottom pill and organic expanding drawer from [Clear Browser](https://github.com/vylt-gh/clear-browser) with frosted blur chrome, cover-derived dynamic colors, and word-synced lyrics.

## Preview

<p align="center">
  <img src="preview-tracks.png" alt="Tracks list with living background and frosted pill" width="180" />
  &nbsp;
  <img src="preview-nowplaying.png" alt="Now Playing screen with 3-line rolling lyrics preview" width="180" />
  &nbsp;
  <img src="preview-queue.png" alt="Expanded Queue drawer morphed from bottom pill" width="180" />
  &nbsp;
  <img src="preview-lyrics.png" alt="Centered word-synced lyrics" width="180" />
  &nbsp;
  <img src="preview-settings.png" alt="Settings screen" width="180" />
</p>
<p align="center">
  <em>Tracks &nbsp;•&nbsp; Now Playing &nbsp;•&nbsp; Morphed Queue &nbsp;•&nbsp; Word-Synced Lyrics &nbsp;•&nbsp; Settings</em>
</p>

## Features

- **Media3 playback:** Gapless local playback (FLAC, Opus, WAV, MP3, M4A, OGG) with lock-screen and Bluetooth controls, audio focus, becoming-noisy pause, deterministic shuffle, repeat off/all/one, and persisted queue/position.
- **Floating pill & morphed drawers:** Swipe up on the bottom pill to open the quick navigation menu (or Queue drawer on Now Playing). Swipe left/right on the pill to slide smoothly between previous/next tracks.
- **Curved or straight progress bar:** Mirrored progress rim wrapping the pill and expanded drawer perimeter, or a straight bar along the bottom edge.
- **Frosted blur chrome:** GPU Gaussian backdrop blur (`GraphicsLayer` + `RenderEffect` on API 31+, tinted translucent fallback on API 26–30) with adjustable blur strength.
- **Cover-tinted theme & living background:** Perceptual album-art palette extraction with monochrome-safe neutrals and a smooth audio-reactive background (`AudioProcessor` tap, no `RECORD_AUDIO` permission).
- **Word-synced lyrics:** Local sidecar (`.ttml`, `.lrc`), embedded tags (FLAC Vorbis, Ogg Opus/Vorbis, ID3v2 `USLT`/`SYLT`), and opt-in online lookup (`Binimum`/`lrc.red`, `Unison`, `LRCLIB`, `KuGou`, `NetEase`, `lyrics.ovh`) with disk caching.
- **Library tools:** Tracks, Albums, Artists, Queue, instant Search, folder include/exclude filter, short-clip filter, multi-artist `~` separator support, and predictive swipe-away back navigation.
- **Scrobbling-ready:** Declares `audio` app category and `CATEGORY_APP_MUSIC` for external scrobblers like Pano Scrobbler.

## Requirements

- Android 8.0+ (API 26+)
- Frosted live backdrop blur requires Android 12+ (API 31+)

## Build

```bash
./gradlew testDebugUnitTest assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`. Without signing env vars (`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), Gradle signs the APK with the default debug keystore.

## License

MIT — see [LICENSE](LICENSE).
