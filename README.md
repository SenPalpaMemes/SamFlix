# PlexFlix — a Netflix-style Plex client for Android TV

Native Android TV app (Kotlin, Jetpack Compose, Media3/ExoPlayer). Not affiliated with Plex or Netflix.

**Status: compiles and builds on GitHub Actions; not yet run on a device or against a
real Plex server.** Expect behaviour fixes on first use.

## Build

- **GitHub:** push this folder to a repository. The included workflow
  (`.github/workflows/build.yml`) builds the APK on every push; download it from the
  run's *Artifacts* (`plexflix-apk`).
- **Android Studio:** open the folder, let it sync, then *Build > Generate App Bundles or APKs > Build APK(s)*,
  or run `./gradlew assembleRelease`. Output: `app/build/outputs/apk/release/`.

If Gradle can't find a dependency version, bump it in `app/build.gradle.kts`. The
`media3-ffmpeg-decoder` version must match the `media3` version (`<media3>+<n>`).

## Install

`adb connect <tv-ip>` then `adb install -r app-release.apk`, or copy the APK to the
device and open it with a file manager ("Downloader" works on most Android TV boxes).

## What it does

- Sign in with a code at plex.tv/link; picks the fastest server address (LAN first).
- Home: rows from the server's promoted hubs, which include collections pinned to Home,
  plus Continue Watching. One tab per movie/TV library, search, settings.
- The selected title's artwork and synopsis fill the top of the screen. After 5 seconds
  on a title its trailer plays there, from the Plex server's own extras (Plex Pass or
  local trailer files). No YouTube.
- Details pages with seasons/episodes, resume, mark watched, Rotten Tomatoes scores, and
  (server owner only) who is watching now or has watched.
- Kids tab: only titles with the `Kids` label in Plex.
- Automatic quality: lowers the stream bitrate after repeated stalls and raises it when
  the connection recovers, with a notice in the corner. Dropped connections are retried.
- Settings for quality, direct play/stream, passthrough, subtitles, skip intro/credits,
  autoplay next, trailers, reduce motion.
- Playback: direct play first. HDR10/Dolby Vision through the device's decoders; audio
  passthrough for E-AC3/Atmos/DTS/DTS-HD/TrueHD when the TV or receiver supports it,
  FFmpeg software decoding when it doesn't, server transcode as the last resort.
  Refresh-rate matching for 24p. Progress is reported to Plex.

## Code map

| File | Purpose |
|---|---|
| `data/Plex.kt` | All Plex calls: sign-in, server discovery, hubs, metadata, trailers, URLs |
| `data/Models.kt` | Data classes and JSON parsing |
| `ui/Browse.kt` | Billboard + rows layout (Home and library tabs) |
| `ui/Backdrop.kt` | Artwork that turns into the trailer after 5 s |
| `ui/DetailActivity.kt` | Details page and poster grid |
| `ui/MainActivity.kt` | Sign-in, server picker, tabs, search |
| `ui/Settings.kt` | Settings page |
| `player/PlayerActivity.kt` | Playback, HDR/DV decisions, refresh-rate matching, fallback |

## Notes

- `app/sideload.jks` is a throwaway signing key committed so every build can update the
  previous install. Replace it before distributing beyond people you trust.
- The FFmpeg audio decoder (`org.jellyfin.media3:media3-ffmpeg-decoder`) is GPLv3, which
  applies to the app as a whole if you distribute it.
