# SAFA-TV Offline Dub 0.8.16

Android IPTV player with separate online and offline Persian dubbing paths.

## Online dubbing — 0.8.11

The online path is a staged pipeline using each user's own Gemini Developer API key:

1. ExoPlayer decoded audio is tapped as mono PCM16 at 16 kHz.
2. Short speech segments are sent to `gemini-3.5-transcribe` for speech-to-text.
3. The recognized text is translated to natural Persian by `gemini-3.5-flash-lite`.
4. Persian text is synthesized by `gemini-3.8-flash-tts` through the Gemini Developer API Interactions endpoint.
5. The returned WAV audio is played through Android `AudioTrack`, and source/Persian text is sent to the existing captions UI.

The app validates the key before enabling the online path. The key is sent in the `x-goog-api-key` HTTP header, not in a URL. TTS requests set `store:false`. Audio callbacks only enqueue data; API requests and audio playback run on background threads. Input, processing, and playback queues are bounded to limit memory growth and stale audio backlog.

## Offline dubbing

The existing Whisper + ML Kit + Piper/Gyro offline path is retained. `app/src/main/java/com/safatv/offlinedub/OfflineLanguageTools.kt` is byte-for-byte identical to the corresponding file in the uploaded source archive. No offline engine, model, or processing logic was edited in this package.

## Important validation notes

- This ZIP contains Android source code, not an installable APK.
- The uploaded ZIP's README called itself 0.8.10, but its Gradle `versionName` was 0.8.9. This package sets `versionName` to 0.8.11 and `versionCode` to 39.
- The staged online flow follows the current Gemini Developer API request formats, but it has **not** been built with Android Gradle Plugin/SDK in this environment, tested with a real user API key, or tested on a physical Android device. Access to each model, billing/quota, and service availability still depend on the user's Google AI Studio project/key.
- Three sequential cloud stages add latency. This is a real translation/dubbing pipeline, not a sub-second simultaneous interpreter; network and model response time determine the delay.
- If an API key can list models but lacks access to a specific transcription, translation, or TTS model, that stage will show an HTTP error. A successful key check alone does not prove all three models are enabled.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35, then run `assembleDebug`. The GitHub Actions workflow in `.github/workflows/build-apk.yml` can also build a debug APK.


## نسخه 0.8.14 — اصلاحات مسیر صوت و دوبله

- مسیر PCM پخش‌کننده اکنون فقط بلوک صوت را کپی و به صف محدود پس‌زمینه می‌فرستد؛ downmix و resample خارج از مسیر حساس ExoPlayer انجام می‌شود.
- دوبله آنلاین از یک درخواست چندوجهی Gemini Flash-Lite برای تشخیص متن اصلی و ترجمه فارسی استفاده می‌کند و سپس مدل Gemini Flash-Lite TTS صدا را تولید می‌کند.
- زمان سکوت انتهایی برای تشخیص جمله آنلاین کاهش یافته و اندازه قطعه برای کاهش درخواست‌های پیاپی تنظیم شده است.
- مدل آفلاین Whisper از Tiny به Base چندزبانه ارتقا یافته است. برای نصب نسخه جدید باید مدل Base دانلود شود؛ فایل‌های مدل Base نصب‌شده حدود 160 مگابایت‌اند و حافظه و پردازنده بیشتری مصرف می‌کنند.
- سرعت صدای Piper/Gyro به 1.12 افزایش یافته است.
- موتور ترجمه آفلاین همچنان Google ML Kit است؛ مدل ترجمه آن در این نسخه جایگزین نشده است.
- این بسته سورس است. ساخت APK و آزمایش روی دستگاه Android در این محیط انجام نشده است.


## نسخه 0.8.16

- کاهش صف‌های معوق دوبله آنلاین و حذف یک کپی اضافی از PCM.
- اصلاح شکل درخواست TTS تک‌گوینده Gemini.
- کاهش هزینه کپی PCM در مسیر پخش اصلی ExoPlayer.
- افزایش زمینه گفتار Whisper آفلاین، تنظیم صف ورودی و روان‌ترشدن سرعت صدای فارسی Piper/Gyro.
- برای جزئیات و محدودیت‌های آزمون، فایل `CHANGES-0.8.16-FA.md` را ببینید.
