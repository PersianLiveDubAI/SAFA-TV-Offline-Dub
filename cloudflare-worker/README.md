# SAFA TV — Gemini Live relay (Cloudflare Worker)

This Worker validates a private relay token and forwards the WebSocket handshake to Google's Gemini Live API. The user's Gemini API key is sent to Google in the `X-Goog-Api-Key` header over TLS.

**This relay does not bypass Google's API eligibility, quota, billing, account, or country/network restrictions.** A valid Gemini API key with access to the selected Live model is still required.

## 1. Deploy the Worker

In Cloudflare Workers & Pages, create a Worker named:

`safa-gemini-live-relay`

Upload the files in this folder, preserving this structure:

```
cloudflare-worker/
  package.json
  wrangler.toml
  src/
    index.js
```

Set a Worker secret named `SAFA_PROXY_TOKEN` to a long random value. Do not send this token in chat or expose it publicly.

Deploy the Worker. Its endpoints are:

- Health check: `https://safa-gemini-live-relay.<your-subdomain>.workers.dev/health`
- WebSocket relay: `wss://safa-gemini-live-relay.<your-subdomain>.workers.dev/gemini-live`

The health check should return JSON with `"status":"online"`.

## 2. Configure GitHub Actions for the APK

In the GitHub repository, open **Settings → Secrets and variables → Actions**.

Create:

- Repository variable `GEMINI_PROXY_URL` = `https://safa-gemini-live-relay.<your-subdomain>.workers.dev/gemini-live`
- Repository secret `SAFA_PROXY_TOKEN` = the exact same value used for the Cloudflare Worker secret.

Then run the **SAFA TV Android Build** workflow. The workflow embeds the relay URL and token into the private APK.

## 3. Use the APK

Install the newly built APK and enter the user's own Gemini API key in SAFA TV settings. Never share the Gemini API key or relay token in screenshots or chat.

The relay token is embedded in this private APK. Treat the APK as private and rotate the Worker secret if the APK is shared publicly.
