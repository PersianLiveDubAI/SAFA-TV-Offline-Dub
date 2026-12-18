# صفا تی‌وی — نسخه 0.8.47

این مخزن شامل سورس پروژه Android IPTV صفا تی‌وی است.

## اصلاحات این بسته
- اتصال دوبله آنلاین Gemini Live از طریق Cloudflare Worker در صورت تنظیم `GEMINI_PROXY_URL` و `GEMINI_PROXY_TOKEN` هنگام ساخت APK.
- ارسال کلید Gemini از برنامه به Worker با هدر TLS و اعتبارسنجی توکن Worker؛ در حالت بدون تنظیم Worker، اتصال مستقیم برای توسعه باقی می‌ماند.
- مرتب‌سازی ساختار پوشه `cloudflare-worker`؛ فایل Worker در مسیر استاندارد `cloudflare-worker/src/index.js` قرار دارد.
- اصلاح GitHub Actions برای خواندن دو Repository Secret با نام‌های دقیق `GEMINI_PROXY_URL` و `GEMINI_PROXY_TOKEN`.
- نسخه Android روی `0.8.47` تنظیم شده است.

## راه‌اندازی Cloudflare
1. در پوشه `cloudflare-worker` دستور `npm install` و سپس `npx wrangler login` را اجرا کنید.
2. مقدار توکن دلخواه و طولانی را با `npx wrangler secret put SAFA_PROXY_TOKEN` در Worker ثبت کنید.
3. با `npx wrangler deploy` منتشر کنید.
4. آدرس Worker را با مسیر `/gemini-live` برای `GEMINI_PROXY_URL` استفاده کنید.
5. همان مقدار توکن را برای `GEMINI_PROXY_TOKEN` در زمان ساخت APK وارد کنید.

## ساخت با GitHub Actions
در تنظیمات مخزن، مسیر **Settings → Secrets and variables → Actions** این دو Repository Secret را اضافه کنید:
- `GEMINI_PROXY_URL`: آدرس Worker به‌همراه `/gemini-live`
- `GEMINI_PROXY_TOKEN`: همان مقدار ثبت‌شده در `SAFA_PROXY_TOKEN`

سپس از **Actions → SAFA TV Android Build → Run workflow** ساخت APK را اجرا کنید.

## نکات امنیتی و اعتبارسنجی
- کلید Gemini همچنان باید در تنظیمات خود برنامه وارد شود؛ Worker فقط مسیر WebSocket را واسطه‌گری می‌کند.
- توکن Proxy داخل APK ساخته‌شده قرار می‌گیرد و قابل استخراج است؛ APK را عمومی منتشر نکنید و در صورت افشا توکن را عوض کنید.
- Worker سهمیه، مجوز یا دسترسی مدل Gemini را ایجاد نمی‌کند. دسترسی مدل و محدودیت‌های حساب Google همچنان اعمال می‌شود.
- این بسته سورس است؛ در محیط فعلی ساخت کامل Android با SDK/Gradle و آزمایش روی دستگاه واقعی انجام نشده است. اتصال موفق Gemini و کیفیت نهایی دوبله هنوز نیازمند تست عملی است.
