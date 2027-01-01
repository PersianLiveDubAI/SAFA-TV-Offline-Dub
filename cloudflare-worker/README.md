# SAFA TV — Gemini 4 Live Translate relay (Cloudflare Worker)

This Worker connects the app to **Gemini 4 Live Translate on Google Cloud's Gemini platform (Vertex AI)**. Gemini 4 Live Translate's WebSocket endpoint requires an OAuth 2.0 bearer token and a project-scoped model resource. A Gemini AI Studio API key alone is not sufficient for this model.

The Worker signs a short-lived OAuth assertion with a Google service-account private key, exchanges it for an access token, and keeps the credential on the server. The app never receives the service-account key or OAuth token. The Worker rewrites the initial setup model resource to the configured project.

## 1. Prepare Google Cloud

1. Create or select a Google Cloud project and note its **Project ID**.
2. Enable the **Vertex AI API**: `aiplatform.googleapis.com`.
3. Create a service account dedicated to this relay.
4. Grant it the **Vertex AI User** role (`roles/aiplatform.user`) on the project.
5. Create and download a JSON key for that service account. Keep this file private.

Google Cloud may require billing to be enabled and the model to be available to the project. Check the Gemini 4 Live Translate model page and project quotas before testing.

## 2. Configure and deploy the Worker

Requirements: Node.js 20+ and a Cloudflare account with Workers enabled.

From this directory:

```bash
npm install
npx wrangler login
# Enter the Google Cloud Project ID when prompted:
npx wrangler secret put GCP_PROJECT_ID
# Paste the COMPLETE service-account JSON file when prompted:
npx wrangler secret put GEMINI_SERVICE_ACCOUNT_JSON
# Create a long random token locally; never commit or share it:
openssl rand -hex 32
npx wrangler secret put SAFA_PROXY_TOKEN
npx wrangler deploy
```

For `GCP_PROJECT_ID`, Wrangler accepts a secret even though the project ID is not confidential. For `GEMINI_SERVICE_ACCOUNT_JSON`, paste the entire JSON document, not its filename or only the private key.

After deployment, open `https://<worker-name>.<your-subdomain>.workers.dev/health`. The response should show `oauthConfigured: true` and `projectConfigured: true`. It must not expose credentials.

## 3. Build the Android APK with the relay

From the Android project root:

```bash
gradle --no-daemon assembleDebug \
  -PGEMINI_PROXY_URL=https://<worker-name>.<your-subdomain>.workers.dev \
  -PGEMINI_PROXY_TOKEN=<the-same-token-you-entered-for-Wrangler>
```

The app appends `/gemini-live` automatically. The existing Gemini key field may remain visible for compatibility with other Gemini features, but this Gemini 4 Live Translate relay authenticates with the service account stored in Cloudflare—not that API key.

Install `app/build/outputs/apk/debug/app-debug.apk`. Keep the proxy token private. A token embedded in an APK can be extracted; use rate limiting and rotate the token if the APK is distributed beyond trusted users.

## Security and troubleshooting

- Never commit the service-account JSON, private key, OAuth token, or proxy token.
- If `/health` reports either configuration flag as false, configure the missing Worker value and redeploy.
- HTTP 401/403 from Google usually indicates service-account/IAM/API enablement or project access problems.
- HTTP 404 may indicate model availability or endpoint configuration.
- Check Cloudflare Worker logs using the diagnostic ID returned by the app. Logs intentionally omit credentials.
- This relay does not bypass Google Cloud billing, quotas, account eligibility, model availability, or regional restrictions.
