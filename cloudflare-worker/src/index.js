/**
 * SAFA TV - Gemini Live WebSocket Relay
 *
 * Required Cloudflare Worker secret:
 *   SAFA_PROXY_TOKEN
 *
 * The Gemini API key is supplied by the Android app in X-Goog-Api-Key and is
 * forwarded to Google over TLS. GEMINI_API_KEY may optionally be configured
 * as a Worker secret for deployments that prefer a server-side key.
 *
 * Routes:
 *   GET /health       health/configuration check
 *   GET /gemini-live  Gemini Live WebSocket relay
 */

const VERSION = "5.8.9";
const GEMINI_LIVE_URL =
  "https://generativelanguage.googleapis.com/ws/" +
  "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
    },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    // Root and /health both provide a useful diagnostic instead of a confusing
    // 404 when a user accidentally omits the endpoint path.
    if ((path === "/" || path === "/health") && request.method === "GET") {
      return json({
        name: "SAFA TV Backend",
        status: "online",
        version: VERSION,
        provider: "Google Gemini",
        service: "Gemini Live WebSocket",
        websocketPath: "/gemini-live",
        authentication: {
          proxyTokenConfigured: Boolean(env.SAFA_PROXY_TOKEN),
          geminiKeyMode: env.GEMINI_API_KEY ? "worker-secret" : "provided-by-app",
        },
      });
    }

    if (path !== "/gemini-live") {
      return json({
        error: "Not found",
        expectedWebSocketPath: "/gemini-live",
        healthPath: "/health",
      }, 404);
    }

    if (
      request.method !== "GET" ||
      (request.headers.get("Upgrade") || "").toLowerCase() !== "websocket"
    ) {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const expectedToken = env.SAFA_PROXY_TOKEN || "";
    if (!expectedToken) {
      return json({ error: "Cloudflare secret SAFA_PROXY_TOKEN is not configured" }, 503);
    }

    const suppliedToken = request.headers.get("X-Safa-Proxy-Token") || "";
    if (suppliedToken !== expectedToken) {
      return new Response("Unauthorized: invalid SAFA proxy token", { status: 401 });
    }

    // The app normally supplies its own key. An optional Worker secret is a
    // fallback, not a mandatory second key (the previous implementation
    // incorrectly required GEMINI_API_KEY even though Android sent the key).
    const apiKey = request.headers.get("X-Goog-Api-Key") || env.GEMINI_API_KEY || "";
    if (!apiKey) {
      return json({
        error: "Gemini API key is missing",
        hint: "Enter a Gemini API key in SAFA TV, or configure GEMINI_API_KEY as a Worker secret.",
      }, 401);
    }

    try {
      const upstreamUrl = new URL(GEMINI_LIVE_URL);
      upstreamUrl.searchParams.set("key", apiKey);
      const upstreamResponse = await fetch(upstreamUrl.toString(), {
        method: "GET",
        headers: { Upgrade: "websocket" },
      });

      if (upstreamResponse.status === 101 && upstreamResponse.webSocket) {
        return upstreamResponse;
      }

      const detail = await upstreamResponse.text().catch(() => "");
      // Preserve the upstream status in a structured diagnostic. Never include
      // request headers or credentials in logs or response bodies.
      return json({
        error: "Gemini WebSocket handshake rejected",
        upstreamStatus: upstreamResponse.status,
        detail: detail.slice(0, 1200),
        model: "models/gemini-4-live-translate",
      }, 502);
    } catch (error) {
      return new Response(
        "Could not connect to Gemini: " +
          (error instanceof Error ? error.message : "upstream network error"),
        { status: 502, headers: { "content-type": "text/plain; charset=utf-8" } },
      );
    }
  },
};
