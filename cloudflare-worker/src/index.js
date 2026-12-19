
/**
 * SAFA TV - Gemini Live WebSocket Relay
 * Version: 5.8.0
 *
 * Required Cloudflare Secrets:
 *   GEMINI_API_KEY
 *   SAFA_PROXY_TOKEN
 *
 * Android header:
 *   X-Safa-Proxy-Token
 *
 * Routes:
 *   GET /health
 *   GET /gemini-live  (WebSocket)
 */

const VERSION = "5.8.0";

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

    // Health check
    if (url.pathname === "/health" && request.method === "GET") {
      return json({
        name: "SAFA TV Backend",
        status: "online",
        version: VERSION,
        provider: "Google Gemini",
        service: "Gemini Live WebSocket",
        models: {
          text: "gemini-3.8-flash",
          speech: "gemini-3.8-flash-lite-tts",
        },
        secrets: {
          gemini: Boolean(env.GEMINI_API_KEY),
          proxy: Boolean(env.SAFA_PROXY_TOKEN),
        },
      });
    }

    // Only Gemini Live route
    if (url.pathname !== "/gemini-live") {
      return json({ error: "Not found" }, 404);
    }

    // WebSocket method validation
    if (
      request.method !== "GET" ||
      (request.headers.get("Upgrade") || "").toLowerCase() !== "websocket"
    ) {
      return new Response("WebSocket upgrade required", {
        status: 426,
      });
    }

    // Check Cloudflare secrets
    const expectedToken = env.SAFA_PROXY_TOKEN || "";
    const apiKey = env.GEMINI_API_KEY || "";

    if (!expectedToken || !apiKey) {
      return json({
        error: "Cloudflare secrets are not configured",
        missing: {
          SAFA_PROXY_TOKEN: !expectedToken,
          GEMINI_API_KEY: !apiKey,
        },
      }, 503);
    }

    // Validate Android relay token
    const suppliedToken =
      request.headers.get("X-Safa-Proxy-Token") || "";

    if (suppliedToken !== expectedToken) {
      return new Response("Unauthorized: invalid SAFA proxy token", {
        status: 401,
      });
    }

    try {
      // Gemini Live WebSocket authentication
      const upstreamUrl = new URL(GEMINI_LIVE_URL);
      upstreamUrl.searchParams.set("key", apiKey);

      const upstreamResponse = await fetch(upstreamUrl.toString(), {
        method: "GET",
        headers: {
          "Upgrade": "websocket",
        },
      });

      // Successful WebSocket handshake
      if (
        upstreamResponse.status === 101 &&
        upstreamResponse.webSocket
      ) {
        return upstreamResponse;
      }

      // Read Gemini error safely
      const detail = await upstreamResponse.text().catch(() => "");

      return new Response(
        "Gemini WebSocket handshake rejected (" +
          upstreamResponse.status +
          ")" +
          (detail ? ": " + detail.slice(0, 1000) : ""),
        {
          status: 502,
          headers: {
            "content-type": "text/plain; charset=utf-8",
            "cache-control": "no-store",
          },
        }
      );
    } catch (error) {
      return new Response(
        "Could not connect to Gemini: " +
          (error instanceof Error
            ? error.message
            : "upstream network error"),
        {
          status: 502,
          headers: {
            "content-type": "text/plain; charset=utf-8",
          },
        }
      );
    }
  },
};
