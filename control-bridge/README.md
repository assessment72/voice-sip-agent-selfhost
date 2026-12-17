# Voicx Control Bridge (API v1)

A small local control-plane service for up to 20 Android gateway devices. It uses Node.js built-ins only and stores state in a local JSON file. It does not replace or modify the SIP engine.

## Requirements

- Node.js 20+
- A dedicated always-on local host
- Private network access from Android devices and API clients

## Start

Generate long random secrets (at least 32 characters each), then configure:

```bash
export VOICX_ADMIN_TOKEN='replace-with-a-long-random-admin-secret'
export VOICX_DEVICES='[{"id":"phone-01","name":"HONOR MTN-NX1","token":"replace-with-a-different-long-device-secret"}]'
# Bind to loopback for local-only use; for handset access, bind to the host's private LAN/VPN IP.
export HOST='127.0.0.1'
export PORT='8787'
export VOICX_STORE='./data/voicx-store.json'
export TELEGRAM_BOT_TOKEN='token-from-botfather'
export TELEGRAM_ADMIN_IDS='123456789'
node server.mjs
```

For a second device, add another object with a unique id and unique token. Never commit real tokens. Android devices cannot reach a loopback-bound listener on the bridge host: for handset access, set `HOST` to the host's private LAN or VPN interface address and restrict the port with the host firewall. Do not expose it directly to the public internet. Use a private VPN/overlay for remote administration.

## Admin API

Send `Authorization: Bearer $VOICX_ADMIN_TOKEN`.

- `GET /health` — liveness (no secrets)
- `GET /api/v1/devices` — configured devices and last-seen telemetry
- `POST /api/v1/devices/command` — queue an allow-listed command
- `GET /api/v1/commands/{commandId}` — inspect command state
- `GET /api/v1/audit` — recent audit events
- `GET /api/v1/orchestrator/device-events` — inspect metadata-only gateway call-state events
- `GET /api/v1/telephony/providers` — report configured adapters and explicit capability limits
- `GET/PUT /api/v1/telephony/routes/{agents|campaigns}/{id}` — save independent AI-engine and telephony-provider policy
- `GET/POST /api/v1/telephony/sessions` — inspect sessions or create a Voicx call record without starting a call
- `GET /api/v1/telephony/sessions/{voicxCallId}` — inspect a session and its external provider references
- `POST /api/v1/telephony/sessions/{voicxCallId}/events` — append a normalized, deduplicated provider event (admin-authenticated)
- `POST /api/v1/telephony/sessions/{voicxCallId}/dograh/start` — Dograh outbound adapter; disabled unless explicitly enabled in the server environment and confirmed in the request

The session record assigns a stable `voicxCallId` and snapshots `aiEngine` independently from `telephonyProvider`. Supported selections in this slice are `voicx_gemini` / `dograh` and `android_sim` / `cloudonix` / `sip_trunk`. Existing Gemini and Android gateway behavior is not replaced. Direct Cloudonix SIP and direct SIP trunk adapters remain unimplemented and are reported as unavailable.

For outbound sessions, the API checks that a CRM contact exists, has call consent, and is not opted out. A call request creates a session record only; it does not place a call. The Dograh adapter uses the documented `POST /api/v1/public/agent/workflow/{workflow_uuid}` route with `X-API-Key`, then associates the returned `workflow_run_id` with the Voicx session. `GET /api/v1/workflow/{workflow_id}/runs/{run_id}` is available through the adapter for retrieval when the numeric workflow ID is known. The Dograh workflow UUID and telephony configuration ID can be set on an Agent or Campaign route, or supplied through the environment variables in `.env.example`.

Live Dograh calls require both `DOGRAH_LIVE_CALLS_ENABLED=true` in the service environment and `{"confirmLiveCall":true}` in the start request. Leave the flag disabled outside a specifically approved live test. The documented trigger API does not provide an idempotency-key contract; if its response is ambiguous after a timeout, the adapter marks the dispatch ambiguous and refuses automatic retry to avoid placing a duplicate call. This Control Bridge does not receive Dograh provider callbacks directly; event records currently enter through the authenticated admin session-event API. No unsupported Dograh callback signature or Cloudonix REST route is assumed here.

Example route and session setup:

