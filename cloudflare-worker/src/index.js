/**
 * SAFA TV - Gemini Live WebSocket Relay (safe diagnostics)
 * Secrets and credential values are NEVER logged or returned.
 */
const VERSION = "5.8.16-gemini-diagnostics";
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

function diag(id, stage, fields = {}) {
  // Only pass booleans, status codes, durations, and sanitized short messages.
  console.log(JSON.stringify({ diagnostic: "SAFA_GEMINI", id, stage, ...fields }));
}

function safeDetail(value, apiKey = "") {
  let s = String(value || "");
  if (apiKey) s = s.split(apiKey).join("[REDACTED]");
  s = s.replace(/AIza[0-9A-Za-z_-]{20,}/g, "[REDACTED_API_KEY]");
  s = s.replace(/([?&]key=)[^&\s"'<>]+/gi, "$1[REDACTED]");
  s = s.replace(/(x-safa-proxy-token|x-goog-api-key)\s*[:=]\s*[^,\s]+/gi, "$1=[REDACTED]");
  s = s.replace(/bearer\s+[A-Za-z0-9._~+/-]+=*/gi, "Bearer [REDACTED]");
  return s.replace(/\s+/g, " ").slice(0, 700);
}

function closeQuietly(socket, code = 1011, reason = "WebSocket relay closed") {
  try {
    if (socket && socket.readyState < WebSocket.CLOSING) socket.close(code, reason);
  } catch (_) {}
}

function bridgeSockets(clientSocket, upstreamSocket, requestId) {
  let finished = false;
  const stopBoth = (code, reason, source) => {
    if (finished) return;
    finished = true;
    diag(requestId, "socket_closed", { source, code, reason: safeDetail(reason, "") });
    closeQuietly(clientSocket, code, reason);
    closeQuietly(upstreamSocket, code, reason);
  };

  clientSocket.accept({ allowHalfOpen: true });
  upstreamSocket.accept({ allowHalfOpen: true });
  diag(requestId, "relay_established");

  clientSocket.addEventListener("message", (event) => {
    try {
      if (upstreamSocket.readyState === WebSocket.OPEN) upstreamSocket.send(event.data);
    } catch (_) { stopBoth(1011, "Forwarding failed", "client_to_gemini"); }
  });
  upstreamSocket.addEventListener("message", (event) => {
    try {
      if (clientSocket.readyState === WebSocket.OPEN) clientSocket.send(event.data);
    } catch (_) { stopBoth(1011, "Forwarding failed", "gemini_to_client"); }
  });
  clientSocket.addEventListener("close", (event) =>
    stopBoth(1000, event.reason || "App disconnected", "client"));
  upstreamSocket.addEventListener("close", (event) =>
    stopBoth(1000, event.reason || "Gemini disconnected", "gemini"));
  clientSocket.addEventListener("error", () =>
    stopBoth(1011, "WebSocket error", "client"));
  upstreamSocket.addEventListener("error", () =>
    stopBoth(1011, "WebSocket error", "gemini"));
}

export default {
  async fetch(request, env) {
    const started = Date.now();
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";
    const requestId = request.headers.get("cf-ray") || crypto.randomUUID();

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
      diag(requestId, "route_not_found");
      return json({ error: "Not found", expectedWebSocketPath: "/gemini-live" }, 404);
    }

    const isUpgrade = (request.headers.get("Upgrade") || "").toLowerCase() === "websocket";
    diag(requestId, "incoming", {
      method: request.method,
      websocketUpgrade: isUpgrade,
      proxyTokenHeaderPresent: Boolean(request.headers.get("X-Safa-Proxy-Token")),
      apiKeyHeaderPresent: Boolean(request.headers.get("X-Goog-Api-Key")),
    });

    if (request.method !== "GET" || !isUpgrade) {
      diag(requestId, "rejected_client_upgrade");
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const expectedToken = env.SAFA_PROXY_TOKEN || "";
    if (!expectedToken) {
      diag(requestId, "rejected_proxy_secret_missing");
      return json({ error: "Cloudflare proxy secret is not configured" }, 503);
    }

    const suppliedToken = request.headers.get("X-Safa-Proxy-Token") || "";
    const tokenMatches = suppliedToken === expectedToken;
    diag(requestId, "proxy_auth_checked", { tokenMatches });
    if (!tokenMatches) return new Response("Unauthorized: invalid proxy token", { status: 401 });

    const headerKey = request.headers.get("X-Goog-Api-Key") || "";
    const apiKey = headerKey || env.GEMINI_API_KEY || "";
    const keySource = headerKey ? "app_header" : (env.GEMINI_API_KEY ? "worker_secret" : "missing");
    diag(requestId, "gemini_key_checked", { keyPresent: Boolean(apiKey), keySource });
    if (!apiKey) return json({ error: "Gemini API key is missing" }, 401);

    try {
      const upstreamUrl = new URL(GEMINI_LIVE_URL);
      upstreamUrl.searchParams.set("key", apiKey);
      diag(requestId, "upstream_connect_started", { keySource });

      const upstreamResponse = await fetch(upstreamUrl.toString(), {
        method: "GET",
        headers: { Upgrade: "websocket" },
      });

      const upstreamSocket = upstreamResponse.webSocket;
      diag(requestId, "upstream_response", {
        status: upstreamResponse.status,
        statusText: safeDetail(upstreamResponse.statusText, apiKey),
        hasWebSocket: Boolean(upstreamSocket),
        elapsedMs: Date.now() - started,
      });

      if (upstreamResponse.status !== 101 || !upstreamSocket) {
        const detail = await upstreamResponse.text().catch(() => "");
        const clean = safeDetail(detail, apiKey);
        diag(requestId, "upstream_rejected", {
          status: upstreamResponse.status,
          detail: clean,
        });
        const upstreamStatus = upstreamResponse.status;
        const likelyCause = upstreamStatus === 403
          ? "Google rejected this API key or project: check Gemini API enablement, API-key restrictions, account/region eligibility, model access, and quota."
          : upstreamStatus === 401
            ? "Google did not accept the supplied Gemini API key."
            : upstreamStatus === 429
              ? "Gemini quota or request-rate limit was reached."
              : upstreamStatus === 404
                ? "The requested Gemini Live model or endpoint was not found for this API."
                : "Google rejected the WebSocket handshake.";
        return json({
          error: "Gemini WebSocket handshake rejected",
          upstreamStatus,
          upstreamStatusText: safeDetail(upstreamResponse.statusText, apiKey),
          detail: clean,
          likelyCause,
          diagnosticId: requestId,
        }, 502);
      }

      const pair = new WebSocketPair();
      const [clientSocket, workerSocket] = Object.values(pair);
      bridgeSockets(workerSocket, upstreamSocket, requestId);
      diag(requestId, "upstream_handshake_success", { elapsedMs: Date.now() - started });

      return new Response(null, { status: 101, webSocket: clientSocket });
    } catch (error) {
      const message = safeDetail(error instanceof Error ? error.message : "upstream network error", apiKey);
      diag(requestId, "upstream_exception", {
        message,
        elapsedMs: Date.now() - started,
      });
      return json({
        error: "Could not connect to Gemini",
        detail: message,
        diagnosticId: requestId,
      }, 502);
    }
  },
};
