# نسخه 0.8.66 — رفع خطای Manifest Merger

- اضافه شدن فضای نام `tools` به AndroidManifest.xml.
- اضافه شدن `tools:replace="android:allowBackup,android:label"` به تگ application تا مقادیر برنامه با مقادیر کتابخانه TAndroidLame تداخل نداشته باشند.
- حفظ مقدار `android:allowBackup="false"` و برچسب فارسی «صفا تی‌وی».
- افزایش نسخه به 0.8.66 و versionCode به 86.

این تغییر مستقیماً خطای `:app:processDebugMainManifest` گزارش‌شده در GitHub Actions را هدف می‌گیرد. APK در این محیط کامپایل نشده است؛ نتیجه نهایی باید با اجرای workflow تأیید شود.