```bash
curl -X PUT -H "Authorization: Bearer $VOICX_ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -d '{"aiEngine":"dograh","telephonyProvider":"cloudonix","dograhWorkflowUuid":"YOUR_PUBLISHED_WORKFLOW_UUID","telephonyConfigurationId":7365}' \
  http://127.0.0.1:8787/api/v1/telephony/routes/campaigns/campaign-01

curl -X POST -H "Authorization: Bearer $VOICX_ADMIN_TOKEN" -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: campaign-01-contact-123' \
  -d '{"direction":"outbound","contactId":"CRM_CONTACT_ID","campaignId":"campaign-01"}' \
  http://127.0.0.1:8787/api/v1/telephony/sessions
```

The environment `.env.example` contains variable names only. Store `DOGRAH_API_KEY` in a private secret manager or process environment. Never place real credentials in the source tree, API responses, audit events, or Android app configuration.

Example:

```bash
curl -H "Authorization: Bearer $VOICX_ADMIN_TOKEN" http://127.0.0.1:8787/api/v1/devices
curl -X POST http://127.0.0.1:8787/api/v1/devices/command \
  -H "Authorization: Bearer $VOICX_ADMIN_TOKEN" \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: service-status-phone-01-001' \
  -d '{"deviceId":"phone-01","type":"service.status"}'
```

Allowed command types in this first slice: `service.status`, `service.start`, and
`service.stop`. Audio controls remain disabled until a separately reviewed adapter is implemented. Commands expire after 60 seconds. Delivery is
at-least-once; clients should use the command UUID to deduplicate. Idempotency keys
prevent duplicate admin submissions for the same device.

## Android device protocol

Device requests use that device's own bearer token.

- `POST /api/v1/devices/{deviceId}/heartbeat` with JSON such as
  `{"battery":87,"charging":true,"serviceState":"running","appVersion":"0.2.0"}`
- `GET /api/v1/devices/{deviceId}/commands/next` to receive queued commands
- `POST /api/v1/devices/{deviceId}/commands/{commandId}/result` with
  `{"status":"succeeded","result":{"serviceState":"running"}}` or
  `{"status":"failed","error":"permission_denied"}`
- `POST /api/v1/devices/{deviceId}/events` with a call-state event such as
  `{"eventId":"0193a4b7-5c2d-7e1f-8a33-123456789abc","callId":"0193a4b7-5c2d-7e1f-8a33-abcdefabcdef","status":"active","direction":"incoming","occurredAt":"2026-12-14T01:30:00Z"}`

The Android source includes an opt-in `ControlBridgeClient` with authenticated heartbeat, command polling, result reporting, and gateway-owned call-state events. Event payloads contain only UUIDs, call direction, state, and timestamps; they exclude phone numbers, call audio, transcripts, and message content. The bridge associates each event with its configured device ID, so records are pseudonymous rather than fully anonymous. Events are accepted only with the device's bearer token, and repeated `eventId` values are deduplicated. The Android endpoint emits events only for calls owned by `CellularEndpoint`; manually placed or unrelated calls are excluded. Failed sends retry the same event ID while the service runs, using an in-memory queue capped at 1,000 events. Process termination before delivery can lose pending events. The device token is encrypted using Android Keystore. `GatewayService` reports heartbeat every 30 seconds and polls the local command queue every 8 seconds while its persistent foreground host is running. The approved command adapter supports only `service.status`, `service.start`, and `service.stop`; start/stop change the phone's SIP/call-takeover switch, while the foreground control host remains alive so it can be started again. Event reporting does not initiate or terminate calls, and the bridge does not change audio settings remotely.

### Optional Gemini Live Opus relay

The Android app can optionally send caller audio through this bridge before it reaches Gemini Live. Direct phone-to-Gemini remains the default. The relay authenticates the WebSocket upgrade against the registered device token, decodes Opus on the bridge host, converts the caller audio to mono PCM16LE at 16 kHz, and forwards it to Gemini Live. Gemini's response is forwarded back to the phone unchanged. Only the caller-to-Gemini direction is Opus-compressed; this does not reduce response-audio traffic.

