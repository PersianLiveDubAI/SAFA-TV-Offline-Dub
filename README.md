# SAFA TV Offline Dub — 0.4.3

Android IPTV player with multilingual offline speech recognition, Persian offline speech synthesis, and on-device translation-to-Persian.

## Changes in 0.4.3

- Fixed TAR.BZ2 extraction: each TAR entry is now copied by its declared size. The previous stream-wide copy could consume the rest of the archive as the first file, leaving Whisper/Piper model files corrupt or missing.
- Fixed Persian Gyro validation: the official `tokens.txt` file is under 1 KB, so the previous 1 KB minimum incorrectly rejected the valid model after the download reached 100%.
- Added visible download, extraction, validation, and final-install progress phases for Whisper and Gyro; 100% now means the model passed post-install validation.
- Re-checks Whisper encoder/decoder/tokens and Gyro ONNX/tokens/eSpeak data after the final atomic install.
- Prevents microphone activation until the Whisper and TTS engines load successfully and the selected source-to-Persian translation models are already installed.
- Runtime translation no longer attempts a model download for every utterance; translation is performed only with the downloaded ML Kit models, so the dubbing loop can run offline.
- Increased compact UI text, narrowed the channel search field, and enlarged its touch height.
- Increased IPTV buffering and network timeouts for slow or unstable connections.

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
