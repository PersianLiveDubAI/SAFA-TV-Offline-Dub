# SAFA TV Offline Dub — 0.4.3

Android IPTV player with multilingual offline speech recognition, Persian offline speech synthesis, and on-device translation-to-Persian.

## Changes in 0.4.3

- Fixed tar extraction to copy exactly each archive entry (the previous unbounded copy could consume the rest of the archive into the first file, leaving model files missing).
- Whisper and Persian Gyro progress no longer reaches 100% when only the archive download is complete. Extraction, file validation, final installation, and post-install verification have separate progress phases; 100% is shown only after installation succeeds.
- Whisper and Gyro model files are checked both before engine initialization and after installation. A failed engine initialization releases the already-created recognizer.
- Offline dubbing now checks that the selected source-language and Persian ML Kit translation models are already installed before activating the microphone. Translation during dubbing no longer attempts a network model download.
- Increased app text sizes slightly and narrowed the channel search field.
- Increased stream buffering for unstable/slow links and configured additional playback retries.

## Changes in 0.4.2

- Whisper and Persian Gyro downloads now retry interrupted transfers and resume partial downloads when the server supports HTTP range requests.
- Model installation is staged and validated before replacing the installed model; a failed install preserves the previous working model.
- The app checks the full Whisper encoder/decoder/token files and the Piper model, tokens, and eSpeak data before enabling offline dubbing.
- Download progress now reports separate extraction, validation, and installation phases instead of appearing stuck at 100%.
- Translation readiness checks both the selected source-language model and the shared Persian target model.
- Increased small interface text and made the channel search field slightly narrower.
- Increased streaming buffers and HTTP timeouts to improve playback on slow or unstable internet connections.

## Changes in 0.4.1

- Whisper Tiny multilingual is downloaded from the official sherpa-onnx ASR release archive and unpacked/validated before being marked installed.
- Persian Piper Gyro is downloaded from the official sherpa-onnx TTS release archive, unpacked, and validated before being marked installed.
- Download requests follow redirects, use longer timeouts, write to temporary files, validate completed downloads, and show animated progress while downloading.
- ML Kit translation language models show a downloaded checkmark after successful download and are checked again when the app opens.
- Microphone capture uses the Android voice-recognition audio source and non-blocking reads. Capture pauses during recognition/translation/TTS playback to avoid the speaker output feeding back into the microphone.
- The channel search field is smaller.
- Added a local activation screen. Activation key: `۱۴۰۰safatv۱۴۰۰`.

## Offline dubbing engines

- **Speech recognition:** sherpa-onnx with multilingual Whisper Tiny. Supports Persian, English, Turkish, Arabic, French, German, Spanish, Russian, and Hebrew. The model is downloaded into app-private storage; inference runs locally.
- **Persian voice:** sherpa-onnx VITS using Piper `fa_IR-gyro-medium`. The voice and phonemizer data are downloaded once and run locally, independent of Android/Samsung TTS.
- **Translation:** existing Google ML Kit Translate workflow retained. Translation models are downloaded per source language and then work offline.

The first download of speech, voice, and translation models requires an internet connection. After download, speech recognition, Persian speech generation, and translation work offline.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35. The sherpa-onnx Android artifact is resolved from JitPack. The project archive does not include a Gradle wrapper.

```bash
gradle assembleDebug
```

## Important testing note

This source update has not been built with Android Gradle Plugin or tested on a physical Android phone in this environment. Validate dependency resolution, model downloads, microphone capture, translation, and audio playback on the target device before distributing an APK. Whisper Tiny and neural Persian TTS can be CPU-intensive on entry-level phones.

The activation key is embedded in the app for local gating only; it is not a secure licensing system and can be extracted from a modified APK.
