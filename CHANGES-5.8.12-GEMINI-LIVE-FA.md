# SAFA TV 5.8.12 — Gemini Live connection update

- Switch the Live model from Gemini 4 Live Translate (Vertex AI / OAuth project credentials) to Gemini 3.8 Live on the Gemini Developer API, which accepts the user's AI Studio API key.
- Move Persian translation guidance into `systemInstruction`; remove the Vertex-only `translationConfig` block.
- Do not send realtime audio until the server confirms `setupComplete`.
- Keep Cloudflare proxy token authentication and app-provided API key forwarding.

Note: free-tier availability and quotas are controlled by Google and can vary by project. This source update does not guarantee a free quota or a successful production build; verify with GitHub Actions and a live connection test.
