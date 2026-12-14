import test from "node:test";
import assert from "node:assert/strict";
import { handleOrchestratorRoute } from "./orchestrator-routes.mjs";

async function invoke(body, generateProposal) {
  let status;
  let output;
  const res = {
    writeHead(code) { status = code; },
    end(value) { output = JSON.parse(value); }
  };
  const state = { crm: { contacts: [{
    id: "contact-1", name: "Private Customer", company: "Example Ltd",
    jobTitle: "Buyer", notes: "Sensitive note", tags: ["priority"],
    previousCallSummary: "Wants a price quote", consent: { sms: true },
    optedOut: false, doNotContact: false
  }] } };
  const handled = await handleOrchestratorRoute(
    { method: "POST" }, res, new URL("http://localhost/api/v1/orchestrator/runs"), {
      state, authAdmin: () => true, body: async () => body, save: async () => {},
      audit: () => {}, generateProposal
    }
  );
  assert.equal(handled, true);
  return { status, output };
}

test("generated proposals pass through policy validation with minimal CRM context by default", async () => {
  const old = process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT;
  delete process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT;
  try {
    let received;
    const { status, output } = await invoke({
      agent: "sales", goal: "  Draft the next step  ", context: "  Ask for missing terms  ", contactId: "contact-1"
    }, async input => {
      received = input;
      return { summary: "Create an internal task", proposal: { type: "task.create", title: "Verify pricing" } };
    });
    assert.equal(received.goal, "Draft the next step");
    assert.equal(received.context, "Ask for missing terms");
    assert.deepEqual(received.crmContext, {
      id: "contact-1", consent: { sms: true }, optedOut: false, doNotContact: false
    });
    assert.equal(status, 202);
    assert.equal(output.run.status, "awaiting_approval");
    assert.equal(output.run.contactId, "contact-1");
    assert.equal(output.run.summary, "Create an internal task");
  } finally {
    if (old === undefined) delete process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT;
    else process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT = old;
  }
});

test("expanded CRM context is sent only after the explicit environment opt-in", async () => {
  const old = process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT;
  process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT = "true";
  try {
    let received;
    const { status, output } = await invoke({ agent: "sales", goal: "Draft a task", contactId: "contact-1" }, async input => {
      received = input;
      return { summary: "Create a task", proposal: { type: "task.create", title: "Confirm quote details" } };
    });
    assert.equal(status, 202);
    assert.equal(received.crmContext.name, "Private Customer");
    assert.equal(received.crmContext.notes, "Sensitive note");
    assert.equal(output.run.status, "awaiting_approval");
  } finally {
    if (old === undefined) delete process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT;
    else process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT = old;
  }
});

test("invalid generated actions are rejected before they can become reviewable runs", async () => {
  const { status, output } = await invoke({ agent: "analytics", goal: "Draft a message" }, async () => ({
    summary: "Invalid for analytics", proposal: { type: "message.queue", channel: "sms", contactId: "contact-1", body: "Hi" }
  }));
  assert.equal(status, 400);
  assert.equal(output.error, "agent_action_not_allowed");
});

test("analytics generation receives aggregate performance metrics without contact identifiers", async () => {
  let received;
  const { status, output } = await invoke({ agent: "analytics", goal: "Summarize performance" }, async input => {
    received = input;
    return { summary: "Review the performance figures", proposal: { type: "report.create", summary: "Review performance" } };
  });
  assert.equal(status, 202);
  assert.match(received.context, /Aggregated operational metrics:/);
  const aggregateText = received.context.split("Aggregated operational metrics: ")[1];
  const aggregate = JSON.parse(aggregateText);
  assert.equal(aggregate.contactsTotal, 1);
  assert.equal(aggregate.gatewayCalls.callsObserved, 0);
  assert.equal("phone" in aggregate, false);
  assert.equal(output.run.status, "awaiting_approval");
});
