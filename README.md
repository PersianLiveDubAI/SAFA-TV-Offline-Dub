# SAFA-TV Offline Dub 0.7.2

## Changes in 0.7.2
- Corrected Gemini Live raw-WebSocket authentication to use the documented `?key=` query parameter for the Gemini Developer API.
- Added URL-safe API-key encoding using OkHttp HttpUrl.
- Captures the HTTP handshake response body and surfaces useful 401/403/404 diagnostics instead of only `Expected HTTP 101`.
- Keeps connection failures as recoverable status errors; a failed handshake does not start live dubbing.

# SAFA-TV Offline Dub 0.6.4

## Changes in 0.6.4
- Moved search, offline status, Gemini connection light/toggle, and Tools shortcut into a full-width toolbar above the channel list/player so they remain visible and do not consume channel-list space.
- Removed the narrow sidebar's duplicate status/search controls.
- Routed Gemini WebSocket status and transcript callbacks to Android's main thread before updating Compose state, reducing lifecycle/thread-related crashes when connection starts or fails.
- Moved the Gemini API key from the WebSocket URL query string into the `x-goog-api-key` request header.
- Added immediate handling of Live API setup/auth/model error payloads instead of waiting for the connection timeout.
- Selected `models/gemini-3.1-flash-live-preview` for realtime audio in this build because recent reports indicate intermittent realtime-audio stalls with `gemini-3.8-live`; this does not remove the need to verify API access for the user's key.
- Preserved the existing offline Whisper/ML Kit/Piper-Gyro pipeline without changing its recognition/translation logic.
- Bumped Android version to 0.6.4.

**Verification note:** ZIP integrity can be checked locally, but this environment does not have Gradle/Android SDK configured. No APK build, emulator run, or physical-device crash test has been performed. A Logcat stack trace is still required to prove the exact cause of the user's force-close.

## Changes in 0.6.3
- Fixed the Gemini Live audio frame schema: outgoing PCM is now sent as `realtimeInput.audio` with `mimeType` and `data`, matching the Live API BidiGenerateContent protocol. The previous `realtimeInput.mediaChunks` envelope was not the documented audio input shape and could prevent live dubbing from starting after a successful WebSocket handshake.
- Kept the existing ExoPlayer decoded-PCM source, Persian output transcription captions, encrypted API-key storage, and independent offline Whisper + ML Kit + Piper/Gyro pipeline.
- Bumped Android version to 0.6.3.

**Validation:** ZIP integrity and source-level protocol checks were performed. This environment has no Gradle executable or project Gradle wrapper, so no APK build or physical-device test was performed. A successful connection still depends on device DNS/network access, API-key permissions, quota, and model availability.

# SAFA-TV Offline Dub 0.6.1

## Changes in 0.6.1
- Moved Gemini Live status indicator and enable/disable switch from the player overlay to the main screen header beside the offline dubbing indicator.
- Added live Persian output-transcription subtitles to the player overlay when Gemini Live is enabled.
- Enabled Gemini Live input/output audio transcription fields in the session setup.
- Improved DNS-resolution error reporting. An `Unable to resolve host` error is reported as a device/network DNS issue, not as an invalid API key.
- Slightly increased offline Piper/Gyro speech speed from 1.04x to 1.06x. Other offline recognition and translation flow was not changed.

## Important
- The screenshot's `Unable to resolve host generativelanguage.googleapis.com` indicates DNS/network resolution failure on the device. It does not prove that the API key is invalid.
- Whisper and Persian Piper/Gyro models must be downloaded from Tools before offline dubbing can run.
- Gemini Live requires internet and a valid API key. Live API operation and subtitle rendering still require testing on the target Android device.
- This package is source code, not a prebuilt APK. Build and device testing have not been performed in this environment.
- Directly embedding a personal API key in a mobile app is less secure than using a backend-issued ephemeral token. Do not share the key or APK containing it.

# SAFA TV Offline Dub — 0.6.2

