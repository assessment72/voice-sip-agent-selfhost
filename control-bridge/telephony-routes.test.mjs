import test from "node:test";
import assert from "node:assert/strict";
import { createCallSession, ensureTelephonyState } from "./call-sessions.mjs";
import { handleTelephonyRoute } from "./telephony-routes.mjs";

function setup({ live = false, adapter } = {}) {
  const contact = { id: "contact-1", phone: "+14155550100", consent: { call: true }, optedOut: false, doNotContact: false };
  const state = { crm: { contacts: [contact] } };
  ensureTelephonyState(state);
  state.telephony.routes.agents.agent1 = { aiEngine: "dograh", telephonyProvider: "cloudonix",
    dograhWorkflowUuid: "workflow-uuid-1", telephonyConfigurationId: 7365 };
  const { session } = createCallSession(state, { direction: "outbound", contactId: contact.id, agentId: "agent1" });
  const calls = { saves: 0, audits: [] };
  const ctx = {
    state, authAdmin: () => true, body: async request => request.testBody,
    save: async () => { calls.saves++; }, audit: (...args) => calls.audits.push(args),
    dograhAdapter: adapter || { configured: true }, dograhLiveCallsEnabled: live
  };
  return { state, session, ctx, calls };
}

async function invoke(sessionId, ctx, body = { confirmLiveCall: true }) {
  let status;
  let output;
  const res = { writeHead(code) { status = code; }, end(value) { output = JSON.parse(value); } };
  const req = { method: "POST", headers: {}, testBody: body };
  const url = new URL(`http://localhost/api/v1/telephony/sessions/${sessionId}/dograh/start`);
  await handleTelephonyRoute(req, res, url, ctx);
  return { status, output };
}

test("Dograh call route stays disabled unless the service gate is enabled", async () => {
  let starts = 0;
  const { session, ctx } = setup({ adapter: { configured: true, async startOutbound() { starts++; } } });
  const result = await invoke(session.voicxCallId, ctx);
  assert.equal(result.status, 503);
  assert.equal(result.output.error, "live_dograh_calls_disabled");
  assert.equal(starts, 0);
});

test("confirmed live dispatch persists the Dograh run ID and deduplicates repeats without re-calling", async () => {
  let starts = 0;
  const adapter = { configured: true, async startOutbound(request) {
    starts++;
    assert.equal(request.workflowUuid, "workflow-uuid-1");
    assert.equal(request.phoneNumber, "+14155550100");
    assert.equal(request.initialContext.voicx_call_id, session.voicxCallId);
    return { status: "initiated", workflowRunId: 7788, workflowRunName: "Outbound" };
  }};
  const { session, ctx } = setup({ live: true, adapter });
  const first = await invoke(session.voicxCallId, ctx);
  const second = await invoke(session.voicxCallId, ctx);
  assert.equal(first.status, 202);
  assert.equal(first.output.session.providerReferences.dograh, "7788");
  assert.equal(first.output.session.dispatchState, "started");
  assert.equal(second.status, 200);
  assert.equal(second.output.deduplicated, true);
  assert.equal(starts, 1);
});

test("ambiguous Dograh dispatch result is marked and never automatically retried", async () => {
  let starts = 0;
  const adapter = { configured: true, async startOutbound() {
    starts++;
    throw Object.assign(new Error("ambiguous"), { ambiguous: true });
  }};
  const { session, ctx } = setup({ live: true, adapter });
  const first = await invoke(session.voicxCallId, ctx);
  const second = await invoke(session.voicxCallId, ctx);
  assert.equal(first.status, 502);
  assert.equal(first.output.error, "provider_response_ambiguous_manual_reconciliation_required");
  assert.equal(second.status, 409);
  assert.equal(second.output.error, "dograh_dispatch_not_retryable");
  assert.equal(session.dispatchState, "ambiguous");
  assert.equal(starts, 1);
});
