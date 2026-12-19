# SAFA TV — Gemini Live relay (Cloudflare Worker)

This Worker forwards a WebSocket session to Google's Gemini Live API. It does **not** bypass Google account/API eligibility, quotas, billing, or country/network restrictions.

## Deploy

Requirements: Node.js 20+ and a Cloudflare account with Workers enabled.

```bash
npm install
npx wrangler login
npx wrangler secret put SAFA_PROXY_TOKEN
npx wrangler deploy
```

Copy the Worker URL and append `/gemini-live`.

## Android build

Build the private APK with:

```bash
gradle --no-daemon assembleDebug \
  -PGEMINI_PROXY_URL=https://<worker-name>.<your-subdomain>.workers.dev/gemini-live \
  -PGEMINI_PROXY_TOKEN=<the-same-token-entered-for-Wrangler>
```

The app still needs a valid Gemini API key entered in its own settings. The key is forwarded to Google by the relay. Keep the token private; it is embedded in the APK.