Android IPTV player with Gemini Live online speech-to-speech Persian dubbing and a local Whisper + ML Kit + Piper/Gyro offline dubbing path.

## Changes in 0.6.2

- Fixed the Media3 PCM tap pass-through contract: the input buffer is now consumed and a duplicate is forwarded, preventing the audio processor from stalling playback.
- Hardened Live API transcript parsing to accept input/output transcription messages at either the top-level message or within `serverContent`; translated output transcript is preferred for the Persian caption.
- Kept the Whisper, ML Kit and Piper/Gyro offline engine implementation and model assets workflow unchanged.
- Bumped Android version to 0.6.2.

**Validation:** ZIP structure and source-level edits were checked. No Gradle executable/wrapper is included in this project, so this source has not been compiled or tested on a device. DNS failures such as `Unable to resolve host` are device/network resolver failures and cannot be fixed by changing the API key or source code alone.

## Changes in 0.6.0

- Replaced the previous Gemini text-only translation toggle with a Gemini Live WebSocket speech-to-speech session using `models/gemini-3.8-live`.
- Added a Media3 PCM tap in the decoded ExoPlayer audio path. The live engine receives 16 kHz mono PCM from the selected M3U stream and plays returned 24 kHz Persian audio; the TV stream is ducked while Live mode is enabled.
- Reworked offline dubbing to consume the same internal player-audio tap instead of the microphone. Whisper recognition continues receiving audio while a background worker translates with already-downloaded ML Kit models and speaks with local Piper/Gyro.
- Kept a bounded phrase queue, adaptive VAD threshold, 240 ms pre-roll, approximately 480 ms end-of-speech silence, and 6-second maximum recognition segments to control latency and memory use.
- Added OkHttp WebSocket transport for Gemini Live and a connection test that verifies the Live session handshake, not merely a text-generation request.
- Removed the microphone permission because the dubbing source is now the player's decoded PCM audio.

**Important limitations:** A successful Live handshake proves API access, not uninterrupted dubbing quality. Gemini Live requires a working internet connection and can still be delayed by network jitter, API quotas, model response time, and device audio scheduling. Offline mode depends on Whisper/Piper assets and pre-downloaded ML Kit language models; if processing falls behind, the bounded queues may drop audio segments rather than accumulate unbounded delay. Digital player audio is already isolated from room echo, so microphone AEC/AGC/NoiseSuppressor effects are not used in this internal-audio path. The app source has not been built with Gradle or tested on a physical device in this environment.

## Changes in 0.5.0

- Added a Gemini connection indicator and enable/disable switch over the main player. The indicator distinguishes not configured, pending/test-needed, successful, and failed connection states.
- Added an explicit API connection test that sends a short translation request and displays the actual HTTP/API error returned by Gemini.
- API-key saving now uses a synchronous preference commit and verifies that the encrypted key can immediately be decrypted. If Android restored encrypted preferences without the matching Keystore key, the stale encrypted entry is cleared instead of silently appearing saved.
- The Gemini key remains encrypted with Android Keystore AES/GCM. In this historical 0.5.0 release, Gemini was a text-translation service; version 0.6.0 adds a separate Gemini Live speech-to-speech engine.

**Historical 0.5.0 limitation:** Gemini translated completed text segments; the app captured the microphone and paused capture during processing. Direct ExoPlayer audio capture and continuous streaming were not implemented in that release. Version 0.6.0 adds the separate Gemini Live WebSocket path and a decoded-player PCM tap.

## Changes in 0.4.6

- Hardened TAR.BZ2 extraction: validates BZip2 signature, available storage, safe paths, supported entry types, entry sizes, exact per-entry byte counts, and non-empty extracted output.
- Extraction reports the current file and bytes written instead of leaving the user with a completed-download percentage while a large model is still unpacking.
- M3U URL loading now follows redirects, uses longer connection/read timeouts, retries transient failures, parses incrementally instead of loading every line into memory, and resolves relative stream URLs.
- Updated the visual theme to crystal violet/purple with metallic gold typography and highlights.
- Adjusted player buffering to reduce excessive initial wait while retaining a larger buffer for unstable connections.
- Translation during an offline session now refuses to silently attempt a model download; both source and Persian translation models must already be installed.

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

