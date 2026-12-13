# SAFA TV Offline Dub — 0.3.0

Android IPTV player with M3U management, Persian offline speech recognition, translation-to-Persian and Persian TTS playback.

## Speech engines

- Persian speech recognition uses the Vosk Android engine. The app downloads the official `vosk-model-small-fa-0.42` model (about 53 MB) on first request and stores it in app-private storage. After download, Persian recognition runs locally without internet.
- Other selected input languages use the Android SpeechRecognizer service. Offline support depends on the recognition engine and language model installed by the device manufacturer/provider. Android 13+ model download is requested from the selected recognition service where supported.
- Translation uses Google ML Kit Translate. Each selected source language is downloaded as a source-to-Persian pair; Persian is the target language in each pair and does not have a separate target-only model download.
- Persian text-to-speech uses the installed Android TTS engine. The app checks Persian voice availability and opens the engine's install-data screen. Android does not permit an app to silently install a system TTS voice package.

## Dub microphone behavior

While the app speaks its Persian dub, the Vosk recognizer pauses processing microphone samples so it does not transcribe its own speaker output. The recognizer remains allocated and resumes after speech playback; a temporary recognition or translation error does not switch off the dub toggle.

## M3U and player

- Imported M3U files and URL playlists can be saved with a user-defined name and their source address. Saved entries can be reloaded or deleted.
- Channel logos from `tvg-logo` are displayed when present; otherwise a TV icon is shown.
- The player fills the available frame and uses zoom in full-screen mode. Vertical swipe on the right half adjusts volume; swipe on the left half adjusts screen brightness.
- UI accents use a gold palette.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35, or run:

```bash
gradle assembleDebug
```

The Persian Vosk model is downloaded by the app after installation, not bundled in the APK.
