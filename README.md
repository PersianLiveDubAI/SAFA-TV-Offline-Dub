# SAFA TV Offline Dub 0.8.1

Android IPTV player with Gemini Live Persian dubbing and a separate offline Whisper + ML Kit + Piper/Gyro dubbing path.

## Changes in 0.8.1
- Switched the online speech path to the dedicated `gemini-3.5-live-translate-preview` model and explicitly set Persian (`fa`) as the target language with target-language audio echo enabled.
- Coalesced ExoPlayer's small decoded PCM callbacks into 100 ms mono PCM16/16 kHz frames before sending them to Gemini Live.
- Added a 200 ms startup prebuffer and a larger FIFO AudioTrack buffer for returned PCM16/24 kHz audio to reduce initial underruns and fragmented playback.
- Removed premature UI state changes from WebSocket status callbacks; the UI only marks the session connected after `setupComplete` and successful `connect()`.
- Preserved encrypted API-key ciphertext if Android Keystore cannot decrypt it; the app now reports the recovery problem rather than silently deleting the saved key.
- Increased IPTV buffering for unstable connections, added 10 retries for recoverable load errors, and included DASH and RTSP Media3 modules in addition to HLS/progressive playback.
- Bumped Android version to 0.8.1 (versionCode 32).

## Important limitations
- The app still depends on the provider's stream being reachable and using a supported codec/protocol. No player can guarantee every IPTV source will play on every weak network. The larger buffer trades startup delay and memory for fewer stalls.
- Gemini Live requires internet, a valid API key, model availability, and quota. A successful WebSocket setup does not guarantee uninterrupted translation or speech generation.
- The online pipeline uses Gemini's speech-to-speech translation and its output transcription for Persian captions; it is not a separate local Whisper/ML Kit/Piper chain.
- Offline dubbing remains separate and requires the Whisper, ML Kit language, and Persian Piper/Gyro models to be downloaded first.
- Hardware microphone noise suppression/echo cancellation does not apply to decoded digital IPTV audio; the app processes ExoPlayer's PCM stream directly.
- This archive is source code, not an installable APK. It must be built with JDK 17 and Android SDK 35. The project does not include a Gradle wrapper.
- No APK build or physical-device test was performed in this environment.

## Build
Open the project in Android Studio with JDK 17 and Android SDK 35, then run `assembleDebug`.


## نسخه 0.8.2
- مهاجرت موتور ترجمه زنده به Gemini 4 Live Translate برای خروجی گفتاربه‌گفتار فارسی.
- فعال‌سازی رونوشت ورودی و خروجی؛ متن ورودی و ترجمه فارسی جداگانه برای زیرنویس ارسال می‌شوند.
- انتخاب صدای دوبله مرد (Puck) یا زن (Kore) در تنظیمات آنلاین.
- کنترل مستقل بلندی صدای اصلی شبکه و صدای دوبله فارسی آنلاین.
- اعمال بلندی صدا روی AudioTrack خروجی Gemini و پاک‌کردن بافر هنگام interruption.

## Version 0.8.3
- Fixed a connection lifecycle bug: informational WebSocket status callbacks no longer toggle the Gemini switch or cancel the active setup coroutine before `setupComplete`.
- The main player now mutes original program audio only after Gemini reports a fully established Live session; original audio remains available while setup is pending or fails.
- Increased the Live session setup deadline to 60 seconds for slow mobile/VPN routes while retaining immediate reporting of explicit server errors.
- Added an explicit Persian speech-translation instruction to the Gemini 4 Live Translate session setup.