The first download of speech, voice, and translation models requires an internet connection. After download, speech recognition, Persian speech generation, and translation work offline. In version 0.6.0, dubbing input is tapped from decoded ExoPlayer PCM audio rather than the device microphone.

## Build

Open the project in Android Studio with JDK 17 and Android SDK 35. The sherpa-onnx Android artifact is resolved from JitPack. The project archive does not include a Gradle wrapper.

```bash
gradle assembleDebug
```

## Important testing note

This source update has not been built with Android Gradle Plugin or tested on a physical Android phone in this environment. Validate dependency resolution, model downloads, player PCM tapping, translation, WebSocket streaming, and audio playback on the target device before distributing an APK. Whisper Tiny and neural Persian TTS can be CPU-intensive on entry-level phones.

The activation key is embedded in the app for local gating only; it is not a secure licensing system and can be extracted from a modified APK.


## نسخه 0.4.6
- استخراج آرشیو با کنترل اندازه هر ورودی، مسیر امن، فضای خالی و گزارش پیشرفت فایل‌به‌فایل؛
- دریافت M3U با تلاش مجدد، مهلت بیشتر و پردازش جریانی؛
- تم بنفش کریستالی با نوشته‌ها و جزئیات طلایی؛
- جلوگیری از تلاش برای دانلود مدل ترجمه هنگام اجرای حالت آفلاین؛
- شفاف‌سازی اینکه ورودی دوبله فعلی میکروفون است و صدای داخلی پخش‌کننده هنوز متصل نشده است.

## نسخه 0.4.4
- اصلاح مدیریت دانلودهای نیمه‌تمام و پاسخ Range نامعتبر؛
- تفکیک درصد دریافت از استخراج، اعتبارسنجی و نصب نهایی مدل‌ها؛
- کاهش حداقل اندازه tokens صدای Gyro برای پذیرش فایل واژگان معتبر؛
- اعتبارسنجی آرشیو BZip2 و مدل‌ها پیش از اعلام نصب موفق؛
- افزایش خوانایی فونت‌ها، باریک‌ترشدن جستجو و پالت نارنجی-طلایی با سطوح گرادیانی؛
- حفظ بافر و زمان انتظار بیشتر برای پخش روی اینترنت کند.
## نسخه 0.4.7 – بهبود دریافت و تشخیص گفتار

- تشخیص مکث گفتار سریع‌تر شده و پس از حدود 480 میلی‌ثانیه سکوت، جمله برای پردازش ارسال می‌شود.
- بافر کوتاه پیش از شروع گفتار نگه داشته می‌شود تا ابتدای کلمات بریده نشود.
- آستانه تشخیص گفتار با نویز محیط سازگار می‌شود و صدای ورودی پیش از Whisper به‌آرامی فیلتر و نرمال‌سازی می‌شود.
- در دستگاه‌هایی که پشتیبانی می‌کنند، حذف نویز، کنترل خودکار بهره و حذف اکو فعال می‌شوند.
- حداکثر قطعه گفتار به 7 ثانیه محدود شده تا انتظار برای شروع ترجمه کمتر شود.

توجه: کیفیت نهایی همچنان به مدل Whisper tiny، مدل صدای فارسی Gyro و توان پردازشی گوشی وابسته است. این تغییرات کیفیت ورودی و زمان‌بندی را بهتر می‌کنند، اما صدای Piper/Gyro را به صدای کلون‌شده یا دوبله احساسیِ سرویس‌های ابری تبدیل نمی‌کنند.


## v0.4.8
- Added optional Gemini translation using each user's own API key; no API key is embedded in the source or APK.
- Added encrypted local API-key storage backed by Android Keystore, with save and delete controls.
- Kept offline ML Kit translation available when Gemini is not configured or selected. Gemini translation requires internet access.
- Automatically ducks the TV stream to 18% of the selected volume while Persian dubbing audio is playing, then restores the selected volume.


