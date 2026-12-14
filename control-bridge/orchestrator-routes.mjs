import { randomUUID } from "node:crypto";
import { buildPerformanceMetrics, resolvePeriod } from "./analytics.mjs";

const AGENTS = Object.freeze({
  sales: { label: "Sales agent", actions: ["task.create", "message.queue", "call.queue"] },
  marketing: { label: "Marketing agent", actions: ["task.create", "message.queue"] },
  lead_qualification: { label: "Lead qualification agent", actions: ["task.create"] },
  follow_up: { label: "Follow-up agent", actions: ["task.create", "message.queue", "call.queue"] },
  analytics: { label: "Performance analytics agent", actions: ["report.create"] }
});

function ensure(state) {
  state.crm ||= {};
  state.crm.contacts ||= [];
  state.crm.tasks ||= [];
  state.crm.outbox ||= [];
  state.crm.calls ||= [];
  state.crm.reports ||= [];
  state.crm.orchestratorRuns ||= [];
  state.crm.events ||= [];
}
function send(res, status, value) {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
  res.end(JSON.stringify(value));
  return true;
}
function clean(value, max = 500) { return typeof value === "string" ? value.trim().slice(0, max) : ""; }
function fail(res, status, error) { return send(res, status, { error }); }
function nowIso() { return new Date().toISOString(); }

function validateProposal(agent, proposal) {
  if (!proposal || typeof proposal !== "object" || Array.isArray(proposal)) return "proposal_required";
  if (!AGENTS[agent]?.actions.includes(proposal.type)) return "agent_action_not_allowed";
  if (proposal.type === "task.create") {
    if (!clean(proposal.title, 200)) return "task_title_required";
    if (proposal.dueAt && !Number.isFinite(Date.parse(proposal.dueAt))) return "invalid_due_at";
  } else if (proposal.type === "message.queue") {
    if (!["sms", "whatsapp"].includes(proposal.channel)) return "unsupported_message_channel";
    if (!clean(proposal.body, 4000)) return "message_body_required";
    if (!clean(proposal.contactId, 100)) return "contact_required";
  } else if (proposal.type === "call.queue") {
    if (!clean(proposal.contactId, 100)) return "contact_required";
    if (!clean(proposal.brief, 1000)) return "call_brief_required";
  } else if (proposal.type === "report.create") {
    if (!clean(proposal.summary, 4000)) return "report_summary_required";
    if (proposal.summary !== undefined && typeof proposal.summary !== "string") return "invalid_report_summary";
    if (proposal.metrics !== undefined && (typeof proposal.metrics !== "object" || Array.isArray(proposal.metrics))) return "invalid_metrics";
  }
  return null;
}

function findContact(crm, proposal) {
  if (!proposal.contactId) return null;
  return crm.contacts.find(contact => contact.id === proposal.contactId) || null;
}

function policyDecision(crm, proposal) {
  const contact = findContact(crm, proposal);
  const contactBound = ["message.queue", "call.queue"].includes(proposal.type) || proposal.contactId;
  if (contactBound && !contact) return { allowed: false, reason: "contact_not_found" };
  if (contact && (contact.optedOut === true || contact.doNotContact === true))
    return { allowed: false, reason: "contact_opted_out" };
  if (proposal.type === "message.queue") {
    if (contact.consent?.[proposal.channel] !== true)
      return { allowed: false, reason: "channel_consent_required" };
  }
  if (proposal.type === "call.queue" && contact.consent?.call !== true)
    return { allowed: false, reason: "call_consent_required" };
  return { allowed: true, contact };
}

