# اصلاح اتصال Gemini Live - نسخه 5.8.9

- مدل برنامه از `models/gemini-4-live` به مدل ترجمه زنده `models/gemini-4-live-translate` تغییر کرد.
- تنظیم صریح `translationConfig.targetLanguageCode = fa` و `echoTargetLanguage = false` به پیام setup اضافه شد تا مقصد ترجمه فارسی به‌صورت پروتکلی تعیین شود.
- اولویت کلید API ارسالی برنامه به Worker بالاتر از Secret اختیاری `GEMINI_API_KEY` قرار گرفت؛ اگر هدر برنامه موجود نباشد، Worker از Secret استفاده می‌کند.
- نسخه گزارش سلامت Worker به `5.8.9` افزایش یافت.

## نکته استقرار و آزمون
این بسته سورس اصلاح‌شده است، نه APK تأییدشده. پس از Deploy کردن پوشه `cloudflare-worker`، مسیر `/health` باید نسخه `5.8.9` و حالت `provided-by-app` را (اگر Secret اختیاری GEMINI_API_KEY را حذف کرده باشید) نشان دهد. `SAFA_PROXY_TOKEN` را نگه دارید. برای ساخت APK باید پروژه Android با مقادیر درست `GEMINI_PROXY_URL` و `GEMINI_PROXY_TOKEN` ساخته شود. اتصال واقعی به Gemini و دسترسی مدل/سهمیه حساب هنوز باید با کلید کاربر آزمایش شود.
