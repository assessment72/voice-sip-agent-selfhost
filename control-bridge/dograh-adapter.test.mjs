import test from "node:test";
import assert from "node:assert/strict";
import { DograhAdapter, DograhApiError } from "./dograh-adapter.mjs";

function fakeResponse(status, value) {
  return { ok: status >= 200 && status < 300, status, async text() { return JSON.stringify(value); } };
}

test("outbound trigger uses the documented workflow UUID route and X-API-Key, with no retry", async () => {
  const calls = [];
  const adapter = new DograhAdapter({ apiKey: "test-only-key", fetchImpl: async (...args) => {
    calls.push(args);
    return fakeResponse(200, { status: "initiated", workflow_run_id: 123, workflow_run_name: "Smoke" });
  }});
  const result = await adapter.startOutbound({ workflowUuid: "550e8400-e29b-41d4-a716-446655440000", phoneNumber: "+14155550100",
    initialContext: { voicx_call_id: "call-1" }, telephonyConfigurationId: 7365 });
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], "https://api.dograh.com/api/v1/public/agent/workflow/550e8400-e29b-41d4-a716-446655440000");
  assert.equal(calls[0][1].headers["X-API-Key"], "test-only-key");
  assert.deepEqual(JSON.parse(calls[0][1].body), {
    phone_number: "+14155550100", initial_context: { voicx_call_id: "call-1" }, telephony_configuration_id: 7365
  });
  assert.deepEqual(result, { status: "initiated", workflowRunId: 123, workflowRunName: "Smoke" });
});

test("a trigger network failure is marked ambiguous and is not automatically retried", async () => {
  let calls = 0;
  const adapter = new DograhAdapter({ apiKey: "test-only-key", fetchImpl: async () => { calls++; throw new Error("network down"); } });
  await assert.rejects(adapter.startOutbound({ workflowUuid: "agent-1", phoneNumber: "+14155550100" }), error => {
    assert.ok(error instanceof DograhApiError);
    assert.equal(error.ambiguous, true);
    assert.equal(error.message, "dograh_trigger_result_ambiguous_do_not_retry");
    return true;
  });
  assert.equal(calls, 1);
});

test("run retrieval uses the documented numeric workflow and run IDs", async () => {
  let request;
  const adapter = new DograhAdapter({ apiKey: "test-only-key", fetchImpl: async (...args) => {
    request = args;
    return fakeResponse(200, { id: 9, workflow_id: 7, is_completed: true, call_type: "outbound" });
  }});
  const run = await adapter.getWorkflowRun({ workflowId: 7, runId: 9 });
  assert.equal(request[0], "https://api.dograh.com/api/v1/workflow/7/runs/9");
  assert.equal(request[1].method, "GET");
  assert.equal(run.id, 9);
});

test("adapter rejects insecure production base URLs and malformed numbers before fetch", async () => {
  assert.throws(() => new DograhAdapter({ apiKey: "key", baseUrl: "http://dograh.example" }), DograhApiError);
  let calls = 0;
  const adapter = new DograhAdapter({ apiKey: "key", fetchImpl: async () => { calls++; return fakeResponse(200, {}); } });
  await assert.rejects(adapter.startOutbound({ workflowUuid: "agent-1", phoneNumber: "4155550100" }), /phone_number_must_be_e164/);
  assert.equal(calls, 0);
});
