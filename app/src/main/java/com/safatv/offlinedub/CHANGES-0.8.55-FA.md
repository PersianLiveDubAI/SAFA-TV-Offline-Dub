# SAFA TV 0.8.55 — رفع خطای کامپایل نسخه ۰٫۸٫۵۴

## خطا
در ساخت نسخه ۰٫۸٫۵۴ بیلد با این خطا متوقف می‌شد:

```
OfflineLanguageTools.kt:663:79 Cannot infer type for this parameter.
Cannot access 'PersistentCompositionLocalMap.contains(CompositionLocal<T>)'
```

## علت
عبارت `lastOrNull() in ".!?؟…"` روی مقدار نال‌پذیر `Char?` نوشته شده بود. در Kotlin، `in` روی `Char?` به `contains` روی `CharSequence` نگاشت نمی‌شود و کامپایلر (به‌ویژه داخل فایل Compose) به نسخهٔ داخلی `contains` در `CompositionLocalMap` اشتباه می‌برد.

## اصلاح
مقایسه به‌شکل صریح بازنویسی شد:

```kotlin
val lastChar: Char? = cleaned.trimEnd().lastOrNull()
val endsSentence = lastChar == '.' || lastChar == '!' || lastChar == '?' ||
    lastChar == '؟' || lastChar == '…' || cleaned.trimEnd().endsWith("。")
```

بدون تغییر منطقی: تشخیص پایان جمله همان است، فقط از نظر نوع‌دهی کامپایلر صریح و ایمن شد.

## سایر تغییرات
همهٔ اصلاحات نسخه ۰٫۸٫۵۴ (مدل ترجمهٔ پیوستهٔ Gemini، رفع باگ صدای فارسی، پیش‌رول ۰٫۴۵ ثانیه و بافر جمله) در این نسخه باقی است. شماره نسخه به `0.8.55` (versionCode 77) رسید تا به‌روزرسانی روی نصب قبلی انجام شود.
