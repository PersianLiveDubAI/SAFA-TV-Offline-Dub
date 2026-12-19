# SAFA TV — Gemini Live relay (Cloudflare Worker)

این Worker درخواست WebSocket دوبله زنده را به Gemini Live منتقل می‌کند.

## ۱) انتشار Worker

در پوشه `cloudflare-worker` اجرا کنید:

```bash
npm install
npx wrangler login
npx wrangler secret put SAFA_PROXY_TOKEN
npx wrangler deploy
```

برای `SAFA_PROXY_TOKEN` یک رشته تصادفی طولانی بسازید و همان مقدار را در GitHub Actions secret با همین نام ذخیره کنید. نیازی به تعریف `GEMINI_API_KEY` در Cloudflare نیست؛ برنامه کلید شخصی Gemini را هنگام اتصال با HTTPS به Worker می‌فرستد. اگر ترجیح می‌دهید کلید روی Worker باشد، می‌توانید `npx wrangler secret put GEMINI_API_KEY` را نیز اجرا کنید.

پس از انتشار، این نشانی را در مرورگر باز کنید:

`https://<worker-name>.<your-subdomain>.workers.dev/health`

باید JSON با مقدار `status: online` برگردد. مسیر WebSocket دقیقاً این است:

`https://<worker-name>.<your-subdomain>.workers.dev/gemini-live`

## ۲) تنظیم GitHub برای ساخت APK

در مخزن GitHub به **Settings → Secrets and variables → Actions** بروید و موارد زیر را ثبت کنید:

- Repository variable: `GEMINI_PROXY_URL` = نشانی کامل Worker با `/gemini-live`
- Repository secret: `SAFA_PROXY_TOKEN` = دقیقاً همان توکنی که در Cloudflare ثبت کردید

سپس از **Actions → SAFA TV Android Build → Run workflow** ساخت APK را اجرا کنید.

## ۳) استفاده در برنامه

در تنظیمات صفا تی‌وی کلید API شخصی Gemini را وارد و «آزمایش اتصال Gemini» را اجرا کنید. دوبله آنلاین به اینترنت و دسترسی معتبر Gemini Live نیاز دارد. حالت آفلاین برنامه جداگانه باقی می‌ماند و پس از دانلود مدل‌های آفلاین، بدون اینترنت قابل استفاده است.

## عیب‌یابی

- `404`: آدرس Worker را با مسیر `/gemini-live` در متغیر GitHub ثبت کنید؛ `/health` فقط برای بررسی است.
- `401`: مقدار `SAFA_PROXY_TOKEN` در Cloudflare و GitHub یکسان نیست یا کلید Gemini وارد نشده است.
- `502`: پاسخ Gemini را بررسی کنید؛ معمولاً کلید، دسترسی مدل، سهمیه یا محدودیت شبکه مطرح است.
- `503`: secret با نام دقیق `SAFA_PROXY_TOKEN` در Cloudflare ثبت نشده است.

توکن Proxy داخل APK خصوصی قرار می‌گیرد و قابل استخراج است؛ APK را عمومی منتشر نکنید و در صورت افشا، توکن را عوض کنید. این Worker محدودیت حساب، سهمیه یا دسترسی Gemini را دور نمی‌زند.