Set `GEMINI_API_KEY` in the bridge process environment or its private secrets manager. The key is used only by the bridge and is never sent by the Android app. The phone's Gemini key field can be left blank while relay mode is enabled; doing so disables only the separate post-call audio-file analysis, not live calls. `GEMINI_LIVE_MODEL` is optional; when set, it overrides the model selected in the app and must name a model available for Live API use. Leave it blank to honor the app's model selection. Never commit a real key. For a local process, copy the variables from `.env.example` into the process environment; this server does not read `.env` files itself. Docker deployments should pass secrets as environment variables or use the host's secret manager.

Install the pinned dependencies and run the service from `control-bridge/`:

```bash
npm ci
npm test
```

For handset use, configure the app's **Voicx Control API** section with the bridge's HTTPS base URL, the matching device ID, and that device's token; save these settings. Then enable **Compress audio through Opus relay** in the Gemini settings and save. The bridge's built-in listener is plain HTTP, so put it behind a private HTTPS reverse proxy or VPN TLS endpoint. The proxy must preserve WebSocket upgrades and forward this exact path:

```text
WSS /api/v1/devices/{deviceId}/gemini/live
Authorization: Bearer <device-token>
```

The application sends one binary WebSocket message per raw mono Opus packet, encoded at 8 kHz with a 20 ms frame duration. Packets over 1,500 bytes are rejected. The initial Gemini setup JSON and subsequent control messages have a 64 KiB limit. Binary audio is accepted only after Gemini confirms setup completion. The relay decodes each frame, linearly upsamples it to PCM16LE/16 kHz, and sends it as Gemini `realtimeInput.audio`; Gemini response messages are relayed without audio transcoding. A disconnect or 120 seconds without traffic releases the relay session. This custom WebSocket framing is not RTP and does not add retransmission or forward-error correction.

Do not expose the bridge directly to the public internet. Restrict TLS access to a private VPN/overlay or an appropriately protected reverse proxy. Rotate the device token on both the server and phone if it is exposed.

### Telegram bot control

Set `TELEGRAM_BOT_TOKEN` to the token created with BotFather and `TELEGRAM_ADMIN_IDS` to the numeric Telegram user IDs allowed to control the system. The bot accepts private chats from allowlisted IDs only; groups and all other users are ignored. The Node bridge is the only process that polls `getUpdates` for this bot token—do not run a second copy of the bridge with the same token.

Commands:

- `/devices` — list all configured phones and their last reported online state.
- `/status phone-01` — queue a status request for one phone.
- `/start_device phone-01` — ask for a one-time confirmation, then enable that phone's gateway takeover.
- `/stop_device phone-01` — ask for a one-time confirmation, then disable that phone's gateway takeover.

Start/stop confirmations expire after 60 seconds and can be used once. Results are sent back to the same private Telegram chat after the phone reports completion. Bot credentials stay on the local bridge host; they are never placed in the APK.

The bridge's built-in listener is plain HTTP. Android requires HTTPS for its bridge URL, so put it behind a private HTTPS endpoint. A local always-on computer can use Tailscale Serve or another private VPN/reverse proxy for TLS termination; no VPS is required. The host must remain powered and connected, and each phone must be able to reach that private HTTPS address. Do not expose the bridge directly to the public internet.

Heartbeat freshness window is 90 seconds. Device credentials are independent and can
be revoked by removing/replacing that device's configured token and restarting the
bridge. Each handset is configured independently in the Android app.

## Deliberate safety limits

- No endpoint starts a real SIP call. The call route returns HTTP 501 until the
  outbound SIP path is implemented and validated on the target handset.
- No SIP listener, call audio, SMS content, or SIP credentials are exposed by this API.
- The Android agent executes only the three allow-listed service status/start/stop commands. It does not accept arbitrary shell commands, initiate SIP calls, or alter audio settings.
- The bridge has no internet-facing authentication proxy or TLS termination. Put it
  behind a private VPN/overlay or a separately configured HTTPS reverse proxy.

## Smoke test

Run the end-to-end local API smoke test with Node.js 20+: `npm test` (or `node smoke-test.mjs`). It checks admin/device authentication, heartbeat telemetry, command queue delivery/result reporting, and confirms that outbound SIP call requests remain disabled (HTTP 501). The Telegram poller stays disabled in tests unless a bot token and admin allowlist are supplied.

## Persistence

