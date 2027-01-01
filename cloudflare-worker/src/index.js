/**
 * SAFA TV - Gemini Live WebSocket Relay (safe diagnostics)
 * Secrets and credential values are NEVER logged or returned.
 */
const VERSION = "5.9.0-gemini4-vertex-oauth";
const GEMINI_LIVE_URL = "https://aiplatform.googleapis.com/ws/google.cloud.aiplatform.v1.LlmBidiService/BidiGenerateContent";
const TOKEN_URL = "https://oauth2.googleapis.com/token";
let cachedAccessToken = "";
let cachedTokenExpiry = 0;

function base64Url(bytes) {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=/g, "").replace(/\\+/g, "-").replace(/\\//g, "_");
}
function utf8Base64Url(value) { return base64Url(new TextEncoder().encode(value)); }
function pemToBytes(pem) {
  const body = pem.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\\s/g, "");
  const binary = atob(body);
  return Uint8Array.from(binary, c => c.charCodeAt(0));
}
async function getVertexAccessToken(env) {
  const raw = env.GEMINI_SERVICE_ACCOUNT_JSON || "";
  if (!raw || !env.GCP_PROJECT_ID) throw new Error("Configure GEMINI_SERVICE_ACCOUNT_JSON and GCP_PROJECT_ID in Worker.");
  if (cachedAccessToken && Date.now() < cachedTokenExpiry - 60000) return cachedAccessToken;
  const account = JSON.parse(raw);
  if (!account.client_email || !account.private_key) throw new Error("Service account JSON lacks required signing fields.");
  const now = Math.floor(Date.now() / 1000);
  const unsigned = utf8Base64Url(JSON.stringify({ alg: "RS256", typ: "JWT" })) + "." +
    utf8Base64Url(JSON.stringify({ iss: account.client_email, scope: "https://www.googleapis.com/auth/cloud-platform",
      aud: account.token_uri || TOKEN_URL, iat: now, exp: now + 3600 }));
  const key = await crypto.subtle.importKey("pkcs8", pemToBytes(account.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
  const assertion = unsigned + "." + base64Url(new Uint8Array(signature));
  const response = await fetch(account.token_uri || TOKEN_URL, {
    method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion })
  });
  const payload = await response.json().catch(() => ({}));
  if (!response.ok || !payload.access_token) throw new Error("Google OAuth token exchange failed (" + response.status + "): " +
    safeDetail(payload.error_description || payload.error || "No access token"));
  cachedAccessToken = payload.access_token;
  cachedTokenExpiry = Date.now() + Math.max(60, Number(payload.expires_in) || 3600) * 1000;
  return cachedAccessToken;
}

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

function bridgeSockets(clientSocket, upstreamSocket, requestId, projectId) {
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
      if (upstreamSocket.readyState === WebSocket.OPEN) {
        let outgoing = event.data;
        if (typeof outgoing === "string") {
          try {
            const message = JSON.parse(outgoing);
            if (message.setup) {
              message.setup.model = "projects/" + projectId + "/locations/global/publishers/google/models/gemini-4-live-translate";
              outgoing = JSON.stringify(message);
            }
          } catch (_) {}
        }
        upstreamSocket.send(outgoing);
      }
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
        provider: "Google Cloud Gemini platform",
        service: "Gemini 4 Live Translate",
        oauthConfigured: Boolean(env.GEMINI_SERVICE_ACCOUNT_JSON),
        projectConfigured: Boolean(env.GCP_PROJECT_ID),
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

    try {
      const accessToken = await getVertexAccessToken(env);
      const projectId = String(env.GCP_PROJECT_ID).trim();
      const upstreamResponse = await fetch(GEMINI_LIVE_URL, {
        method: "GET",
        headers: { Upgrade: "websocket", Authorization: "Bearer " + accessToken },
      });
      const upstreamSocket = upstreamResponse.webSocket;
      diag(requestId, "vertex_upstream_response", { status: upstreamResponse.status,
        hasWebSocket: Boolean(upstreamSocket), elapsedMs: Date.now() - started });
      if (upstreamResponse.status !== 101 || !upstreamSocket) {
        const detail = safeDetail(await upstreamResponse.text().catch(() => ""));
        diag(requestId, "vertex_upstream_rejected", { status: upstreamResponse.status, detail });
        return json({
          error: "Gemini 4 Live Translate handshake rejected",
          upstreamStatus: upstreamResponse.status,
          detail,
          likelyCause: upstreamResponse.status === 401 || upstreamResponse.status === 403
            ? "Check service-account IAM permissions, Vertex AI API enablement, and project access."
            : upstreamResponse.status === 404
              ? "Check model availability and the global endpoint."
              : "Check Google Cloud project, quota, and service availability.",
          diagnosticId: requestId,
        }, 502);
      }
      const pair = new WebSocketPair();
      const [clientSocket, workerSocket] = Object.values(pair);
      bridgeSockets(workerSocket, upstreamSocket, requestId, projectId);
      diag(requestId, "vertex_upstream_handshake_success", { elapsedMs: Date.now() - started });
      return new Response(null, { status: 101, webSocket: clientSocket });
    } catch (error) {
      const message = safeDetail(error instanceof Error ? error.message : "Vertex connection failed");
      diag(requestId, "vertex_exception", { message, elapsedMs: Date.now() - started });
      return json({ error: "Could not connect to Gemini 4 Live Translate", detail: message,
        diagnosticId: requestId }, 502);
    }
  },
};
