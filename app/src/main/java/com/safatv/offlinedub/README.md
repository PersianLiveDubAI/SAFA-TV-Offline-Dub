# SAFA TV Offline Dub 0.8.47

Android IPTV player with online live Persian translation/dubbing and offline Persian dubbing.

## Online live dubbing

The online path uses the Gemini Live Translation WebSocket API (`gemini-4-live-translate`). When `GEMINI_PROXY_URL` and `GEMINI_PROXY_TOKEN` are supplied at build time, the Android app connects through the Cloudflare Worker relay; otherwise it uses direct Gemini WebSocket access.

- ExoPlayer audio is tapped as mono PCM16 at 16 kHz.
- Audio is sent continuously in 100 ms packets over a persistent WebSocket.
- Gemini Live Translate produces Persian translated audio as 24 kHz PCM chunks.
- The returned audio is played continuously through a dedicated Android `AudioTrack`.
- Input and output queues are bounded; old audio is discarded if the phone or network falls behind, rather than allowing a long stale backlog.
- Input and output transcripts are forwarded to the existing caption UI.

The online translation target is Persian (`fa`). The selected preset voice is Kore. A Gemini API key with access to `gemini-4-live-translate` is required. API quota, account eligibility, network quality, and Google's service response time still affect performance.

## Original channel audio

The original ExoPlayer audio is passed through unchanged by the PCM tap. While dubbing is active, the player is ducked to 42% of the selected source volume so the original remains audible beneath the Persian dub. The original-channel volume and Persian dubbing volume have separate controls.

## Offline dubbing

- Multilingual Whisper Base int8 is used for local speech recognition.
- Google ML Kit on-device translation remains the offline translation engine; its language model must be downloaded before use.
- Piper/Gyro remains the Persian offline TTS engine.
- Phrase end-silence and maximum phrase duration were reduced to lower the recognition-to-dubbing delay.

Users must download the Whisper Base model package after installing this version.

## Streaming and quality

- The player uses a bounded live-TV buffer and longer network connection/read timeouts for unstable connections.
- Per-channel quality preferences are saved by stream URL: Auto, 1080p, 720p, and 360p.
- Quality caps are applied through Media3 track selection. They can only select a rendition that the channel's HLS/DASH stream actually provides. A single-rendition 1080p stream cannot be converted into a true 720p/360p rendition by the player.

## Validation status

This ZIP contains Android source code, not an installable APK. Kotlin source syntax was checked, but this environment did not have Android SDK/Gradle available to run a full Android build. The app has not been tested on a physical phone with a real Gemini API key, real IPTV streams, or offline models. Do not treat this as a fully device-validated release until the APK is built and those tests pass.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35, then run `assembleDebug`. The GitHub Actions workflow in `.github/workflows/build-apk.yml` can also build a debug APK.


## Cloudflare Worker relay (optional)

The Worker source is in `cloudflare-worker/`. Deploy it with Wrangler and set the Worker secret `SAFA_PROXY_TOKEN`. Build the APK with Gradle properties `GEMINI_PROXY_URL` (the Worker URL, with or without `/gemini-live`) and `GEMINI_PROXY_TOKEN` (the same value as `SAFA_PROXY_TOKEN`). For GitHub Actions, configure repository secrets with those exact names. The app still requires a valid Gemini API key entered in its settings.

The proxy token is embedded in the APK at build time and can be extracted from a distributed APK. Use this only for private builds, rotate exposed tokens, and apply Cloudflare rate limits. The Worker does not grant Gemini API access or bypass Google quotas/eligibility.


## SAFA TV 0.8.63
- مدیریت ۱۰ کلید Gemini با ذخیره‌سازی رمزگذاری‌شده و حذف تکی.
- پخش تطبیقی با بافر بزرگ‌تر برای شبکه ناپایدار و انتخاب کیفیت تا 1080p (وابسته به منبع).
- ضبط ویدئو MP4 و صدای پخش/دوبله MP3 جداگانه، با محدودیت‌های مجوز Android.
- دوره آزمایشی محلی ۵ روزه و فعال‌سازی RSA دستگاه‌محور؛ استقرار سرور برای ضدتقلب کامل هنوز لازم است.
