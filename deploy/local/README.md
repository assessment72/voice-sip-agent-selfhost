# Voicx local self-hosted stack

This deployment adds infrastructure alongside the existing Android SIP gateway.
It does not replace the Android app, its built-in SIP registrar, its call-audio
capture path, or its existing Control Bridge API.

## Included services

- LiveKit Server (self-hosted SFU/signaling).
- LiveKit SIP as a separate SIP service.
- Redis on loopback for LiveKit coordination.
- The repository's existing `control-bridge/Dockerfile` and persistent JSON store.
- Optional Ollama local LLM endpoint (profile `local-ai`).

## Not implemented by this deployment

The repository baseline is an Android SIP gateway plus a Node.js Control Bridge.
It does not contain a production LiveKit Agents worker or a completed adapter that
moves an active Android gateway call into a LiveKit room. This Compose stack does
not create that missing call bridge. It also does not include local speech
recognition (STT), text-to-speech (TTS), VAD, or a tested 10-call AI pipeline.
Those require separate adapters and load tests before production use.

## SIP topology: both paths

1. Existing Android gateway: use the phone's LAN address and UDP port `5062`.
   Keep the built-in registrar/server mode enabled in the Android app.
2. LiveKit SIP: the server listens on UDP/TCP `5060` and RTP UDP
   `10000-20000` on the Linux host.
3. These are independent SIP endpoints. Do not point the Android gateway at
   LiveKit or change its PBX fields until a dedicated SIP interop test proves
   registration, call setup, two-way RTP, DTMF, hangup, and recovery.

The Android phone and Linux server are separate hosts, so their SIP listeners
do not collide. If they are ever placed on the same host/network namespace, use
distinct signaling ports and carefully separated RTP ranges.

## Requirements

- 64-bit Ubuntu Server 24.04 LTS (or another supported Linux distribution).
- Docker Engine and Docker Compose v2.
- Stable wired LAN connection preferred.
- No public domain or public IP is required for the first LAN-only test.
- For remote access, use a private VPN/overlay and configure TLS. Do not expose
  the Control Bridge or Redis directly to the public Internet.

LiveKit uses host networking so UDP media ports are not hidden behind Docker
bridge NAT. LiveKit Server and SIP share the host network namespace. Redis is
also host-networked but binds only to 127.0.0.1.

## First start

From this directory:

```bash
cp .env.example .env
# Edit .env and replace every REPLACE_* value with a different strong secret.
docker compose config
docker compose up -d --build
docker compose ps
docker compose logs -f livekit livekit-sip control-bridge
```

Generate secrets on the server, for example:

```bash
openssl rand -hex 32
```

Use different random values for LiveKit, Redis, the admin token, and the Android
device token. Never commit `.env`.

The LiveKit YAML is rendered from `livekit.yaml.template` by the one-shot
`config-init` service. If credentials change, recreate the config and services:

```bash
docker compose up -d --force-recreate config-init
docker compose up -d --force-recreate livekit livekit-sip
```

## Optional local LLM

Start Ollama:

```bash
docker compose --profile local-ai up -d ollama
docker compose exec ollama ollama pull qwen3:8b
```

The model name is an example, not a performance guarantee. Select a model and
quantization only after measuring Arabic/Yemeni/Saudi response quality and
tokens-per-second on the target GPU. Ollama is bound to localhost and should
not be exposed publicly.

For production multi-call inference, benchmark Ollama against a GPU inference
server such as vLLM or llama.cpp server. Local STT and TTS must be deployed as
separate services and connected through a LiveKit Agents worker; they are not
silently substituted by this Compose file.

## Network and ports

| Port | Protocol | Purpose |
|---|---|---|
| 5060 | UDP/TCP | LiveKit SIP signaling |
| 10000-20000 | UDP | LiveKit SIP RTP media |
| 7880 | TCP | LiveKit API/WebSocket (LAN/VPN only in this baseline) |
| 7881 | TCP | LiveKit WebRTC fallback |
| 50000-60000 | UDP | LiveKit WebRTC media |
| 6379 | TCP | Redis, loopback only |
| 8787 | TCP | Control Bridge, loopback by default |
| 11434 | TCP | Ollama, loopback only when enabled |

The Android gateway remains reachable at `PHONE_LAN_IP:5062/UDP`. Its SIP
port is configured in the app and is not changed by this deployment.

For access from outside the LAN, do not simply forward these ports to the
Internet. Configure public/NAT addresses, TLS, firewall, and TURN as
appropriate. LiveKit's advertised media address must be reachable by remote
participants; otherwise calls may connect with one-way or no audio.

## Android Control Bridge access

The existing bridge uses HTTP internally, while the Android app expects an
HTTPS base URL. Keep the published bridge port on loopback and put it behind
a private VPN HTTPS endpoint (for example, Tailscale Serve) or a trusted
reverse proxy with a certificate trusted by the Android device.

If you deliberately set `BRIDGE_BIND_IP` to the server's LAN IP, still do not
use plain HTTP from the phone. Provide HTTPS and firewall restrictions first.

## Ten-call target: staged acceptance

Do not declare ten-call capacity from container startup alone. Validate in order:

1. One SIP call on the existing Android gateway path; verify two-way audio.
2. One SIP call through LiveKit SIP; verify two-way RTP and hangup.
3. One LiveKit room with one test agent worker; measure end-to-end latency.
4. Two simultaneous calls, then five, then ten.
5. At each stage, measure CPU, RAM, GPU VRAM, packet loss, jitter, audio
   underruns, first-audio latency, and dropped frames.
6. Verify immediate greeting after media readiness, full-duplex interruption,
   bounded audio queues, and resource cleanup after hangup.

A ten-call local AI target needs a dedicated GPU inference design; CPU/RAM alone
cannot guarantee it. LiveKit's agent guidance gives 4 CPU cores and 8 GB RAM
as a starting point for an agent server, but actual capacity depends on models
and audio pipeline. Add GPU capacity based on measured concurrent STT, LLM,
and TTS throughput.

## Operations

```bash
docker compose ps
docker compose logs --tail=200 livekit
docker compose logs --tail=200 livekit-sip
docker compose logs --tail=200 control-bridge
docker compose down
```

`docker compose down` preserves named volumes. To remove persistent data as
well, use `docker compose down -v` only after taking and verifying backups.

## Rollback

The Android APK and its current configuration remain unchanged. To roll back
the added infrastructure, run `docker compose down` from this directory.
Do not uninstall or reset the Android gateway as part of rollback.
