# Manga Downloader for Android

[Русский](README.md) · English

Download manga chapters from a link and save them as CBZ or ZIP archives. The Android app uses Kotlin and Jetpack Compose with the original Go download engine.

**[Download the APK](https://github.com/its-ealu/manga-downloader-android/releases/download/v0.2.0-alpha.1/manga-downloader-android-v0.2.0-alpha.1.apk)** · [Release notes and checksum](https://github.com/its-ealu/manga-downloader-android/releases/tag/v0.2.0-alpha.1)

The preview APK uses a debug signature and requires Android 7.0 or later on ARM64 or x86-64.

## Download chapters

1. Paste a series or chapter link, or share it to Manga Downloader from another app.
2. Select a chapter. For several chapters, tap the checklist icon or long-press a chapter, then mark the chapters or enter a range such as `12–20`. A range includes all available releases with matching numbers.
3. Use the export settings to choose CBZ or ZIP and keep the original images or convert them to PNG. Tap Download. The first batch prompts you for a folder. The app remembers that folder for the series and saves one archive per chapter. You can change or forget the folder in export settings.

Recent series let you reopen a series and jump to the next available chapter. The app downloads one chapter at a time in its own process. Cancelling leaves completed archives in the selected folder. Some sites require desktop Chromium.

<img src="android/screenshots/chapters.png" width="300" alt="Chapter list with export controls in Manga Downloader for Android">

## Build from source

Open the `android/` directory in Android Studio. Install JDK 17 or 21, Go 1.26 or later in `PATH`, Android SDK Platform 36, Build Tools 36.0.0, and NDK 28.2.13676358. Set the SDK location in `local.properties` or through `ANDROID_HOME`.

Run `./gradlew assembleDebug` from `android/` (on Windows, run `.\gradlew.bat assembleDebug`). Gradle builds the Go bridge and writes the APK to `app/build/outputs/apk/debug/app-debug.apk` under that directory.

The Android port is based on [elboletaire's Manga Downloader](https://github.com/elboletaire/manga-downloader) and is distributed under [AGPL‑3.0](LICENSE).
