import { WebSocket, WebSocketServer } from "ws";
import OpusScript from "opusscript";

const ROUTE = /^\/api\/v1\/devices\/([A-Za-z0-9_-]{1,64})\/gemini\/live$/;
const GEMINI_LIVE_ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
const OPUS_RATE = 8_000;
const OPUS_FRAME_SAMPLES = 160; // 20 ms at 8 kHz, mono
const MAX_OPUS_PACKET_BYTES = 1_500;
const MAX_CONTROL_BYTES = 64 * 1024;

function pcm8kTo16k(pcm8k) {
  if (pcm8k.length !== OPUS_FRAME_SAMPLES * 2) throw new Error("invalid_opus_frame_duration");
  const pcm16k = Buffer.allocUnsafe(OPUS_FRAME_SAMPLES * 4);
  for (let i = 0; i < OPUS_FRAME_SAMPLES; i++) {
    const current = pcm8k.readInt16LE(i * 2);
    const next = i + 1 < OPUS_FRAME_SAMPLES ? pcm8k.readInt16LE((i + 1) * 2) : current;
    pcm16k.writeInt16LE(current, i * 4);
    pcm16k.writeInt16LE(Math.trunc((current + next) / 2), i * 4 + 2);
  }
  return pcm16k;
}

function sendJson(socket, value) {
  if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(value));
}

function errorPayload(message, status = "FAILED_PRECONDITION") {
  return { error: { message, status } };
}

/**
 * Adds an authenticated Opus-to-Gemini Live WebSocket endpoint to an existing HTTP server.
 * The application sends one raw Opus packet per binary WebSocket message (8 kHz mono, 20 ms).
 */
