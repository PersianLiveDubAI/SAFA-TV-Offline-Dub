# SAFA TV Gemini Live relay

This Cloudflare Worker proxies the Gemini Live WebSocket connection. It keeps
the Android app's Gemini API key out of the Worker URL and checks a separate
shared proxy token before opening an upstream connection.

## Deploy

From this directory:

```bash
npm install
npx wrangler secret put SAFA_PROXY_TOKEN
npx wrangler deploy
```

Set `SAFA_PROXY_TOKEN` to a long random secret. Configure the Android build
with:

- `GEMINI_PROXY_URL`: the deployed Worker URL, for example
  `https://safa-gemini-live-relay.<your-subdomain>.workers.dev`
- `GEMINI_PROXY_TOKEN`: exactly the same random token.

The app appends `/gemini-live` automatically. The Gemini API key is entered
and stored in the Android app; it is forwarded to Google over TLS.

## Direct connection

The Android app can also connect directly to Google's Gemini Live endpoint
when `GEMINI_PROXY_URL` is left blank. In that case no Worker token is needed.
