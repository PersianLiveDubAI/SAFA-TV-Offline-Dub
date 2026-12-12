# SAFA TV Offline Dub

Android IPTV starter for **downloadable offline Persian dubbing** with optional online translation and speech services.

## Current scaffold
- Kotlin + Jetpack Compose
- Android Media3 dependencies
- Initial IPTV playlist entry UI
- Android phone/TV-compatible manifest baseline

## Planned pipeline
1. Media3 playback and M3U/M3U8 parsing
2. Audio extraction / buffering and voice activity detection
3. Offline ASR model manager
4. Local translation to Persian
5. Persian offline TTS
6. Optional online translation/TTS fallback (user opt-in)
7. Audio/video synchronization, latency controls and benchmarking

## Important
This is an initial scaffold, **not a functioning dubbing engine yet**. Real-time fully offline dubbing requires device-specific benchmarking of model memory, compute, latency, and Persian voice quality. Do not embed API keys in the APK or repository.

## Build
Open this folder in Android Studio (JDK 17 recommended), sync Gradle, then run the `app` configuration.
