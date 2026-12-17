import { spawn } from "node:child_process";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { randomBytes } from "node:crypto";
import { parseTelegramAdminIds } from "./policies.mjs";
import assert from "node:assert/strict";

const secret = () => randomBytes(32).toString("hex");
assert.deepEqual([...parseTelegramAdminIds("12345, 67890,not-a-number,")], ["12345", "67890"],
  "Telegram allowlist parser must retain numeric admin IDs and reject malformed entries");
assert.equal(parseTelegramAdminIds("").size, 0, "empty Telegram allowlist must stay disabled");
const admin = secret();
const deviceToken = secret();
const webhookToken = secret();
const dir = await mkdtemp(path.join(tmpdir(), "voicx-bridge-"));
const port = 19000 + Math.floor(Math.random() * 10000);
const child = spawn(process.execPath, [new URL("./server.mjs", import.meta.url).pathname], {
  env: { ...process.env, HOST: "127.0.0.1", PORT: String(port),
    VOICX_ADMIN_TOKEN: admin,
    VOICX_MESSAGING_WEBHOOK_TOKEN: webhookToken,
    GEMINI_AGENT_ENABLED: "false",
    VOICX_DEVICES: JSON.stringify([{ id: "test-01", name: "Test handset", token: deviceToken }]),
    VOICX_STORE: path.join(dir, "store.json") },
  stdio: "ignore"
});
const base = `http://127.0.0.1:${port}`;
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
async function request(pathname, token, options = {}) {
  return fetch(base + pathname, { ...options, headers: {
    authorization: `Bearer ${token}`, ...(options.body ? { "content-type": "application/json" } : {}),
    ...(options.headers || {})
  }});
}
try {
  let ready = false;
  for (let i = 0; i < 50; i++) {
    try { if ((await fetch(base + "/health")).ok) { ready = true; break; } } catch {}
    await wait(100);
  }
  assert.equal(ready, true, "bridge did not start");

  assert.equal((await request("/api/v1/devices", "wrong")).status, 401);
  let r = await request("/api/v1/devices/command", admin, {
    method: "POST", body: JSON.stringify({ deviceId: "test-01", type: "service.status" }),
    headers: { "idempotency-key": "smoke-1" }
  });
  assert.equal(r.status, 202);
  const { command } = await r.json();

  r = await request("/api/v1/devices/command", admin, {
    method: "POST", body: JSON.stringify({ deviceId: "test-01", type: "service.status" }),
    headers: { "idempotency-key": "smoke-1" }
  });
  assert.equal(r.status, 200, "replayed command key must reuse the original command");
  const replayedCommand = await r.json();
  assert.equal(replayedCommand.reused, true);
  assert.equal(replayedCommand.command.id, command.id);

  r = await request("/api/v1/devices/command", admin, {
    method: "POST", body: JSON.stringify({ deviceId: "test-01", type: "service.stop" }),
    headers: { "idempotency-key": "smoke-1" }
  });
  assert.equal(r.status, 409, "an idempotency key cannot be reused for a different command type");

  r = await request("/api/v1/devices/test-01/heartbeat", deviceToken, {
    method: "POST", body: JSON.stringify({ battery: 88, charging: true, serviceState: "running" })
  });
  assert.equal(r.status, 200);

  const callEvent = {
    eventId: "0193a4b7-5c2d-7e1f-8a33-123456789abc",
    callId: "0193a4b7-5c2d-7e1f-8a33-abcdefabcdef",
    status: "active", direction: "incoming", occurredAt: new Date().toISOString()
  };
  r = await request("/api/v1/devices/test-01/events", "wrong-device-token", {
    method: "POST", body: JSON.stringify(callEvent)
  });
  assert.equal(r.status, 401, "device events require the registered per-device token");

  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify({ ...callEvent, status: "connected" })
  });
  assert.equal(r.status, 400, "call event status must be one of the documented states");
  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify({ ...callEvent, direction: "sideways" })
  });
  assert.equal(r.status, 400, "call event direction must be validated");
  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify({ ...callEvent, phone: "+967700000000" })
  });
  assert.equal(r.status, 400, "personal data fields are not part of the event protocol");
  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify({ ...callEvent, occurredAt: "not-a-date" })
  });
  assert.equal(r.status, 400, "event timestamps must be parseable");

  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify(callEvent)
  });
  assert.equal(r.status, 202);
  r = await request("/api/v1/devices/test-01/events", deviceToken, {
    method: "POST", body: JSON.stringify(callEvent)
  });
  assert.equal(r.status, 200, "replayed event IDs should be acknowledged idempotently");
  assert.equal((await r.json()).deduplicated, true);
  r = await request("/api/v1/orchestrator/device-events", admin);
  assert.equal(r.status, 200);
  const storedEvents = await r.json();
  assert.equal(storedEvents.events.length, 1, "replayed call events must not be stored twice");
  assert.equal(storedEvents.events[0].status, "active");
  assert.equal("phone" in storedEvents.events[0], false);

  r = await request("/api/v1/crm/analytics/performance", admin);
  assert.equal(r.status, 200);
  const performance = await r.json();
  assert.equal(performance.metrics.gatewayCalls.callsObserved, 1);
  assert.equal(performance.metrics.gatewayCalls.activeEvents, 1);
  r = await request("/api/v1/crm/analytics/performance?periodStart=bad", admin);
  assert.equal(r.status, 400, "analytics queries reject malformed periods");

  r = await request("/api/v1/devices/test-01/commands/next", deviceToken);
  assert.equal(r.status, 200);
  const polled = await r.json();
  assert.equal(polled.commands.length, 1);
  assert.equal(polled.commands[0].id, command.id);

  r = await request(`/api/v1/devices/test-01/commands/${command.id}/result`, deviceToken, {
    method: "POST", body: JSON.stringify({ status: "succeeded", result: { serviceState: "running" } })
  });
  assert.equal(r.status, 200);

  r = await request(`/api/v1/commands/${command.id}`, admin);
  assert.equal((await r.json()).command.status, "succeeded");

  r = await request("/api/v1/devices", admin);
  const devices = await r.json();
  assert.equal(devices.devices[0].online, true);
  assert.equal(devices.devices[0].battery, 88);

  r = await request("/api/v1/devices/test-01/calls", admin, { method: "POST", body: "{}" });
  assert.equal(r.status, 501, "real call route must remain disabled");

  r = await request("/api/v1/crm/contacts", admin, {
    method: "POST", body: JSON.stringify({ name: "Bad Customer", phone: "not-a-phone" })
  });
  assert.equal(r.status, 400, "CRM contact creation must reject malformed phone numbers");
  r = await request("/api/v1/crm/contacts", admin, { method: "POST", body: "null" });
  assert.equal(r.status, 400, "CRM mutation routes must reject non-object JSON bodies");

  r = await request("/api/v1/crm/contacts", admin, {
    method: "POST", body: JSON.stringify({ name: "Test Customer", phone: "+967700000001",
      email: "customer@example.test", jobTitle: "Engineer", company: "Example Co",
      professionalEmail: "work@example.test", previousMessages: [], previousCallSummary: "Initial call",
      nextSendAt: "2026-12-01T10:00:00Z", consent: { sms: false, call: false } })
  });
  assert.equal(r.status, 201, "CRM contact creation");
  const { contact } = await r.json();
  assert.equal(contact.phone, "+967700000001");
  r = await request("/api/v1/crm/contacts?limit=1&offset=0", admin);
  assert.equal(r.status, 200);
  const contactPage = await r.json();
  assert.equal(contactPage.contacts.length, 1);
  assert.equal(contactPage.pagination.total, 1);
  assert.equal(contactPage.pagination.offset, 0);
  assert.equal("previousMessages" in contactPage.contacts[0], false, "contact lists should omit message history");
  assert.equal("notes" in contactPage.contacts[0], false, "contact lists should omit private notes");
  r = await request("/api/v1/crm/contacts?limit=invalid", admin);
  assert.equal(r.status, 400, "invalid pagination parameters must be rejected");
  r = await request("/api/v1/crm/contacts", admin, {
    method: "POST", body: JSON.stringify({ name: "Shared Number Contact", phone: "0700000001", consent: { sms: true } })
  });
  assert.equal(r.status, 201, "shared phone numbers may exist as separate customer records");
  const duplicatePhoneContact = (await r.json()).contact;
  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify({ phone: contact.phone, message: "Ambiguous recipient" })
  });
  assert.equal(r.status, 409, "direct-to-phone messages must reject ambiguous contact consent records");
  r = await request(`/api/v1/crm/contacts/${duplicatePhoneContact.id}`, admin, { method: "DELETE" });
  assert.equal(r.status, 200, "test duplicate contact can be removed");

  const inboundPayload = { from: "0700000001", message: "Inbound test", messageId: "provider-message-1" };
  r = await fetch(`${base}/api/v1/crm/webhooks/sms`, { method: "POST", headers: {
    "content-type": "application/json", "x-webhook-token": "wrong"
  }, body: JSON.stringify(inboundPayload) });
  assert.equal(r.status, 401, "provider webhooks must reject an invalid dedicated token");
  r = await fetch(`${base}/api/v1/crm/webhooks/sms`, { method: "POST", headers: {
    "content-type": "application/json", "x-webhook-token": webhookToken
  }, body: JSON.stringify(inboundPayload) });
  assert.equal(r.status, 202, "provider webhook should authenticate without an admin bearer token");
  r = await fetch(`${base}/api/v1/crm/webhooks/sms`, { method: "POST", headers: {
    "content-type": "application/json", "x-webhook-token": webhookToken
  }, body: JSON.stringify(inboundPayload) });
  assert.equal(r.status, 200, "replayed provider message IDs should be deduplicated");
  assert.equal((await r.json()).deduplicated, true);
  r = await fetch(`${base}/api/v1/crm/webhooks/sms`, { method: "POST", headers: {
    "content-type": "application/json", "x-webhook-token": webhookToken
  }, body: JSON.stringify({ ...inboundPayload, message: "Different body" }) });
  assert.equal(r.status, 409, "a provider message ID cannot be replayed with different content");
  r = await request(`/api/v1/crm/contacts/${contact.id}/messages`, admin);
  assert.equal((await r.json()).messages.length, 1, "webhook retry must not duplicate contact history");

  r = await request("/api/v1/orchestrator/agents", admin);
  assert.equal(r.status, 200, "agent registry must be available to authenticated admins");
  assert.deepEqual((await r.json()).agents.map(agent => agent.id),
    ["sales", "marketing", "lead_qualification", "follow_up", "analytics"]);

  r = await request("/api/v1/orchestrator/runs", admin, {
    method: "POST", body: JSON.stringify({ agent: "sales", goal: "Draft a follow-up", context: "No customer data" })
  });
  assert.equal(r.status, 503, "model-backed proposals stay disabled until explicitly configured");
  assert.equal((await r.json()).error, "gemini_agent_disabled");

  r = await request("/api/v1/orchestrator/runs", admin, {
    method: "POST", body: JSON.stringify({ agent: "sales", goal: "Follow up", proposal: {
      type: "message.queue", channel: "sms", contactId: contact.id, body: "Sales follow-up"
    } })
  });
  assert.equal(r.status, 202);
  const blockedRun = (await r.json()).run;
  assert.equal(blockedRun.status, "blocked", "channel consent must be checked before review");
  assert.equal(blockedRun.policy.reason, "channel_consent_required");

  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify({ contactId: contact.id, message: "No consent" })
  });
  assert.equal(r.status, 409, "legacy CRM SMS route must enforce channel consent too");
  assert.equal((await r.json()).error, "channel_consent_required");
  r = await request("/api/v1/crm/calls", admin, {
    method: "POST", body: JSON.stringify({ contactId: contact.id })
  });
  assert.equal(r.status, 409, "CRM call queue must enforce channel consent");
  assert.equal((await r.json()).error, "channel_consent_required");

  r = await request("/api/v1/crm/contacts/" + contact.id, admin, {
    method: "PATCH", body: JSON.stringify({ consent: { sms: true, call: true } })
  });
  assert.equal(r.status, 200, "structured channel consent can be recorded");
  r = await request("/api/v1/telephony/routes/campaigns/campaign-1", admin, {
    method: "PUT", body: JSON.stringify({ aiEngine: "dograh", telephonyProvider: "cloudonix",
      dograhWorkflowUuid: "550e8400-e29b-41d4-a716-446655440000", telephonyConfigurationId: 7365 })
  });
  assert.equal(r.status, 200, "campaign telephony policy can be stored independently");
  r = await request("/api/v1/telephony/routes/agents/agent-1", admin, {
    method: "PUT", body: JSON.stringify({ aiEngine: "voicx_gemini" })
  });
  assert.equal(r.status, 200, "agent policy can override the campaign AI engine only");
  r = await request("/api/v1/telephony/providers", admin);
  assert.equal(r.status, 200);
  const providerState = await r.json();
  assert.equal(providerState.callsStartedByThisApi, false, "provider capability inspection must not start a call");
  assert.equal(JSON.stringify(providerState).includes("test-only-key"), false, "provider status must not expose credentials");

  const sessionRequest = { direction: "outbound", contactId: contact.id, campaignId: "campaign-1", agentId: "agent-1" };
  r = await request("/api/v1/telephony/sessions", admin, {
    method: "POST", body: JSON.stringify(sessionRequest), headers: { "idempotency-key": "telephony-session-1" }
  });
  assert.equal(r.status, 202);
  const createdSessionResponse = await r.json();
  const callSession = createdSessionResponse.session;
  assert.equal(callSession.aiEngine, "voicx_gemini", "agent-level engine overrides the campaign engine");
  assert.equal(callSession.telephonyProvider, "cloudonix", "telephony remains independent of the AI engine");
  assert.equal(createdSessionResponse.delivery, "session_recorded_no_call_started");
  r = await request("/api/v1/telephony/sessions", admin, {
    method: "POST", body: JSON.stringify(sessionRequest), headers: { "idempotency-key": "telephony-session-1" }
  });
  assert.equal(r.status, 200, "repeated session request must be deduplicated");
  assert.equal((await r.json()).session.voicxCallId, callSession.voicxCallId);
  r = await request("/api/v1/telephony/sessions", admin, {
    method: "POST", body: JSON.stringify({ ...sessionRequest, aiEngine: "dograh" }),
    headers: { "idempotency-key": "telephony-session-1" }
  });
  assert.equal(r.status, 409, "idempotency key cannot silently change the engine selection");

  const eventBase = { provider: "cloudonix", externalCallId: "cloudonix-call-1" };
  r = await request(`/api/v1/telephony/sessions/${callSession.voicxCallId}/events`, admin, {
    method: "POST", body: JSON.stringify({ ...eventBase, eventId: "event-ring", status: "ringing", occurredAt: "2026-12-17T10:00:00Z" })
  });
  assert.equal(r.status, 202);
  r = await request(`/api/v1/telephony/sessions/${callSession.voicxCallId}/events`, admin, {
    method: "POST", body: JSON.stringify({ ...eventBase, eventId: "event-active", status: "in-progress", occurredAt: "2026-12-17T10:00:05Z" })
  });
  assert.equal(r.status, 202);
  r = await request(`/api/v1/telephony/sessions/${callSession.voicxCallId}/events`, admin, {
    method: "POST", body: JSON.stringify({ ...eventBase, eventId: "event-ended", status: "completed", occurredAt: "2026-12-17T10:00:30Z" })
  });
  assert.equal(r.status, 202);
  const finishedSession = (await r.json()).session;
  assert.equal(finishedSession.status, "completed");
  assert.equal(finishedSession.durationSeconds, 25);
  r = await request(`/api/v1/telephony/sessions/${callSession.voicxCallId}/events`, admin, {
    method: "POST", body: JSON.stringify({ ...eventBase, eventId: "event-ended", status: "completed", occurredAt: "2026-12-17T10:00:30Z" })
  });
  assert.equal(r.status, 200, "provider event retry must be idempotent");
  assert.equal((await r.json()).deduplicated, true);

  r = await request("/api/v1/telephony/sessions", admin, {
    method: "POST", body: JSON.stringify({ direction: "outbound", contactId: contact.id,
      campaignId: "campaign-1", aiEngine: "dograh", telephonyProvider: "cloudonix" })
  });
  assert.equal(r.status, 202);
  const dograhSession = (await r.json()).session;
  assert.equal(dograhSession.dograhWorkflowUuid, "550e8400-e29b-41d4-a716-446655440000");
  r = await request(`/api/v1/telephony/sessions/${dograhSession.voicxCallId}/dograh/start`, admin, {
    method: "POST", body: JSON.stringify({ confirmLiveCall: true })
  });
  assert.equal(r.status, 503, "live Dograh calls stay disabled in smoke tests even with explicit request confirmation");
  assert.equal((await r.json()).error, "live_dograh_calls_disabled");

  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify({ contactId: contact.id, to: "+967700000099", message: "Wrong recipient" })
  });
  assert.equal(r.status, 409, "contact consent must not authorize sending to a different phone number");
  r = await request("/api/v1/orchestrator/runs", admin, {
    method: "POST", body: JSON.stringify({ agent: "sales", goal: "Send approved follow-up", proposal: {
      type: "message.queue", channel: "sms", contactId: contact.id, body: "Sales follow-up"
    } })
  });
  assert.equal(r.status, 202);
  const salesRun = (await r.json()).run;
  assert.equal(salesRun.status, "awaiting_approval");

  r = await request("/api/v1/orchestrator/runs/" + salesRun.id + "/approve", admin, {
    method: "POST", body: JSON.stringify({ decision: "approve" })
  });
  assert.equal(r.status, 202, "approved agent proposal is queued, not sent directly");
  const approvedRun = await r.json();
  assert.equal(approvedRun.run.status, "approved_queued");
  assert.equal(approvedRun.delivery, "queued_only_provider_not_configured");

  r = await request("/api/v1/orchestrator/runs/" + salesRun.id + "/approve", admin, {
    method: "POST", body: JSON.stringify({ decision: "approve" })
  });
  assert.equal(r.status, 200, "repeated approval must reuse the original queue record");
  assert.equal((await r.json()).deduplicated, true);

  r = await request("/api/v1/orchestrator/events", admin);
  assert.equal(r.status, 200);
  assert.equal((await r.json()).events.length, 1, "approval should create one auditable event");

  r = await request("/api/v1/crm/contacts/search", admin, {
    method: "POST", body: JSON.stringify({ query: "Test Customer" })
  });
  assert.equal(r.status, 200);
  const contactSearch = await r.json();
  assert.equal(contactSearch.contacts.length, 1);
  assert.equal("previousMessages" in contactSearch.contacts[0], false);

  const smsRequest = { contactId: contact.id, message: "Hello", idempotencyKey: "crm-sms-smoke-1" };
  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify(smsRequest), headers: { "idempotency-key": "crm-sms-smoke-1" }
  });
  assert.equal(r.status, 202, "SMS should be queued, not falsely reported as sent");
  const sms = await r.json();
  assert.equal(sms.job.status, "queued");
  assert.equal(sms.job.provider, "not_configured");

  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify(smsRequest), headers: { "idempotency-key": "crm-sms-smoke-1" }
  });
  assert.equal(r.status, 200, "replayed idempotency key must return the original job");
  const duplicateSms = await r.json();
  assert.equal(duplicateSms.deduplicated, true);
  assert.equal(duplicateSms.job.id, sms.job.id);
  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify({ ...smsRequest, message: "Changed content" }),
    headers: { "idempotency-key": "crm-sms-smoke-1" }
  });
  assert.equal(r.status, 409, "an idempotency key cannot silently accept different message content");

  r = await request("/api/v1/crm/contacts/" + contact.id, admin, {
    method: "PATCH", body: JSON.stringify({ consent: { sms: false, call: true } })
  });
  assert.equal(r.status, 200, "channel consent can be revoked");
  r = await request("/api/v1/crm/outbox", admin);
  const outboxAfterConsentRevocation = await r.json();
  assert.equal(outboxAfterConsentRevocation.jobs.find(job => job.id === sms.job.id).status, "cancelled",
    "queued messages must be cancelled when channel consent is revoked");

  r = await request("/api/v1/crm/contacts/" + contact.id, admin, {
    method: "PATCH", body: JSON.stringify({ consent: { sms: true, call: true } })
  });
  assert.equal(r.status, 200, "consent can be explicitly restored");
  const optOutRequest = { contactId: contact.id, message: "Second message", idempotencyKey: "crm-sms-smoke-2" };
  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify(optOutRequest), headers: { "idempotency-key": "crm-sms-smoke-2" }
  });
  assert.equal(r.status, 202);
  const optOutSms = await r.json();

  r = await request("/api/v1/crm/contacts/" + contact.id, admin, {
    method: "PATCH", body: JSON.stringify({ optedOut: true })
  });
  assert.equal(r.status, 200, "contact opt-out update");

  r = await request("/api/v1/crm/outbox", admin);
  assert.equal(r.status, 200, "outbox query after opt-out");
  const outboxAfterOptOut = await r.json();
  assert.equal(outboxAfterOptOut.jobs.find(job => job.id === optOutSms.job.id).status, "cancelled",
    "queued messages for an opted-out contact must be cancelled");

  r = await request("/api/v1/crm/sms", admin, {
    method: "POST", body: JSON.stringify({ phone: contact.phone, message: "Do not send" })
  });
  assert.equal(r.status, 409, "direct-phone sends must respect a matching CRM opt-out");

  r = await request("/api/v1/crm/tasks", admin, {
    method: "POST", body: JSON.stringify({ title: "Follow up", dueAt: new Date().toISOString(), status: "open" })
  });
  assert.equal(r.status, 201, "daily task creation");

  r = await request("/api/v1/crm/tasks/today", admin);
  assert.equal(r.status, 200);
  assert.equal((await r.json()).tasks.length, 1);

  r = await request("/api/v1/crm/marketing/status", admin);
  assert.equal(r.status, 200);
  const marketing = await r.json();
  assert.equal(marketing.contacts, 1);
  assert.equal(marketing.sms, 4, "SMS totals include the inbound message and outbound queue records");

  r = await request("/api/v1/crm/contacts/" + contact.id + "/messages", admin);
  assert.equal(r.status, 200, "contact message history route");
  assert.ok(Array.isArray((await r.json()).messages));

  r = await request("/api/v1/crm/campaigns", admin, {
    method: "POST", body: JSON.stringify({ name: "Winter follow-up", channel: "sms", message: "Hello {{name}}", status: "draft" })
  });
  assert.equal(r.status, 201, "campaign creation");

  r = await request("/api/v1/crm/templates", admin, {
    method: "POST", body: JSON.stringify({ name: "Welcome", channel: "whatsapp", message: "Welcome {{name}}", enabled: true })
  });
  assert.equal(r.status, 201, "message template creation");

  r = await request("/api/v1/crm/dashboard", admin);
  assert.equal(r.status, 200, "marketing dashboard");
  const dashboard = await r.json();
  assert.equal(dashboard.contacts, 1);
  assert.ok(Array.isArray(dashboard.dueToday));

  r = await request("/api/v1/crm/reports/generate", admin, {
    method: "POST", body: JSON.stringify({ periodStart: new Date(Date.now() - 86400000).toISOString(), periodEnd: new Date(Date.now() + 1000).toISOString() })
  });
  assert.equal(r.status, 201, "marketing report generation");
  const report = (await r.json()).report;
  assert.ok(report.metrics);
  assert.equal(report.metrics.gatewayCalls.callsObserved, 1,
    "saved CRM reports should include gateway call activity in the selected period");

  r = await request("/api/v1/crm/publications/haraj", admin, {
    method: "POST", body: JSON.stringify({ title: "Listing", content: "Draft content" })
  });
  assert.equal(r.status, 202, "Haraj publishing must remain draft/manual review");

  // Concurrent writes must not collide on a shared .tmp file or lose CRM records.
  const concurrentContacts = await Promise.all(Array.from({ length: 16 }, (_, index) =>
    request("/api/v1/crm/contacts", admin, {
      method: "POST",
      body: JSON.stringify({ name: "Concurrent " + index, phone: "+9677000001" + String(index).padStart(2, "0") })
    })
  ));
  assert.ok(concurrentContacts.every(response => response.status === 201),
    "all concurrent CRM writes should complete successfully");
  r = await request("/api/v1/crm/contacts?limit=200", admin);
  assert.equal(r.status, 200);
  const concurrentSnapshot = await r.json();
  assert.equal(concurrentSnapshot.contacts.length, 17,
    "the original contact and every concurrent contact must remain in the persisted snapshot");

  console.log("Voicx bridge smoke test passed");
} finally {
  child.kill("SIGTERM");
  await rm(dir, { recursive: true, force: true });
}
