import assert from "node:assert/strict";
import http from "node:http";
import { once } from "node:events";
import test from "node:test";
import OpusScript from "opusscript";
import { WebSocket, WebSocketServer } from "ws";
import { attachGeminiLiveRelay } from "./gemini-live-relay.mjs";

const DEVICE_ID = "relay-test-01";
const DEVICE_TOKEN = "t".repeat(48);
const MODEL = "models/gemini-2.5-flash-native-audio-preview-12-2025";

async function listen(server) {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  return server.address().port;
}

function waitUntil(predicate, timeoutMs = 2_000) {
  const deadline = Date.now() + timeoutMs;
  return new Promise((resolve, reject) => {
    const check = () => {
      if (predicate()) return resolve();
      if (Date.now() >= deadline) return reject(new Error("condition timed out"));
      setTimeout(check, 5).unref?.();
    };
    check();
  });
}

function nextJson(socket, timeoutMs = 2_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => finish(new Error("WebSocket JSON message timed out")), timeoutMs);
    const onMessage = (data, isBinary) => {
      if (isBinary) return;
      try { finish(null, JSON.parse(data.toString("utf8"))); }
      catch (error) { finish(error); }
    };
    const onClose = () => finish(new Error("WebSocket closed before the expected message"));
    function finish(error, value) {
      clearTimeout(timer);
      socket.off("message", onMessage);
      socket.off("close", onClose);
      if (error) reject(error); else resolve(value);
    }
    socket.on("message", onMessage);
    socket.once("close", onClose);
  });
}

async function makeHarness(t) {
  const upstreamHttp = http.createServer();
  const upstreamWss = new WebSocketServer({ server: upstreamHttp });
  const upstreamMessages = [];
  const upstreamClients = new Set();
  upstreamWss.on("connection", (socket) => {
    upstreamClients.add(socket);
    socket.on("close", () => upstreamClients.delete(socket));
    socket.on("message", (data, isBinary) => {
      if (isBinary) return;
      const message = JSON.parse(data.toString("utf8"));
      upstreamMessages.push(message);
      if (message.setup) socket.send(JSON.stringify({ setupComplete: {} }));
    });
  });
  const upstreamPort = await listen(upstreamHttp);

  const appServer = http.createServer();
  const clientSockets = new Set();
  let activeSessions = 0;
  const relay = attachGeminiLiveRelay(appServer, {
    apiKey: "test-only-gemini-key",
    upstreamUrl: `ws://127.0.0.1:${upstreamPort}`,
    authenticateDevice: (request, deviceId) =>
      deviceId === DEVICE_ID && request.headers.authorization === `Bearer ${DEVICE_TOKEN}`,
    onSession: (_session, delta) => { activeSessions += delta; },
  });
  const appPort = await listen(appServer);
  const wsUrl = `ws://127.0.0.1:${appPort}/api/v1/devices/${DEVICE_ID}/gemini/live`;

  t.after(async () => {
    for (const socket of clientSockets) socket.terminate();
    for (const socket of upstreamClients) socket.terminate();
    relay.close();
    await new Promise((resolve) => upstreamWss.close(resolve));
    await Promise.all([appServer, upstreamHttp].map((server) =>
      new Promise((resolve) => server.close(resolve))));
  });

  function connect(token = DEVICE_TOKEN) {
    const socket = new WebSocket(wsUrl, { headers: { authorization: `Bearer ${token}` } });
    clientSockets.add(socket);
    socket.on("close", () => clientSockets.delete(socket));
    return socket;
  }

  async function openReady() {
    const socket = connect();
    await once(socket, "open");
    const readyMessage = nextJson(socket);
    socket.send(JSON.stringify({ setup: { model: MODEL, generationConfig: { responseModalities: ["AUDIO"] } } }));
    const ready = await readyMessage;
    assert.ok(ready.setupComplete, "fake Gemini upstream should acknowledge setup");
    return socket;
  }

  return { connect, openReady, upstreamMessages, activeSessions: () => activeSessions };
}

test("rejects a WebSocket upgrade without the registered device token", async (t) => {
  const h = await makeHarness(t);
  const socket = h.connect("wrong-token");
  const [error] = await once(socket, "error");
  assert.match(error.message, /401/);
});

test("forwards the setup message and returns Gemini setupComplete", async (t) => {
  const h = await makeHarness(t);
  const socket = await h.openReady();
  await waitUntil(() => h.upstreamMessages.some((message) => message.setup));
  assert.equal(h.upstreamMessages.find((message) => message.setup).setup.model, MODEL);
  socket.close();
});

test("decodes one valid 8 kHz Opus frame and forwards 16 kHz PCM to Gemini", async (t) => {
  const h = await makeHarness(t);
  const socket = await h.openReady();
  const encoder = new OpusScript(8_000, 1, OpusScript.Application.VOIP);
  try {
    encoder.setBitrate(12_000);
    const pcm = new Int16Array(160);
    for (let index = 0; index < pcm.length; index++) pcm[index] = Math.round(Math.sin(index / 7) * 3_000);
    const packet = encoder.encode(pcm, 160);
    socket.send(packet, { binary: true });
    await waitUntil(() => h.upstreamMessages.some((message) => message.realtimeInput?.audio));
    const audio = h.upstreamMessages.find((message) => message.realtimeInput?.audio).realtimeInput.audio;
    assert.equal(audio.mimeType, "audio/pcm;rate=16000");
    assert.equal(Buffer.from(audio.data, "base64").length, 640, "20 ms mono PCM at 16 kHz is 640 bytes");
  } finally {
    encoder.delete();
    socket.close();
  }
});

test("rejects unsupported control messages", async (t) => {
  const h = await makeHarness(t);
  const socket = await h.openReady();
  const failure = nextJson(socket);
  socket.send(JSON.stringify({ unsupportedControl: true }));
  const message = await failure;
  assert.equal(message.error?.message, "unsupported_control_message");
});

test("releases session state when the handset closes the WebSocket", async (t) => {
  const h = await makeHarness(t);
  const socket = h.connect();
  await once(socket, "open");
  await waitUntil(() => h.activeSessions() === 1);
  socket.close();
  await waitUntil(() => h.activeSessions() === 0);
  assert.equal(h.activeSessions(), 0);
});
