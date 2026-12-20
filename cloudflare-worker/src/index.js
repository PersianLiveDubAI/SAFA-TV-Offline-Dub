/**
 * SAFA TV - Gemini Live WebSocket Relay
 * Relays frames bidirectionally between the Android client and Gemini.
 * Required Worker secret: SAFA_PROXY_TOKEN
 */
const VERSION = "5.8.4";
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

    if ((path === "/" || path === "/health") && request.method === "GET") {
      return json({
        name: "SAFA TV Backend",
        status: "online",
        version: VERSION,
        provider: "Google Gemini",
        service: "Gemini Live WebSocket relay",
        websocketPath: "/gemini-live",
        proxyTokenConfigured: Boolean(env.SAFA_PROXY_TOKEN),
        geminiKeyMode: env.GEMINI_API_KEY ? "worker-secret" : "provided-by-app",
      });
    }

    if (path !== "/gemini-live") {
      return json({ error: "Not found", expectedWebSocketPath: "/gemini-live" }, 404);
    }
    if (request.method !== "GET" ||
        (request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const expectedToken = env.SAFA_PROXY_TOKEN || "";
    if (!expectedToken) return json({ error: "SAFA_PROXY_TOKEN is not configured" }, 503);
    if ((request.headers.get("X-Safa-Proxy-Token") || "") !== expectedToken) {
      return new Response("Unauthorized: invalid SAFA proxy token", { status: 401 });
    }

    const apiKey = env.GEMINI_API_KEY || request.headers.get("X-Goog-Api-Key") || "";
    if (!apiKey) return json({ error: "Gemini API key is missing" }, 401);

    let upstreamResponse;
    try {
      const upstreamUrl = new URL(GEMINI_LIVE_URL);
      upstreamUrl.searchParams.set("key", apiKey);
      upstreamResponse = await fetch(upstreamUrl.toString(), {
        method: "GET",
        headers: { Upgrade: "websocket" },
      });
    } catch (error) {
      console.error("Gemini upstream handshake exception", error?.message || "unknown");
      return json({ error: "Gemini upstream connection failed", detail: String(error?.message || error).slice(0, 500) }, 502);
    }

    const upstream = upstreamResponse.webSocket;
    if (upstreamResponse.status !== 101 || !upstream) {
      const detail = await upstreamResponse.text().catch(() => "");
      console.error("Gemini upstream rejected WebSocket", upstreamResponse.status, detail.slice(0, 500));
      return json({
        error: "Gemini rejected WebSocket handshake",
        upstreamStatus: upstreamResponse.status,
        detail: detail.slice(0, 1000),
      }, 502);
    }

    // An outbound Worker WebSocket must be accepted and explicitly relayed
    // through an inbound WebSocketPair; returning fetch()'s Response directly
    // does not bridge the two independent sockets.
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept({ allowHalfOpen: true });
    upstream.accept({ allowHalfOpen: true });

    let ended = false;
    const closeBoth = (code = 1000, reason = "connection closed") => {
      if (ended) return;
      ended = true;
      try { server.close(code, reason.slice(0, 120)); } catch (_) {}
      try { upstream.close(code, reason.slice(0, 120)); } catch (_) {}
    };

    server.addEventListener("message", (event) => {
      try { if (upstream.readyState === WebSocket.OPEN) upstream.send(event.data); }
      catch (error) { console.error("Client-to-Gemini relay error", error?.message || error); closeBoth(1011, "upstream relay error"); }
    });
    upstream.addEventListener("message", (event) => {
      try { if (server.readyState === WebSocket.OPEN) server.send(event.data); }
      catch (error) { console.error("Gemini-to-client relay error", error?.message || error); closeBoth(1011, "downstream relay error"); }
    });
    server.addEventListener("close", (event) => closeBoth(event.code || 1000, event.reason || "client closed"));
    upstream.addEventListener("close", (event) => closeBoth(event.code || 1000, event.reason || "Gemini closed"));
    server.addEventListener("error", () => closeBoth(1011, "client socket error"));
    upstream.addEventListener("error", () => closeBoth(1011, "Gemini socket error"));

    return new Response(null, { status: 101, webSocket: client });
  },
};