export function attachGeminiLiveRelay(server, {
  authenticateDevice,
  apiKey = process.env.GEMINI_API_KEY || "",
  modelOverride = process.env.GEMINI_LIVE_MODEL || "",
  upstreamUrl = null,
  onSession = () => {},
}) {
  if (typeof authenticateDevice !== "function") throw new TypeError("authenticateDevice callback is required");
  const wss = new WebSocketServer({ noServer: true, maxPayload: MAX_CONTROL_BYTES, perMessageDeflate: false });

  server.on("upgrade", (request, socket, head) => {
    let url;
    try { url = new URL(request.url || "/", "http://localhost"); }
    catch { socket.destroy(); return; }
    const match = url.pathname.match(ROUTE);
    if (!match) { socket.destroy(); return; }
    const deviceId = match[1];
    let authorized = false;
    try { authorized = authenticateDevice(request, deviceId) === true; }
    catch { authorized = false; }
    if (!authorized) {
      socket.write("HTTP/1.1 401 Unauthorized\r\nConnection: close\r\nContent-Length: 0\r\n\r\n");
      socket.destroy();
      return;
    }
    socket.setNoDelay(true);
    wss.handleUpgrade(request, socket, head, (client) => {
      wss.emit("connection", client, request, deviceId);
    });
  });

  wss.on("connection", (client, _request, deviceId) => {
    const decoder = new OpusScript(OPUS_RATE, 1, OpusScript.Application.VOIP);
    let upstream = null;
    let setupSeen = false;
    let setupComplete = false;
    let ended = false;
    let lastActivityAt = Date.now();
    const session = { deviceId, close: () => closeSession(1000, "session_closed") };
    onSession(session, 1);

    function closeSession(code = 1000, reason = "closed") {
      if (ended) return;
      ended = true;
      clearInterval(idleCheck);
      try { decoder.delete(); } catch { /* best effort cleanup */ }
      if (upstream && upstream.readyState !== WebSocket.CLOSED) {
        try { upstream.close(code === 1000 ? 1000 : 1011, reason.slice(0, 100)); } catch { upstream.terminate(); }
      }
      if (client.readyState !== WebSocket.CLOSED) {
        try { client.close(code, reason.slice(0, 100)); } catch { client.terminate(); }
      }
      onSession(session, -1);
    }

    function fail(message, status = "FAILED_PRECONDITION") {
      sendJson(client, errorPayload(message, status));
      closeSession(1011, "relay_error");
    }

    function makeUpstreamUrl() {
      if (upstreamUrl) return typeof upstreamUrl === "function" ? upstreamUrl(apiKey) : upstreamUrl;
      return `${GEMINI_LIVE_ENDPOINT}?key=${encodeURIComponent(apiKey)}`;
    }

    function startGemini(setupMessage) {
      if (!apiKey) { fail("Gemini relay is missing GEMINI_API_KEY", "UNAUTHENTICATED"); return; }
      const setup = setupMessage?.setup;
      if (!setup || typeof setup !== "object" || Array.isArray(setup)) { fail("invalid_setup"); return; }
      const requestedModel = typeof setup.model === "string" ? setup.model : "";
      if (!/^models\/gemini-[A-Za-z0-9._-]{1,120}$/.test(requestedModel)) { fail("invalid_model"); return; }
      if (modelOverride.trim()) {
        const forced = modelOverride.trim().startsWith("models/") ? modelOverride.trim() : `models/${modelOverride.trim()}`;
        if (!/^models\/gemini-[A-Za-z0-9._-]{1,120}$/.test(forced)) { fail("invalid_server_model"); return; }
        setup.model = forced;
      }
      setupSeen = true;
      upstream = new WebSocket(makeUpstreamUrl(), { perMessageDeflate: false, handshakeTimeout: 20_000, maxPayload: 2 * 1024 * 1024 });
      upstream.on("open", () => {
        if (ended) return;
        upstream.send(JSON.stringify(setupMessage), (error) => {
          if (error) fail("Gemini setup could not be sent");
        });
      });
      upstream.on("message", (data, isBinary) => {
        if (ended) return;
        lastActivityAt = Date.now();
        if (isBinary) {
          client.send(data, { binary: true }, (error) => { if (error) closeSession(1011, "client_send_failed"); });
          return;
        }
        const text = data.toString("utf8");
        try {
          const parsed = JSON.parse(text);
          if (parsed.setupComplete) setupComplete = true;
        } catch {
          fail("invalid_gemini_response");
          return;
        }
        client.send(text, (error) => { if (error) closeSession(1011, "client_send_failed"); });
      });
      upstream.on("error", () => fail("Gemini upstream connection failed", "UNAVAILABLE"));
      upstream.on("close", () => {
        if (!ended && client.readyState === WebSocket.OPEN) closeSession(1011, "gemini_upstream_closed");
      });
    }

    client.on("message", (data, isBinary) => {
      if (ended) return;
      lastActivityAt = Date.now();
      if (isBinary) {
        if (!setupSeen || !setupComplete || !upstream || upstream.readyState !== WebSocket.OPEN) {
          fail("audio_before_setup_complete");
          return;
        }
        if (data.length < 1 || data.length > MAX_OPUS_PACKET_BYTES) { fail("invalid_opus_packet_size"); return; }
        try {
          const decoded = Buffer.from(decoder.decode(data));
          const pcm16k = pcm8kTo16k(decoded);
          const input = {
            realtimeInput: {
              audio: {
                mimeType: "audio/pcm;rate=16000",
                data: pcm16k.toString("base64"),
              },
            },
          };
          upstream.send(JSON.stringify(input), (error) => { if (error) fail("Gemini audio send failed", "UNAVAILABLE"); });
        } catch {
          fail("invalid_opus_audio_frame");
        }
        return;
      }

      if (data.length > MAX_CONTROL_BYTES) { fail("control_message_too_large", "RESOURCE_EXHAUSTED"); return; }
      let message;
      try { message = JSON.parse(data.toString("utf8")); }
      catch { fail("invalid_control_json"); return; }
      if (message?.setup) {
        if (setupSeen) { fail("duplicate_setup"); return; }
        startGemini(message);
        return;
      }
      if (!setupSeen || !setupComplete || !upstream || upstream.readyState !== WebSocket.OPEN) {
        fail("control_before_setup_complete");
        return;
      }
      const allowed = message?.clientContent || (message?.realtimeInput && message.realtimeInput.audioStreamEnd === true);
      if (!allowed || message.realtimeInput?.audio) { fail("unsupported_control_message"); return; }
      upstream.send(JSON.stringify(message), (error) => { if (error) fail("Gemini control send failed", "UNAVAILABLE"); });
    });

    client.on("close", () => closeSession(1000, "client_closed"));
    client.on("error", () => closeSession(1011, "client_socket_error"));
    const idleCheck = setInterval(() => {
      if (Date.now() - lastActivityAt > 120_000) closeSession(1001, "idle_timeout");
    }, 30_000);
    idleCheck.unref?.();
  });

  return { close: () => wss.close() };
}