function applyApprovedProposal(state, run, proposal, contact) {
  const crm = state.crm;
  const timestamp = nowIso();
  let record;
  if (proposal.type === "task.create") {
    record = {
      id: randomUUID(), title: clean(proposal.title, 200),
      description: clean(proposal.description, 2000), dueAt: proposal.dueAt || timestamp,
      status: "pending", priority: clean(proposal.priority, 30) || "normal",
      contactId: contact?.id || null, channel: "internal", sourceRunId: run.id,
      createdAt: timestamp, updatedAt: timestamp
    };
    crm.tasks.push(record);
  } else if (proposal.type === "message.queue" || proposal.type === "call.queue") {
    const channel = proposal.type === "call.queue" ? "call" : proposal.channel;
    record = {
      id: randomUUID(), channel, to: contact.phone, contactId: contact.id,
      content: channel === "call" ? clean(proposal.brief, 1000) : clean(proposal.body, 4000),
      scheduledAt: proposal.scheduledAt || timestamp, status: "queued",
      provider: "not_configured", sourceRunId: run.id, createdAt: timestamp
    };
    if (channel !== "call" && proposal.scheduledAt && !Number.isFinite(Date.parse(proposal.scheduledAt)))
      return { error: "invalid_scheduled_at" };
    crm.outbox.push(record);
    if (channel === "call") crm.calls.push(record);
    else {
      contact.previousMessages = [...(Array.isArray(contact.previousMessages) ? contact.previousMessages : []), {
        id: record.id, channel, direction: "outbound", message: record.content,
        scheduledAt: record.scheduledAt, status: "queued"
      }].slice(-100);
      contact.updatedAt = timestamp;
    }
  } else if (proposal.type === "report.create") {
    record = {
      id: randomUUID(), summary: clean(proposal.summary, 4000),
      metrics: proposal.metrics || {}, periodStart: proposal.periodStart || null,
      periodEnd: proposal.periodEnd || null, sourceRunId: run.id,
      createdAt: timestamp
    };
    crm.reports.push(record);
  }
  const event = {
    id: randomUUID(), type: proposal.type, runId: run.id,
    recordId: record.id, status: "queued", createdAt: timestamp,
    delivery: proposal.type === "call.queue" || proposal.type === "message.queue"
      ? "queued_only_provider_not_configured" : "internal_record_created"
  };
  crm.events.push(event);
  if (crm.events.length > 5000) crm.events.splice(0, crm.events.length - 5000);
  run.status = "approved_queued";
  run.approvedAt = timestamp;
  run.recordId = record.id;
  run.eventId = event.id;
  return { record, event };
}

