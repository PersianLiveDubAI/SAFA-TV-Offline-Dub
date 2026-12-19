/**
 * SAFA TV -> Gemini Live WebSocket pass-through.
 *
 * Cloudflare Worker secret required:
 *   SAFA_PROXY_TOKEN
 *
 * Android sends:
 *   X-Safa-Proxy-Token: shared relay token
 *   X-Goog-Api-Key: user's Gemini API key
 *
 * This Worker validates the relay token, then forwards the WebSocket
 * handshake to Gemini with the user's API key. The WebSocket itself is
 * passed through by Cloudflare; this Worker does not inspect audio/messages.
 */
const GEMINI_LIVE_URL =
  "https://generativelanguage.googleapis.com/ws/" +
  "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (url.pathname === "/health" && request.method === "GET") {
      return json({ name: "SAFA TV Gemini Live Relay", status: "online" });
    }

    if (url.pathname !== "/gemini-live") {
      return new Response("Not found", { status: 404 });
    }

    if (request.method !== "GET" ||
        (request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }

    const expectedToken = env.SAFA_PROXY_TOKEN || "";
    const suppliedToken = request.headers.get("X-Safa-Proxy-Token") || "";
    if (!expectedToken || suppliedToken !== expectedToken) {
      return new Response("Unauthorized: invalid SAFA proxy token", { status: 401 });
    }

    const apiKey = request.headers.get("X-Goog-Api-Key") || "";
    if (!apiKey.trim()) {
      return new Response("Missing Gemini API key", { status: 400 });
    }

    try {
      // Cloudflare supports proxying an upstream WebSocket handshake by
      // forwarding the Upgrade request and returning the upstream Response.
      const upstreamResponse = await fetch(GEMINI_LIVE_URL, {
        method: "GET",
        headers: {
          "Upgrade": "websocket",
          "X-Goog-Api-Key": apiKey,
        },
      });

      if (upstreamResponse.status !== 101 || !upstreamResponse.webSocket) {
        const detail = await upstreamResponse.text().catch(() => "");
        return new Response(
          "Gemini WebSocket handshake rejected (" +
            upstreamResponse.status + ")" +
            (detail ? ": " + detail.slice(0, 500) : ""),
          { status: 502 }
        );
      }

      // Preserve the successful 101 response and its WebSocket object.
      return upstreamResponse;
    } catch (error) {
      return new Response(
        "Could not connect to Gemini: " +
          (error instanceof Error ? error.message : "upstream network error"),
        { status: 502 }
      );
    }
  },
};
