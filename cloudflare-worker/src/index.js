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

const VERSION = "5.8.14";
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

function closeQuietly(socket, code = 1011, reason = "WebSocket relay closed") {
  try {
    if (socket && socket.readyState < WebSocket.CLOSING) {
      socket.close(code, reason);
    }
  } catch (_) {
    // The peer may already have closed.
  }
}

/**
 * Bridge both directions. A successful upstream handshake alone is not
 * enough: the Worker must accept both sockets and forward every frame.
 */
function bridgeSockets(clientSocket, upstreamSocket) {
  let finished = false;

  const stopBoth = (code, reason) => {
    if (finished) return;
    finished = true;
    closeQuietly(clientSocket, code, reason);
    closeQuietly(upstreamSocket, code, reason);
  };

  clientSocket.accept({ allowHalfOpen: true });
  upstreamSocket.accept({ allowHalfOpen: true });

  clientSocket.addEventListener("message", (event) => {
    try {
      if (upstreamSocket.readyState === WebSocket.OPEN) {
        upstreamSocket.send(event.data);
      }
    } catch (_) {
      stopBoth(1011, "Failed forwarding client message");
    }
  });

  upstreamSocket.addEventListener("message", (event) => {
    try {
      if (clientSocket.readyState === WebSocket.OPEN) {
        clientSocket.send(event.data);
      }
    } catch (_) {
      stopBoth(1011, "Failed forwarding Gemini message");
    }
  });

  clientSocket.addEventListener("close", (event) => {
    stopBoth(1000, event.reason || "App disconnected");
  });

  upstreamSocket.addEventListener("close", (event) => {
    stopBoth(1000, event.reason || "Gemini disconnected");
  });

  clientSocket.addEventListener("error", () => {
    stopBoth(1011, "App WebSocket error");
  });

  upstreamSocket.addEventListener("error", () => {
    stopBoth(1011, "Gemini WebSocket error");
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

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

      const upstreamSocket = upstreamResponse.webSocket;
      if (upstreamResponse.status !== 101 || !upstreamSocket) {
        const detail = await upstreamResponse.text().catch(() => "");
        return json({
          error: "Gemini WebSocket handshake rejected",
          upstreamStatus: upstreamResponse.status,
          detail: detail.slice(0, 1200),
          model: "models/gemini-3.8-live",
        }, 502);
      }

      // Accept the upstream socket and create a separate client-facing socket.
      // Returning upstreamResponse directly does not relay frames to Android.
      const pair = new WebSocketPair();
      const [clientSocket, workerSocket] = Object.values(pair);
      bridgeSockets(workerSocket, upstreamSocket);

      return new Response(null, {
        status: 101,
        webSocket: clientSocket,
      });
    } catch (error) {
      // Do not log or return request headers, API keys, or proxy tokens.
      return new Response(
        "Could not connect to Gemini: " +
          (error instanceof Error ? error.message : "upstream network error"),
        { status: 502, headers: { "content-type": "text/plain; charset=utf-8" } },
      );
    }
  },
};
