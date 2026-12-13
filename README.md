# BeatFetcher

BeatFetcher is an Android music downloader and local audio player. It lets users submit supported video links for audio extraction, convert local videos to audio, organize downloaded tracks, and play music with queue, shuffle, playlist, and background playback controls.

> **Content responsibility:** Only download or convert material you have permission to use. Users are responsible for following applicable laws and the source service's terms. This project does not bypass DRM or access controls.

## What the app does

### Extract and convert audio

- Accepts supported video links in the extractor screen, including links shared to BeatFetcher from another app.
- Fetches available metadata and audio stream information through NewPipe Extractor.
- Downloads audio and converts it to M4A (AAC in an MP4 container) using Media3 Transformer.
- Converts a local video selected by the user into an audio-only M4A file.
- Saves completed files to the device music library through MediaStore.
- Shows download and conversion progress, and supports cancelling work.

### Manage downloads

- Shows the local downloaded library and updates it as files are added or removed.
- Stores download records in a Room database.
- Detects duplicate requests for the same video while work is queued or active, and cleans up duplicate library records where safe.
- Keeps background download work in WorkManager so it can continue when the app screen is left or the user switches apps.
- Limits transfers to one at a time on metered connections and allows up to three concurrent transfers on unmetered Wi-Fi.

### Play and organize music

- Plays local audio through Media3 ExoPlayer and a MediaSession-backed playback service.
- Continues playback with foreground media controls and a system notification when the app is backgrounded.
- Supports play/pause, next/previous, shuffle, queue management, and saving playback order as a playlist.
- Provides a separate playlist area for saved playback orders, including a shuffled order.
- Lets users mark recordings or other audio they do not want included in normal music playback.
- Supports light and dark appearances, with colors adapted to the active app mode.

## Screens and navigation

BeatFetcher has two primary modes, switched using the animated header control:

- **Extractor:** enter or share a link, preview available information, and start a download or conversion.
- **Media player:** browse local audio, view now playing, manage the queue, and open saved playlists.

The header also provides the appearance variant gesture. The UI is built with Jetpack Compose and Material 3; new screens should use the existing theme colors and components.

## Project structure

```text
app/src/main/java/com/example/youtubetomp3/
├── data/          Room entities/database and preference helpers
├── di/            Hilt dependency injection setup
├── newpipe/       NewPipe link and stream processing
├── repository/    Download data access and persistence
├── service/       Download worker, conversion, playback, and media session services
├── ui/            Compose screens, UI state, and ViewModel
├── util/          Update, appearance, and shared utility code
├── BeatFetcher.kt Application class
└── MainActivity.kt App entry point, navigation, and system integration
```

Resources such as themes, splash screen assets, icons, and strings live under `app/src/main/res/`. Gradle wrapper files and project-level configuration live in the repository root and `gradle/`.

## Architecture and data flow

The app uses a UI / ViewModel / repository design with Hilt dependency injection:

1. The Compose UI sends user actions to `MainViewModel`.
2. The ViewModel validates input, checks duplicate work, and schedules persistent downloads with WorkManager.
3. `YouTubeDownloadWorker` coordinates metadata and stream lookup with the NewPipe integration, then delegates downloading and M4A conversion to `AudioDownloadService`.
4. Completed files are written to MediaStore and recorded through the repository and Room database.
5. Room flows update the UI library; playback is handled by `AudioPlayerService` and exposed to Android through the playback foreground service and MediaSession.

Network-aware concurrency is centralized in the download worker. WorkManager owns durable download scheduling; the playback service owns ongoing audio playback. These are separate lifecycles so leaving the UI does not stop either task.

## Build and run

### Requirements

- Android Studio with Android SDK Platform 37 and the Android build tools required by the Android Gradle Plugin.
- JDK 17 to run Gradle, as configured in `gradle.properties`.
- JDK 21 available for the configured Kotlin/Java toolchain.
- Android device or emulator running Android 11 (API 30) or later.

The application ID is `com.beatfetcher.ytmp3`. The module currently targets SDK 37, has minimum SDK 30, and declares version `2.1.4` (version code `14`).

### Build a debug APK

From the repository root:

```bash
# Windows
./gradlew.bat :app:assembleDebug

# macOS / Linux
./gradlew :app:assembleDebug
```

The APK is written beneath `app/build/outputs/apk/debug/`. To install on a connected device:

```bash
./gradlew.bat :app:installDebug
```

Use `./gradlew` instead of `./gradlew.bat` on macOS or Linux. You can also open the repository in Android Studio and run the `app` configuration.

### Release builds

Release signing is optional for local builds. To sign a release, provide `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as Gradle project properties or through a secure CI secret configuration. Do not commit keystores, signing passwords, or private keys. Configure release signing in your own environment before distributing a release.

## Permissions and Android behavior

The manifest declares network access and network-state access for extraction and connection-aware scheduling; notification and foreground-service permissions for downloads and playback; media read permissions for library access; and package-install permission for the in-app update installation flow. Android controls when runtime permissions are required and may display system confirmation before installing an update.

The app uses MediaStore for public music output and scoped storage on modern Android versions. Background download execution is managed by WorkManager, while active playback uses a media playback foreground service. Battery restrictions and manufacturer-specific background policies can still affect when Android schedules deferred work.

## Main technologies

- Kotlin and Coroutines / Flow
- Jetpack Compose and Material 3
- AndroidX lifecycle, Navigation Compose, and WorkManager
- Hilt dependency injection
- Room and DataStore Preferences
- Media3 ExoPlayer, MediaSession, and Transformer
- NewPipe Extractor for supported source metadata and stream discovery
- OkHttp and Coil

Plugin and dependency versions are maintained in the Gradle files; consult those files for the authoritative current versions.

## Development notes

- Keep new UI aligned with the app's Compose theme rather than hardcoding colors.
- Preserve the separation between persistent download work and playback service lifecycle.
- Use unique WorkManager work for a video so repeated taps do not schedule duplicate downloads.
- Keep database entity/schema changes in sync with Room configuration and migration behavior.
- Do not commit generated output (`build/`, `.gradle/`), local machine configuration (`local.properties`), APK/AAB files, or signing credentials. The repository `.gitignore` covers these common items.

## License and third-party notices

See [`LICENSE`](LICENSE) for the project license and [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) for third-party component notices and licenses. Review those files before redistributing the app or its dependencies.
