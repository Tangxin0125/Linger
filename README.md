# Linger

[简体中文](README.zh-CN.md)

**Wear your self-hosted music library on your wrist.**

Linger is a standalone [Navidrome](https://www.navidrome.org/) client designed for round Wear OS screens. You can browse your self-hosted music library and stream music directly on your watch, or download songs in advance to keep listening when you’re offline. No companion phone app is needed.

![Linger’s Wear OS home screen, full-screen player, and playback queue](docs/linger-demo-en.png)

## Highlights

- **A player designed for round screens.** Expand the album art from the home screen to open the full-screen player, then drag along the progress ring to seek.
- **Browse and search on your watch.** Browse your music library freely, or search for songs, albums, and artists.
- **Stream online and listen offline.** Manually cache individual songs or playlists, cache songs as you listen, or download individual songs to `Music/Linger`. Set audio quality separately for streaming, caching, and downloading.
- **Browse your music library** Browse artists, albums, genres, and more.
- **Arrange the home screen the way you like.** Choose from seven color schemes, show, hide, and reorder home sections, and use the interface in multiple languages.
- **Automatic switching between primary and backup addresses** Set two access paths for the same Navidrome server. The backup address can be used when the primary address is unreachable.

## Screenshots from a Watch

<p align="center">
  <img src="docs/screenshots/album.png" alt="Album details with play, shuffle, and track list" width="280">
</p>

<p align="center">
  <img src="docs/screenshots/search.png" alt="Music library search with categories for songs, albums, and artists" width="280">
</p>

<p align="center">
  <img src="docs/screenshots/settings.png" alt="Linger settings for the server, color scheme, audio quality, cache, home sections, and language" width="280">
</p>

## Quick Start

1. Install Linger on a watch running **Wear OS 6 or later (Android API 36+)**.
2. Open Linger and enter your Navidrome server address (no `http` or `https` prefix needed), username, and password. If the same server is reachable through another path, you can enter a backup address too.
3. Tap **Connect to server**

## Offline Playback and Compatibility

- **Downloaded songs** are saved in `Music/Linger` and aren’t deleted when you clear the cache or sign out. Both saved and cached songs can be played offline.
- Linger uses both the OpenSubsonic API and Navidrome-specific endpoints. Compatibility with other Subsonic servers is not guaranteed.

## Build from Source

Before building:

- Install JDK 17 or a newer compatible version (tested with JDK 23), and make sure `java` is on your `PATH` or `JAVA_HOME` points to the JDK.
- Install Android SDK Platform 36. Set `ANDROID_HOME` to the SDK root, or set `sdk.dir` in `local.properties` at the project root.
- On Windows, use a project path containing only ASCII characters, such as `C:\Projects\Linger`.

Build a debug APK from the project root:

```sh
./gradlew :app:assembleDebug
```

On Windows PowerShell, run `./gradlew.bat :app:assembleDebug`.

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. No release signing key is needed.

The project uses Kotlin, Compose for Wear OS, Media3, Room, DataStore, and WorkManager.

## License

Linger is licensed under the [MIT License](LICENSE).
