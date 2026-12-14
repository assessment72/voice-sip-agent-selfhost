import test from "node:test";
import assert from "node:assert/strict";
import { generateAgentProposal } from "./gemini-agent.mjs";

const secret = "test-secret-never-log";
const responseFor = value => ({
  ok: true,
  json: async () => ({ candidates: [{ finishReason: "STOP", content: { parts: [{ text: JSON.stringify(value) }] } }] })
});

test("requests a schema-constrained Gemini proposal and parses the typed result", async () => {
  let sentUrl;
  let sentBody;
  const result = await generateAgentProposal({
    agent: "sales", goal: "Prepare next action", context: "Customer asked about diesel delivery.",
    apiKey: secret, model: "gemini-3.8-flash", enabled: true,
    fetchImpl: async (url, options) => {
      sentUrl = new URL(url);
      sentBody = JSON.parse(options.body);
      return responseFor({
        summary: "Create an internal follow-up task.",
        proposal: { type: "task.create", title: "Verify delivery details", description: "Ask an operator to confirm current terms." }
      });
    }
  });
  assert.equal(sentUrl.pathname, "/v1beta/models/gemini-3.8-flash:generateContent");
  assert.equal(sentUrl.searchParams.get("key"), secret);
  assert.equal(sentBody.generationConfig.responseMimeType, "application/json");
  assert.equal(sentBody.generationConfig.responseJsonSchema.properties.proposal.properties.type.enum.includes("call.queue"), true);
  assert.equal(result.proposal.type, "task.create");
  assert.equal(result.summary, "Create an internal follow-up task.");
});

test("does not contact Gemini unless explicitly enabled", async () => {
  let called = false;
  await assert.rejects(() => generateAgentProposal({
    agent: "sales", goal: "Draft something", apiKey: secret, enabled: false,
    fetchImpl: async () => { called = true; return responseFor({}); }
  }), /gemini_agent_disabled/);
  assert.equal(called, false);
});

test("does not include the API key in upstream error messages", async () => {
  await assert.rejects(() => generateAgentProposal({
    agent: "sales", goal: "Draft something", apiKey: secret, enabled: true,
    fetchImpl: async () => ({ ok: false, status: 403, text: async () => `invalid key ${secret}` })
  }), error => error.message === "gemini_agent_upstream_http_403" && !error.message.includes(secret));
});

test("rejects malformed model identifiers before making a request", async () => {
  let called = false;
  await assert.rejects(() => generateAgentProposal({
    agent: "sales", goal: "Draft something", apiKey: secret, model: "https://evil.invalid/model", enabled: true,
    fetchImpl: async () => { called = true; return responseFor({}); }
  }), /gemini_agent_invalid_model/);
  assert.equal(called, false);
});
