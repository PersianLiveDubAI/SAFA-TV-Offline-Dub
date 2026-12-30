# اصلاح گیرکردن Gemini روی setupComplete

در `GeminiLiveDubbing.kt` فیلد `responseModalities` اشتباهاً مستقیماً داخل `setup` قرار گرفته بود.
طبق ساختار BidiGenerateContent باید داخل `generationConfig` باشد. این اصلاح انجام شد.
مدل `models/gemini-4-live` برای Gemini Developer API در فایل فعلی حفظ شده است.

این تغییر فقط سورس را اصلاح می‌کند؛ APK در این محیط ساخته یا روی دستگاه آزمایش نشده است.
پس از جایگزینی سورس، APK جدید بسازید. Worker فقط در صورت نیاز به تغییرات سمت Worker باید دوباره Deploy شود.