export async function handleOrchestratorRoute(req, res, url, ctx) {
  const path = url.pathname;
  if (!path.startsWith("/api/v1/orchestrator/")) return false;
  if (!ctx.authAdmin(req)) return fail(res, 401, "unauthorized");
  ensure(ctx.state);
  const crm = ctx.state.crm;
  const segments = path.split("/").filter(Boolean).slice(3);

  if (req.method === "GET" && segments[0] === "agents" && !segments[1]) {
    return send(res, 200, { agents: Object.entries(AGENTS).map(([id, value]) => ({ id, ...value })) });
  }
  if (req.method === "GET" && segments[0] === "runs" && !segments[1]) {
    const limit = Math.min(200, Math.max(1, Number(url.searchParams.get("limit") || 100)));
    return send(res, 200, { runs: crm.orchestratorRuns.slice(-limit).reverse() });
  }
  if (req.method === "GET" && segments[0] === "events" && !segments[1]) {
    const limit = Math.min(500, Math.max(1, Number(url.searchParams.get("limit") || 100)));
    return send(res, 200, { events: crm.events.slice(-limit).reverse() });
  }
  if (req.method === "GET" && segments[0] === "device-events" && !segments[1]) {
    const limit = Math.min(500, Math.max(1, Number(url.searchParams.get("limit") || 100)));
    const events = (ctx.state.deviceEvents || []).slice(-limit).reverse();
    return send(res, 200, { events });
  }

  if (req.method === "POST" && segments[0] === "runs" && !segments[1]) {
    const body = await ctx.body(req);
    const agent = clean(body.agent, 50);
    if (!AGENTS[agent]) return fail(res, 400, "unknown_agent");
    const goal = clean(body.goal, 1000);
    if (!goal) return fail(res, 400, "goal_required");
    let proposal = body.proposal;
    let modelSummary = "";
    if (proposal === undefined) {
      const requestedContactId = clean(body.contactId, 100);
      const contact = requestedContactId ? crm.contacts.find(item => item.id === requestedContactId) : null;
      if (requestedContactId && !contact) return fail(res, 404, "contact_not_found");
      const analyticsPeriod = agent === "analytics"
        ? resolvePeriod(body.periodStart, body.periodEnd) : null;
      if (agent === "analytics" && !analyticsPeriod) return fail(res, 400, "invalid_report_period");
      const requestContext = agent === "analytics"
        ? [clean(body.context, 2500), "Aggregated operational metrics: " + JSON.stringify(
            buildPerformanceMetrics(ctx.state, analyticsPeriod.periodStart, analyticsPeriod.periodEnd))]
          .filter(Boolean).join("\n").slice(0, 4000)
        : clean(body.context, 4000);
      const crmContext = process.env.GEMINI_AGENT_INCLUDE_CRM_CONTEXT === "true" && contact ? {
        id: contact.id, name: clean(contact.name, 120), company: clean(contact.company, 120),
        jobTitle: clean(contact.jobTitle, 120), tags: Array.isArray(contact.tags) ? contact.tags.slice(0, 20) : [],
        previousCallSummary: clean(contact.previousCallSummary, 1000), notes: clean(contact.notes, 1000),
        optedOut: contact.optedOut === true, doNotContact: contact.doNotContact === true,
        consent: contact.consent || {}
      } : (contact ? { id: contact.id, consent: contact.consent || {},
        optedOut: contact.optedOut === true, doNotContact: contact.doNotContact === true } : null);
      try {
        const generated = await ctx.generateProposal({
          agent, goal: clean(body.goal, 1000), context: requestContext, crmContext
        });
        proposal = generated.proposal;
        modelSummary = clean(generated.summary, 1000);
        if (requestedContactId && !proposal.contactId) proposal.contactId = requestedContactId;
      } catch (error) {
        const reason = String(error?.message || "");
        const status = ["gemini_agent_disabled", "gemini_agent_missing_api_key"].includes(reason) ? 503 : 502;
        return fail(res, status, status === 503 ? reason : "agent_generation_failed");
      }
    }
    const proposalError = validateProposal(agent, proposal);
    if (proposalError) return fail(res, 400, proposalError);
    const decision = policyDecision(crm, proposal);
    const run = {
      id: randomUUID(), agent, goal, contactId: clean(proposal.contactId, 100) || null,
      ...(modelSummary ? { summary: modelSummary } : {}),
      proposal, status: decision.allowed ? "awaiting_approval" : "blocked",
      policy: { allowed: decision.allowed, reason: decision.reason || "human_approval_required" },
      createdAt: nowIso()
    };
    crm.orchestratorRuns.push(run);
    if (crm.orchestratorRuns.length > 2000) crm.orchestratorRuns.splice(0, crm.orchestratorRuns.length - 2000);
    ctx.audit("orchestrator.run.created", "api-client", { runId: run.id, agent, status: run.status });
    await ctx.save();
    return send(res, 202, { run });
  }

  if (segments[0] === "runs" && segments[1] && segments[2] === "approve" && req.method === "POST") {
    const body = await ctx.body(req);
    if (body.decision !== "approve") return fail(res, 400, "explicit_approval_required");
    const run = crm.orchestratorRuns.find(item => item.id === segments[1]);
    if (!run) return fail(res, 404, "run_not_found");
    if (run.status === "approved_queued") return send(res, 200, { run, deduplicated: true });
    if (run.status !== "awaiting_approval") return fail(res, 409, "run_not_approvable");
    const decision = policyDecision(crm, run.proposal);
    if (!decision.allowed) {
      run.status = "blocked";
      run.policy = { allowed: false, reason: decision.reason };
      run.updatedAt = nowIso();
      await ctx.save();
      return send(res, 409, { error: decision.reason, run });
    }
    const applied = applyApprovedProposal(ctx.state, run, run.proposal, decision.contact);
    if (applied.error) return fail(res, 400, applied.error);
    ctx.audit("orchestrator.run.approved", "api-client", { runId: run.id, action: run.proposal.type, recordId: run.recordId });
    await ctx.save();
    return send(res, 202, { run, record: applied.record, event: applied.event, delivery: applied.event.delivery });
  }

  if (segments[0] === "runs" && segments[1] && segments[2] === "reject" && req.method === "POST") {
    const run = crm.orchestratorRuns.find(item => item.id === segments[1]);
    if (!run) return fail(res, 404, "run_not_found");
    if (run.status !== "awaiting_approval") return fail(res, 409, "run_not_rejectable");
    run.status = "rejected";
    run.rejectedAt = nowIso();
    ctx.audit("orchestrator.run.rejected", "api-client", { runId: run.id });
    await ctx.save();
    return send(res, 200, { run });
  }

  return fail(res, 404, "orchestrator_route_not_found");
}

export const orchestratorAgents = AGENTS;
export { policyDecision, validateProposal };
