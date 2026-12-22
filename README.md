# SAFA TV — Gemini Live relay (Cloudflare Worker)

This Worker forwards a WebSocket session to Google's Gemini Live API. It does **not** bypass Google account/API eligibility, quotas, billing, or country/network restrictions. Cloudflare may be reachable on networks where direct Google access is blocked, but this is not guaranteed.

## Deploy (in your own Cloudflare account)

Requirements: Node.js 20+ and a Cloudflare account with Workers enabled.

```bash
npm install
npx wrangler login
# Generate a strong random value locally (do not paste it into chat or commit it):
# Linux/macOS: openssl rand -hex 32
npx wrangler secret put SAFA_PROXY_TOKEN
npx wrangler deploy
```

Copy the `https://<worker-name>.<your-subdomain>.workers.dev` URL shown by Wrangler and append `/gemini-live`.

## Build the Android APK with the relay enabled

From the Android project root (`SAFA-TV-Offline-Dub`):

```bash
gradle --no-daemon assembleDebug \
  -PGEMINI_PROXY_URL=https://<worker-name>.<your-subdomain>.workers.dev/gemini-live \
  -PGEMINI_PROXY_TOKEN=<the-same-token-you-entered-for-Wrangler>
```

Install `app/build/outputs/apk/debug/app-debug.apk`. Keep the token private and do not publish this APK publicly: a token embedded in an APK can be extracted. The app still needs its own valid Gemini API key in its existing settings; the key is sent to the Worker over TLS and forwarded to Google for authentication/billing.

## Security notes

- Do not commit the Worker secret or put it in a public repository.
- Use a private APK and rotate `SAFA_PROXY_TOKEN` if it is exposed.
- Consider Cloudflare rate limiting/WAF rules and usage monitoring.
- The relay is transport only; Google remains the upstream service and can reject the API key/model/session.