State is atomically written to a local JSON file with restrictive file permissions.
Back up this file securely. It contains device telemetry, command metadata, and audit
records; it does not contain bearer tokens.

## CRM and marketing API (admin authenticated)

All CRM routes except provider webhooks use `Authorization: Bearer $VOICX_ADMIN_TOKEN`. Inbound provider webhooks use `x-webhook-token: $VOICX_MESSAGING_WEBHOOK_TOKEN` instead; configure a secret with at least 32 characters. Data is stored in the bridge's existing persistent JSON store under `crm`.

| Route | Purpose |
|---|---|
| `GET/POST /api/v1/crm/contacts` | List/create contacts |
| `GET /api/v1/crm/contacts/:id/messages` | Read message history for a contact |
| `PATCH /api/v1/crm/contacts/:id/call-summary` | Save the previous-call summary and timestamp |
| `GET/PATCH/DELETE /api/v1/crm/contacts/:id` | Read/update/delete a contact |
| `POST /api/v1/crm/contacts/search` | Search contacts; optional `filterId` |
| `GET/POST /api/v1/crm/filters` | Manage reusable audience filters |
| `GET/POST /api/v1/crm/campaigns` | Save and list marketing campaigns |
| `GET/POST /api/v1/crm/templates` | Save and list reusable SMS/WhatsApp templates |
| `GET /api/v1/crm/dashboard` | Today's tasks, upcoming sends, recent calls and messages |
| `GET/POST /api/v1/crm/tasks`, `GET /api/v1/crm/tasks/today` | Daily follow-up tasks |
| `POST /api/v1/crm/sms` | Queue an SMS |
| `POST /api/v1/crm/whatsapp` | Queue a WhatsApp message |
| `POST /api/v1/crm/calls` | Queue a call request |
| `GET /api/v1/crm/outbox`, `PATCH /api/v1/crm/outbox/:id/status` | Inspect/update delivery jobs |
| `GET/POST /api/v1/crm/automations` | Store persistent automation and reply policies |
| `POST /api/v1/crm/webhooks/sms` and `/api/v1/crm/webhooks/whatsapp` | Receive provider delivery/inbound events |
| `POST /api/v1/crm/publications/haraj` | Save a Haraj listing draft for manual publishing |
| `POST /api/v1/crm/publications/website` | Save a website publication draft |
| `GET /api/v1/crm/marketing/status` | Marketing activity summary |
| `GET /api/v1/crm/analytics/performance` | Aggregate CRM and gateway call metrics for a period |
| `GET/POST /api/v1/crm/reports`, `POST /api/v1/crm/reports/generate` | Store and generate period reports, including gateway-call metrics |

`GET /api/v1/crm/analytics/performance` accepts optional ISO-8601 `periodStart` and `periodEnd` query parameters; both default to the last seven days, and periods longer than 366 days are rejected. It returns aggregate counts for call direction and observed states, calls ending with or without an observed active state, connected-call duration where both timestamps exist, tasks, and outbox statuses. The endpoint returns no contact rows or phone numbers. It does not infer why a call ended or whether a message was truly delivered. The analytics agent receives this aggregate when Gemini generates a report proposal.

Contact lists and contact search accept `limit` and `offset`. The default limit is 100; the maximum is 200 for ordinary resource lists and 100 for message history and contact search. Responses include `pagination.total`, `pagination.limit`, and `pagination.offset`. Invalid values are rejected with HTTP 400. Contact creation and updates validate phone numbers, email addresses, consent values, tags, and opt-out flags. When an outbound request specifies both `contactId` and a destination number, the number must match that contact's stored phone after normalization. Reusing an idempotency key with a different recipient, contact, message, or explicitly supplied schedule is rejected with HTTP 409.

Contact list and search items omit `notes`, `previousCallSummary`, and `previousMessages`. Use `GET /api/v1/crm/contacts/:id` for a single authorized contact record and the paginated `/messages` route for its history.

Contact fields include name, phone, personal/professional email, job title, company, previous messages, previous-call summary, tags, notes, and next-send time. Contact opt-out flags (`optedOut` / `doNotContact`) block new outbound SMS/WhatsApp queue requests. The dashboard exposes upcoming queued sends, today's open tasks, recent calls and message activity. Reports aggregate queued, delivered, failed and reply counts for a requested period and include gateway-call metadata when available.

