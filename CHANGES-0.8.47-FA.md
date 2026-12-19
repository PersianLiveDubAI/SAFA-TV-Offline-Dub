# تغییرات نسخه 0.8.47

- اتصال برنامه Android به Cloudflare Worker از طریق `GEMINI_PROXY_URL` و `GEMINI_PROXY_TOKEN` اضافه شد.
- در حالت Proxy، کلید Gemini با هدر `X-Goog-Api-Key` و توکن Worker با هدر `X-Safa-Proxy-Token` ارسال می‌شوند؛ کلید در query string آدرس Worker قرار نمی‌گیرد.
- حالت اتصال مستقیم Gemini در صورت خالی بودن آدرس Worker برای توسعه حفظ شده است.
- ساختار پوشه Worker به مسیرهای استاندارد `cloudflare-worker/src/index.js`، `cloudflare-worker/wrangler.toml` و `cloudflare-worker/package.json` مرتب شد.
- GitHub Actions برای دریافت Repository Secretهای `GEMINI_PROXY_URL` و `GEMINI_PROXY_TOKEN` در زمان Build تنظیم شد.
- نسخه برنامه در Gradle برابر `0.8.47` و `versionCode` برابر `69` است.

## محدودیت اعتبارسنجی

این تغییرات در سورس اعمال شده‌اند، اما در این محیط Android SDK/Gradle قابل اجرا نبود؛ بنابراین APK نهایی ساخته و روی دستگاه واقعی آزمایش نشده است. دسترسی حساب Google به مدل `gemini-4-live-translate`، سهمیه API، استقرار Worker و کیفیت دوبله باید جداگانه تست شوند. توکن Proxy داخل APK قابل استخراج است؛ از این روش فقط برای APK خصوصی استفاده کنید.

## اصلاح اتصال Gemini و حفظ دوبله آفلاین
- اصلاح Cloudflare Worker تا کلید Gemini ارسالی برنامه را دریافت کند؛ قبلاً Worker به اشتباه وجود secret جداگانه `GEMINI_API_KEY` را اجباری می‌کرد و کلید ارسالی Android را نادیده می‌گرفت.
- پاسخ `/` و `/health` برای بررسی Worker و راهنمای مسیر دقیق `/gemini-live` اضافه شد تا اشتباه مسیر به 404 مبهم تبدیل نشود.
- خطاهای نبود توکن و کلید Gemini با پیام تشخیصی روشن‌تر برگردانده می‌شوند.
- حالت آفلاین مبتنی بر Whisper Base، ترجمه ML Kit و صدای فارسی Piper/Gyro حفظ شده است؛ بعد از دانلود مدل و صدا، بدون اینترنت قابل استفاده است.
- ساخت APK و اتصال واقعی به حساب Cloudflare/Gemini باید پس از ثبت تنظیمات محرمانه توسط مالک حساب اجرا و روی دستگاه آزمایش شود.
