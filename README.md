# SAFA TV Offline Dub 0.8.10

Android IPTV player with Gemini Live Persian speech translation/dubbing and a separate offline Whisper + ML Kit + Piper/Gyro dubbing path.

## Version 0.8.4 changes
- Corrected the online model/endpoint mismatch. This app stores a Gemini Developer API key and connects to `generativelanguage.googleapis.com`; it now uses `models/gemini-3.5-live-translate-preview`, which is documented for the Gemini API Live WebSocket. Gemini 4 Live Translate uses the Vertex/Google Cloud endpoint and OAuth bearer authentication, so it is not interchangeable with this API-key connection.
- Moved `inputAudioTranscription`, `outputAudioTranscription`, and `translationConfig` into the `generationConfig` shape documented for the Gemini API WebSocket Live Translate example.
- Set Persian (`fa`) as the translation target and enabled separate source/translated transcript output. Target-language echo is enabled so Persian-language programs do not become silent.
- Added one clean retry for transient network/setup timeouts; authentication, permission, model, and quota errors are surfaced instead of repeatedly retrying.
- Bounded the outgoing audio-task queue to prevent network backpressure from building an ever-growing delay.
- Serialized AudioTrack interruption flushes with PCM writes to avoid races that could chop translated audio.
- Corrected the UI labels: source transcript is identified as source text; translated transcript is identified as Persian subtitle/dub text.
- Removed a misleading fixed male/female selector: the API-key Live Translate model follows the original speaker's voice characteristics rather than guaranteeing a selected gender.
- Bumped Android version to 0.8.4 (versionCode 35).

## Online audio path
ExoPlayer decoded audio -> mono PCM16/16 kHz tap -> 100 ms frames -> Gemini Live speech-to-speech translation -> Persian output transcript + PCM16/24 kHz translated audio -> AudioTrack.

The online path uses Gemini's speech-to-speech translation and its output transcription. It is not a separate local Whisper/ML Kit/Piper chain. The offline path remains independent and requires the Whisper, ML Kit language, and Persian Piper/Gyro models to be downloaded first.

## Important limitations
- Gemini Live requires internet, a valid API key, model access, and quota. A successful WebSocket handshake alone does not guarantee continuous translated audio.
- Live translation quality and latency depend on network quality, service capacity, source audio quality, and quota. The app can retry transient connection failures but cannot guarantee uninterrupted service.
- The source IPTV provider must be reachable and use a supported codec/protocol. Larger IPTV buffers reduce some stalls but increase startup delay and memory use.
- Hardware microphone noise suppression/echo cancellation does not apply to decoded digital IPTV audio; the app processes ExoPlayer's PCM stream directly.
- This archive is source code, not an installable APK. Build with JDK 17 and Android SDK 35. The project does not include a Gradle wrapper.
- APK build and physical-device testing have not been performed in this environment.

## Build
Open the project in Android Studio with JDK 17 and Android SDK 35, then run `assembleDebug`.


## نسخه 0.8.7
- اصلاح ساختار پیام setup در Gemini Live Translate: تنظیمات input/output transcription در سطح صحیح و translationConfig در generationConfig قرار گرفت.
- جداسازی دسترسی نشست Gemini از وضعیت Compose در نخ صوتی ExoPlayer با AtomicReference برای کاهش خطر خطا هنگام تعویض شبکه.
- افزایش ظرفیت صف محدود ارسال صوت برای تحمل مکث‌های کوتاه زمان‌بندی.
- پاک‌سازی آرشیو سورس برای جلوگیری از خطای استخراج ناشی از ورودی‌های نامعتبر ZIP.


## نسخه 0.8.10 — بهبود مسیر دوبله آفلاین و بازبینی منبع
- کاهش تخصیص حافظه در مسیر صوت زنده با حذف کپی اضافه PCM در callback پخش‌کننده.
- انتقال آزادسازی AudioTrack و پاک‌سازی اتصال OkHttp به نخ پس‌زمینه برای جلوگیری از مکث رابط کاربری هنگام بستن نشست.
- افزایش نسخه برنامه به 0.8.9 (versionCode 38).
- مترجم ML Kit برای هر زبان بین جمله‌ها دوباره استفاده می‌شود تا سربار ساخت مترجم در هر جمله حذف شود.
- بررسی آماده‌بودن مدل ترجمه فقط برای زبان مبدأ انجام می‌شود؛ الزام اضافی مدل فارسیِ مقصد که می‌توانست ترجمه آماده را مسدود کند حذف شد.
- صف جمله‌های دوبله آفلاین از ۱۲ به ۲ کاهش یافت و قدیمی‌ترین جمله‌های عقب‌افتاده حذف می‌شوند تا صدا ده‌ها ثانیه از تصویر عقب نماند.
- سرعت صدای فارسی از 1.06 به 1.02 تنظیم شد تا وضوح گفتار بهتر حفظ شود و همچنان کمی سریع‌تر از سرعت پایه باشد.
- نسخه اندروید به 0.8.10 (versionCode 38) افزایش یافت.
- بخش‌های آفلاین از جمله مدل Whisper و صدای Gyro حفظ شده‌اند؛ منطق مسیر آفلاین برای رفع تأخیر و خطای بررسی مدل ترجمه اصلاح شده است.

### وضعیت اعتبارسنجی
این بسته سورس بازبینی‌شده است، نه APK تأییدشده. در محیط تهیه این بسته Android SDK/Gradle برای اجرای assembleDebug و دستگاه اندرویدی برای آزمون واقعی در دسترس نبودند؛ بنابراین ساخت APK، تأخیر واقعی و کیفیت دوبله هنوز نیازمند آزمون build و گوشی است. مدل Live Translate در مستندات فعلی Google Cloud به مسیر Gemini platform/Enterprise معرفی شده است؛ پیش از انتشار عمومی، سازگاری احراز هویت کلید Developer API برای پروژه و حساب واقعی باید تأیید شود.