**Delivery and publishing safety:** SMS, WhatsApp, and call endpoints currently create persistent queued jobs only. They do not contact a carrier, WhatsApp Business provider, or SIP endpoint until a provider adapter and credentials are configured. Webhooks are authenticated independently using `x-webhook-token`; they require a configured `VOICX_MESSAGING_WEBHOOK_TOKEN` of at least 32 characters and accept inbound `from`, `message`, and optional provider `messageId` fields. Repeated provider message IDs for the same channel are acknowledged without duplicating message history. The webhook stores inbound messages; automatic replies require a configured provider adapter and an explicitly enabled automation policy. Haraj and website routes create drafts only; no automated login or publishing is performed. This avoids claiming a message was sent or an advert was published when it was not.

## Agent Orchestrator API (first implementation slice)

All routes require the admin bearer token. The bridge persists agent runs, approval decisions, CRM records, and events in the same atomic JSON store. The agent registry is `GET /api/v1/orchestrator/agents`; supported keys are `sales`, `marketing`, `lead_qualification`, `follow_up`, and `analytics`.

`POST /api/v1/orchestrator/runs` accepts a structured proposal produced by the caller, or generates one with Gemini when `proposal` is omitted. Generated proposals are validated and recorded as `awaiting_approval` or `blocked`; external actions still require explicit human approval. Example with a caller-supplied proposal:

```json
{
  "agent": "sales",
  "goal": "Prepare a customer follow-up",
  "proposal": {
    "type": "message.queue",
    "channel": "sms",
    "contactId": "CRM_CONTACT_ID",
    "body": "مرحباً، هل ترغب في معرفة تفاصيل العرض؟"
  }
}
```

`POST /api/v1/orchestrator/runs/{runId}/approve` with `{"decision":"approve"}` rechecks contact status and channel consent immediately before creating the CRM task, report, or outbox record. `POST /api/v1/orchestrator/runs/{runId}/reject` records a rejection. Repeated approval returns the existing record and does not enqueue a duplicate. Use `GET /api/v1/orchestrator/runs` and `GET /api/v1/orchestrator/events` to inspect outcomes.

Contacts may carry a `consent` object with explicit boolean keys such as `{"sms":true,"whatsapp":false,"call":true}`. SMS/WhatsApp and call proposals are blocked unless the matching channel consent is true; `optedOut` and `doNotContact` always block them. Consent records must reflect the actual customer permission and its lawful basis.

### Gemini proposal generation

Gemini generation is disabled unless explicitly enabled. Set `GEMINI_AGENT_ENABLED=true` and provide the bridge's `GEMINI_API_KEY`; `GEMINI_AGENT_MODEL` selects the model and defaults to `gemini-3.8-flash`. `GEMINI_AGENT_INCLUDE_CRM_CONTEXT` defaults to `false`. When false, the model receives the request goal/context and only minimal CRM data needed for the selected contact's consent and opt-out checks. Set it to `true` only when the additional contact name, company, job title, tags, previous-call summary, and notes may be sent to Google. Never put customer secrets or real API keys in goal/context, and never commit the Gemini key. The bridge does not load `.env` files automatically.

```bash
export GEMINI_API_KEY='your-private-Gemini-key'
export GEMINI_AGENT_ENABLED='true'
export GEMINI_AGENT_MODEL='gemini-3.8-flash'
export GEMINI_AGENT_INCLUDE_CRM_CONTEXT='false'
```

The bridge sends the goal/context and permitted CRM fields to Google's Gemini API to produce schema-constrained JSON. Google's [Gemini 3.8 Flash model page](https://ai.google.dev/gemini-api/docs/models/gemini-3.8-flash) says Free Tier submissions may be used to improve Google products; the page says Paid Tier submissions are not. Do not send customer data using Free Tier unless your organization's privacy rules permit it. Review Google's current terms before enabling the feature. Gemini output is a proposal only; the API still validates the action, checks consent, and waits for human approval. Approval only queues CRM records. SMS/WhatsApp and call jobs remain `provider: not_configured`; this implementation does not deliver messages, execute call jobs, or activate the outbound SIP route, which remains HTTP 501.
