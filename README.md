# SAFA TV Offline Dub — 0.4.0

Android IPTV player with local multilingual speech recognition, Persian offline dubbing, and on-device translation-to-Persian.

## Offline dubbing engines

- **Speech recognition:** sherpa-onnx with the multilingual Whisper tiny model. One shared model supports Persian, English, Turkish, Arabic, French, German, Spanish, Russian, and Hebrew. The model is downloaded into app-private storage and inference runs on the device; it does not call Android `SpeechRecognizer` or Samsung's recognition service.
- **Persian voice:** sherpa-onnx VITS using the Piper `fa_IR-gyro-medium` voice. The voice and its phonemizer data are downloaded once and run locally; it does not use Android `TextToSpeech` or Samsung's TTS engine.
- **Translation:** the existing Google ML Kit Translate workflow is retained. Translation models are downloaded per source language to enable on-device translation after download. Hebrew is included in the source-language list.
- The first download of speech and voice models requires an internet connection. Once downloaded, speech recognition and Persian speech generation run offline. Translation is also offline after its language-pair model has been downloaded.

## Model downloads

The app downloads the quantized Whisper tiny encoder/decoder and token file from the sherpa-onnx Whisper model repository. The Persian Piper voice bundle is downloaded from sherpa-onnx model releases. Model files are stored in the app's private files directory, not inside the APK.

## Dub microphone behavior

The microphone is captured locally at 16 kHz. Short utterances are detected using a silence threshold and transcribed locally; the resulting text is translated to Persian with the existing ML Kit translator and spoken by the local Piper voice. The capture loop pauses while recognition/translation/synthesis is running, then resumes.

## M3U and player

- Imported M3U files and URL playlists can be saved with a user-defined name and their source address. Saved entries can be reloaded or deleted.
- Channel logos from `tvg-logo` are displayed when present; otherwise a TV icon is shown.
- The player fills the available frame and uses zoom in full-screen mode. Vertical swipe on the right half adjusts volume; swipe on the left half adjusts screen brightness.
- UI accents use a gold palette.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35. The sherpa-onnx Android artifact is resolved from JitPack. The project uses the standard Gradle build:

```bash
gradle assembleDebug
```

A Gradle wrapper is not included in the original project archive. The first build needs internet access to resolve Gradle dependencies. The speech and voice model files are downloaded by the app after installation, not bundled in the APK.

## Important testing note

This source update has not been built or tested on a physical Android device in this environment. Validate the Gradle dependency resolution, model downloads, audio input/output, and real-time performance on the target phone before distributing an APK. Whisper tiny and neural Persian TTS can be CPU-intensive on entry-level phones.