## نسخه 0.4.9 – ترجمه خودکار Gemini و تقویت مسیر آفلاین
- پس از ذخیره کلید شخصی، Gemini به‌صورت پیش‌فرض برای ترجمه هر قطعه گفتار انتخاب می‌شود؛ کاربر همچنان می‌تواند آن را خاموش کند.
- مدل ترجمه به `gemini-3.8-flash` به‌روزرسانی شد؛ مدل قبلی 2.5 Flash در تاریخ 20 اکتبر 2026 بازنشسته شده است.
- اگر درخواست Gemini به‌علت قطع اینترنت، خطای API یا timeout شکست بخورد، برنامه ترجمه آفلاین ML Kit را امتحان می‌کند؛ مدل‌های زبان باید از قبل دانلود شده باشند.
- تشخیص VAD از بلوک‌های 64 میلی‌ثانیه‌ای استفاده می‌کند، سکوت پایانی هدف 480 میلی‌ثانیه دارد، پیش‌نگهداری صدا 240 میلی‌ثانیه است و طول قطعه به 6 ثانیه محدود شده است.
- آماده‌سازی ورودی Whisper با فیلتر بالاگذر، نرمال‌سازی محدود بر اساس RMS و محدودکننده نرم تقویت شد تا نویز و کلیپ‌شدن کمتر شود.
- سرعت Piper/Gyro به 1.04 و silenceScale به 0.05 تنظیم شد؛ سکوت انتهایی طولانی خروجی هم با حفظ 100 میلی‌ثانیه دنباله طبیعی صدا کوتاه می‌شود و بافر پخش TTS کوچک‌تر شد.

**محدودیت مهم:** Gemini در این نسخه متن تشخیص‌داده‌شده را ترجمه می‌کند؛ تشخیص گفتار همچنان Whisper محلی و تولید صدای فارسی همچنان Piper/Gyro محلی است. این نسخه هنوز Gemini Live یا تبدیل مستقیم صدای شبکه به صدای فارسی را پیاده‌سازی نمی‌کند. ضبط میکروفون در زمان تشخیص/ترجمه/پخش دوبله متوقف می‌شود، بنابراین گفتار هم‌زمان ممکن است از دست برود. صدای داخلی ExoPlayer نیز هنوز به موتور دوبله وصل نشده است.


## نسخه 0.5.0\n- نمایش وضعیت اتصال Gemini و کلید روشن/خاموش در صفحه اصلی پخش؛\n- افزودن آزمایش واقعی API و نمایش خطای برگشتی؛\n- ذخیره هم‌زمان کلید رمزگذاری‌شده و بررسی بازیابی آن؛ پاک‌سازی داده رمزگذاری ناسازگار با Android Keystore؛\n- Gemini فقط ترجمه متن را انجام می‌دهد؛ تشخیص Whisper و صداسازی Piper/Gyro محلی‌اند و دوبله پیوسته بدون مکث هنوز پیاده‌سازی نشده است.\n
## نسخه 0.6.0 – دوبله زنده آنلاین و مسیر آفلاین از صدای شبکه
- افزودن PCM Tap به مسیر صوتی رمزگشایی‌شده ExoPlayer؛
- اتصال WebSocket به Gemini Live با مدل `gemini-3.8-live`؛
- ارسال صوت 16kHz mono و پخش خروجی 24kHz؛
- دریافت پیوسته صدای شبکه برای Whisper آفلاین، با پردازش تشخیص/ترجمه/صداسازی در worker جداگانه؛
- حذف وابستگی مسیر دوبله به میکروفون؛
- صف محدود برای کنترل تأخیر و جلوگیری از مصرف نامحدود حافظه.

توجه: به‌علت وابستگی دوبله آنلاین به اینترنت و زمان پاسخ مدل، بدون قطعی بودن آن قابل تضمین نیست. سورس این نسخه در این محیط با Gradle کامپایل و روی گوشی تست نشده است.


