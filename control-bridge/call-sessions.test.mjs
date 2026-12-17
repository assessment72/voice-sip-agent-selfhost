import test from "node:test";
import assert from "node:assert/strict";
import { applyCallEvent, createCallSession, ensureTelephonyState, resolveRouting } from "./call-sessions.mjs";

const fixed = value => new Date(value);

test("AI engine and telephony provider are chosen independently and snapshotted per session", () => {
  const state = {};
  ensureTelephonyState(state);
  state.telephony.routes.campaigns.campaignA = { aiEngine: "dograh", telephonyProvider: "cloudonix" };
  state.telephony.routes.agents.agentA = { aiEngine: "voicx_gemini", telephonyProvider: "android_sim",
    dograhWorkflowUuid: "550e8400-e29b-41d4-a716-446655440000", telephonyConfigurationId: 7365 };
  const campaignRoute = resolveRouting(state, { campaignId: "campaignA" });
  assert.equal(campaignRoute.aiEngine, "dograh");
  assert.equal(campaignRoute.telephonyProvider, "cloudonix");
  assert.equal(campaignRoute.dograhWorkflowUuid, null);
  const agentRoute = resolveRouting(state, { campaignId: "campaignA", agentId: "agentA" });
  assert.equal(agentRoute.aiEngine, "voicx_gemini");
  assert.equal(agentRoute.telephonyProvider, "android_sim");
  assert.equal(agentRoute.dograhWorkflowUuid, "550e8400-e29b-41d4-a716-446655440000");
  assert.equal(agentRoute.telephonyConfigurationId, 7365);
  const result = createCallSession(state, { direction: "outbound", campaignId: "campaignA" }, { now: fixed("2026-12-17T10:00:00Z") });
  assert.equal(result.session.aiEngine, "dograh");
  assert.equal(result.session.telephonyProvider, "cloudonix");
  assert.equal(result.session.dograhWorkflowUuid, null);
  state.telephony.routes.campaigns.campaignA.aiEngine = "voicx_gemini";
  assert.equal(result.session.aiEngine, "dograh", "active session routing does not mutate with later policy changes");
});

test("idempotent session creation reuses identical request and rejects conflicting selection", () => {
  const state = {};
  const input = { direction: "outbound", contactId: "contact-1", aiEngine: "dograh", telephonyProvider: "cloudonix" };
  const first = createCallSession(state, input, { idempotencyKey: "outbound-1", now: fixed("2026-12-17T10:00:00Z") });
  const replay = createCallSession(state, input, { idempotencyKey: "outbound-1", now: fixed("2026-12-17T10:01:00Z") });
  const conflict = createCallSession(state, { ...input, telephonyProvider: "android_sim" }, { idempotencyKey: "outbound-1" });
  assert.equal(replay.deduplicated, true);
  assert.equal(replay.session.voicxCallId, first.session.voicxCallId);
  assert.equal(conflict.error, "idempotency_key_conflict");
});

test("Dograh states normalize, exact duplicate events deduplicate, and conflicting duplicates reject", () => {
  const state = {};
  const { session } = createCallSession(state, { direction: "outbound", aiEngine: "dograh", telephonyProvider: "cloudonix" });
  const base = { provider: "dograh", eventId: "run-1-ringing", status: "ringing", occurredAt: "2026-12-17T10:00:01Z", externalCallId: "run-1" };
  const first = applyCallEvent(state, session, base, { now: fixed("2026-12-17T10:00:02Z") });
  const replay = applyCallEvent(state, session, base, { now: fixed("2026-12-17T10:00:03Z") });
  const conflict = applyCallEvent(state, session, { ...base, status: "failed" });
  assert.equal(first.session.status, "ringing");
  assert.equal(first.session.providerReferences.dograh, "run-1");
  assert.equal(replay.deduplicated, true);
  assert.equal(conflict.error, "provider_event_id_conflict");
  assert.equal(state.telephony.events.length, 1);
});

test("late nonterminal event is stored without reopening a completed session", () => {
  const state = {};
  const { session } = createCallSession(state, { direction: "inbound" });
  applyCallEvent(state, session, { provider: "cloudonix", eventId: "e1", status: "in-progress", occurredAt: "2026-12-17T10:00:10Z" });
  applyCallEvent(state, session, { provider: "cloudonix", eventId: "e2", status: "completed", occurredAt: "2026-12-17T10:00:40Z" });
  const late = applyCallEvent(state, session, { provider: "cloudonix", eventId: "e3", status: "ringing", occurredAt: "2026-12-17T10:00:05Z" });
  assert.equal(session.status, "completed");
  assert.equal(session.durationSeconds, 30);
  assert.equal(late.outOfOrder, true);
  assert.equal(state.telephony.events.length, 3);
});

test("unknown provider states are retained but never guessed as active or completed", () => {
  const state = {};
  const { session } = createCallSession(state, { direction: "inbound" });
  const result = applyCallEvent(state, session, { provider: "cloudonix", eventId: "opaque-1", status: "vendor-new-state", occurredAt: "2026-12-17T10:00:00Z" });
  assert.equal(result.event.normalizedStatus, "unknown");
  assert.equal(session.status, "queued");
});
