/**
 * SAFA TV Gemini Live WebSocket relay.
 *
 * Required Worker secret:
 *   SAFA_PROXY_TOKEN     long random token shared with the private Android build
 *
 * The app's encrypted Gemini API key is forwarded in X-Goog-Api-Key over TLS.
 *
 * Deploy with: npx wrangler deploy
 */
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/gemini-live") {
      return new Response("Not found", { status: 404 });
    }
    if (request.method !== "GET" ||
        (request.headers.get("Upgrade") || "").toLowerCase() !== "websocket") {
      return new Response("WebSocket upgrade required", { status: 426 });
    }
    const suppliedToken = request.headers.get("X-Safa-Proxy-Token") || "";
    if (!env.SAFA_PROXY_TOKEN || suppliedToken !== env.SAFA_PROXY_TOKEN) {
      return new Response("Unauthorized", { status: 401 });
    }
    const apiKey = request.headers.get("X-Goog-Api-Key") || "";
    if (!apiKey) return new Response("Gemini API key is missing", { status: 400 });

    const upstreamUrl =
      "https://generativelanguage.googleapis.com/ws/" +
      "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";

    let upstreamResponse;
    try {
      upstreamResponse = await fetch(upstreamUrl, {
        headers: {
          Upgrade: "websocket",
          "X-Goog-Api-Key": apiKey,
        },
      });
    } catch {
      return new Response("Could not reach Gemini upstream", { status: 502 });
    }
    const upstream = upstreamResponse.webSocket;
    if (!upstream || upstreamResponse.status !== 101) {
      return new Response(
        `Gemini WebSocket handshake failed (${upstreamResponse.status})`,
        { status: 502 }
      );
    }

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    upstream.accept();

    let closed = false;
    const closeBoth = (code = 1000, reason = "Connection closed") => {
      if (closed) return;
      closed = true;
      try { server.close(code, reason.slice(0, 120)); } catch {}
      try { upstream.close(code, reason.slice(0, 120)); } catch {}
    };

    server.addEventListener("message", event => {
      if (closed) return;
      try { upstream.send(event.data); }
      catch { closeBoth(1011, "Upstream send failed"); }
    });
    upstream.addEventListener("message", event => {
      if (closed) return;
      try { server.send(event.data); }
      catch { closeBoth(1011, "Client send failed"); }
    });
    server.addEventListener("close", event => closeBoth(event.code || 1000, "Client closed"));
    upstream.addEventListener("close", event => closeBoth(event.code || 1000, "Gemini closed"));
    server.addEventListener("error", () => closeBoth(1011, "Client socket error"));
    upstream.addEventListener("error", () => closeBoth(1011, "Gemini socket error"));

    return new Response(null, { status: 101, webSocket: client });
  },
};