## Version 0.6.5
- Updated the Gemini Developer API Live model selection to the currently documented `gemini-3.8-live`.
- Made Live setup timeout close the pending WebSocket and report a controlled connection failure.
- Guarded asynchronous PCM playback queue/write failures so native audio errors are surfaced as status instead of escaping callback threads.
- Reflowed the home-screen offline/Gemini controls and channel search into two rows above the channel list.
- Offline Whisper, ML Kit translation, and Piper/Gyro processing logic intentionally left unchanged.
- Build and device runtime validation are still required; no APK is included.


## نسخه 0.6.6
- اصلاح احراز هویت Gemini Live: کلید Gemini Developer API طبق مستندات رسمی در پارامتر `key` آدرس WebSocket ارسال می‌شود؛ هدر `x-goog-api-key` برای این اتصال استفاده نمی‌شود.
- اصلاح ساختار پیام `setup`: مدل، `responseModalities`، `speechConfig` و تنظیمات رونویسی در سطح صحیح پیام Live API قرار گرفتند.
- کنترل نتیجه ارسال قطعات صوتی و گزارش خطای ارسال به‌جای نادیده‌گرفتن آن.
- نوار وضعیت Gemini/آفلاین و جستجو همچنان بالای فهرست شبکه‌ها قرار دارد.
- موتور آفلاین Whisper + ML Kit Translate + Piper/Gyro حفظ شده است؛ مدل‌های Whisper، صدای Gyro و مدل‌های ترجمه باید یک‌بار دانلود شوند تا بعداً بدون اینترنت کار کنند.


## نسخه ۰.۶.۷
- اصلاح ساختار پیام آغاز نشست Gemini Live: تنظیمات صدا و response modalities اکنون در generationConfig قرار دارند؛ در نسخه قبلی این فیلدها در سطح اشتباه JSON قرار گرفته بودند و می‌توانستند باعث رد شدن نشست شوند.
- حفظ ذخیره‌سازی رمزگذاری‌شده کلید API با Android Keystore و SharedPreferences و بررسی بازیابی پس از ذخیره.
- نوار وضعیت دوبله آفلاین، وضعیت Gemini و جستجوی شبکه در بالای فهرست شبکه‌ها باقی مانده است.
- تنظیم تشخیص گفتار آفلاین شامل پیش‌نگر صوتی برای ابتدای کلمات، آستانه تطبیقی و سکوت پایان جمله ۴۸۰ میلی‌ثانیه حفظ شده است.


## نسخه 0.6.8
- انتقال تبدیل PCM، Base64 و ساخت پیام‌های Gemini به صف جداگانه تا مسیر صدای ExoPlayer درگیر پردازش شبکه نشود.
- بزرگ‌تر شدن ستون فهرست شبکه‌ها و واضح‌تر شدن چراغ‌های وضعیت آفلاین و Gemini/AI Key در نوار بالای صفحه.
- حفظ موتورهای Whisper، ترجمه محلی ML Kit، صدای فارسی Piper/Gyro و تنظیمات کاهش تأخیر نسخه قبل.


## نسخه 0.6.9 (اصلاحات رابط و خطای اتصال)
- افزایش سهم عرض فهرست شبکه‌ها از ۳۰٪ به ۴۰٪ در صفحه اصلی.
- تفکیک خطای DNS از خطای کلید Gemini و اعلام اینکه کلید ذخیره‌شده در اثر خطای DNS حذف نمی‌شود.
- افزایش versionCode به 23.
- این سورس در این محیط روی دستگاه اندرویدی اجرا نشده و APK نهایی اعتبارسنجی نشده است.


## نسخه 0.7.0 – بازچینی صفحه و ایمن‌سازی شروع Gemini
- انتقال عنوان SAFA TV، چراغ‌های «آنلاین» و «آفلاین» و کلید اتصال Gemini به بالای ستون فهرست شبکه‌ها.
- انتقال جستجوی باریک به بالای فهرست شبکه‌ها؛ هیچ نوار جستجو یا کنترل اتصالی بالای پنجره پخش باقی نمانده است.
- تغییر نسبت ستون‌ها به ۲۸٪ برای شبکه‌ها و ۷۲٪ برای پنجره پخش و حذف عنوان شناور از روی تصویر.
- ذخیره کلید Gemini دیگر به‌تنهایی اتصال را آغاز نمی‌کند؛ اتصال فقط با روشن‌کردن کلید آنلاین انجام می‌شود. بازیابی کلید ذخیره‌شده نیز به‌صورت پیش‌فرض باعث اتصال خودکار نمی‌شود.
- استفاده از هدر `x-goog-api-key` برای WebSocket و انتخاب `gemini-3.1-flash-live-preview` برای مسیر صوت زنده؛ این انتخاب برای دور زدن گزارش‌های اخیر اختلال ورودی صوت realtime در `gemini-3.8-live` انجام شده و تضمین پایداری سرویس نیست.
- موتور آفلاین Whisper، ترجمه محلی ML Kit و صدای فارسی Piper/Gyro حفظ شده‌اند؛ برای استفاده کاملاً آفلاین، مدل‌های لازم باید قبلاً دانلود شده باشند.
- versionCode برابر 24 و versionName برابر 0.7.0.
- APK و اجرای واقعی روی دستگاه در این محیط آزمایش نشده‌اند؛ تست Build و Logcat دستگاه برای تأیید رفع crash همچنان لازم است.


## نسخه ۰.۷.۴ — اصلاح پایداری Gemini Live

- مدل نشست Live به `gemini-3.8-live` تغییر کرد.
- خطاهای callback شبکه به‌صورت امن گزارش می‌شوند تا استثنای callback باعث Crash در dispatcher شبکه نشود.
- خطای ارسال پیام Setup اولیه به‌صورت کنترل‌شده مدیریت می‌شود.
- پاسخ خطای HTTP هنگام WebSocket handshake با حذف API Key از متن گزارش نگهداری می‌شود.
- خطای بازیابی کلید رمزگذاری‌شده دیگر باعث پاک‌شدن خودکار ciphertext از SharedPreferences نمی‌شود.
- نسخه برنامه به ۰.۷.۴ (versionCode 26) افزایش یافت.

توجه: اتصال مستقیم Gemini Live از اپ موبایل برای انتشار نهایی معماری توصیه‌شده گوگل نیست؛ برای محصول نهایی بهتر است واسط سرور امن استفاده شود. ساخت APK و آزمایش روی دستگاه باید جداگانه انجام شود.


## Version 0.7.5
- Prevent connection-status callbacks from changing the Compose effect key while the WebSocket setup coroutine is waiting for `setupComplete`.
- Keep the app in a connecting state until Gemini confirms setup; failed DNS/HTTP connections leave the offline player available.
- Add bounded WebSocket write timeout and clearer timeout/403 diagnostics; preserve the encrypted API key on connection failure.
- Offline Whisper, on-device ML Kit translation models, and Persian Gyro/Piper TTS remain separate from Gemini Live.


## Version 0.7.7
- مدیریت خطاهای timeout و WebSocket به شکلی که شکست اتصال Gemini باعث بسته‌شدن صفحه یا لغو ناخواسته نشست نشود.
- جلوگیری از لغو چرخه اتصال توسط callback خطا پیش از رسیدن نتیجه به coroutine اصلی.
- محدودکردن صف ورودی/خروجی صوتی و صف WebSocket برای جلوگیری از رشد حافظه در شبکه کند.
- تشخیص و خلاصه‌سازی پاسخ HTML خطای 403 به‌جای نمایش کد HTML خام.
- افزودن انتخاب صدای مرد (Puck) و زن (Kore)، تنظیم زبان خروجی روی fa-IR و کنترل بلندی صدای دوبله آنلاین.
- افزودن کلیدهای شبکه قبلی/بعدی روی پنجره پخش.
