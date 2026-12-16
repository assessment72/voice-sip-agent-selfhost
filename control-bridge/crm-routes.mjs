import { timingSafeEqual } from "node:crypto";
import { buildPerformanceMetrics, resolvePeriod } from "./analytics.mjs";

const collections = ["contacts", "filters", "outbox", "calls", "automations", "publications", "tasks", "reports", "campaigns", "templates"];

function ensure(state) {
  state.crm ||= {};
  for (const name of collections) state.crm[name] ||= [];
}
function fail(res, status, error) {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
  res.end(JSON.stringify({ error }));
}
function ok(res, status, value) {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
  res.end(JSON.stringify(value));
}
function id() { return crypto.randomUUID(); }
function cleanString(value, max = 500) { return typeof value === "string" ? value.trim().slice(0, max) : ""; }
function validConsent(value) {
  return value == null || (typeof value === "object" && !Array.isArray(value) &&
    Object.entries(value).every(([key, granted]) => ["sms", "whatsapp", "call", "email"].includes(key) && typeof granted === "boolean"));
}
function phoneKey(value) {
  let digits = cleanString(value, 40).replace(/\D/g, "");
  if (digits.startsWith("00")) digits = digits.slice(2);
  if (digits.startsWith("967")) return digits;
  if (digits.length === 9 && digits.startsWith("7")) return "967" + digits;
  if (digits.length === 10 && digits.startsWith("07")) return "967" + digits.slice(1);
  return digits;
}
function validPhone(value) { return typeof value === "string" && /^\d{7,20}$/.test(phoneKey(value)); }
function validEmail(value) {
  return value == null || value === "" || (typeof value === "string" && value.length <= 254 && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value));
}
function validateContactInput(value) {
  if (!value || typeof value !== "object" || Array.isArray(value)) return "contact_must_be_object";
  const limits = { name: 160, phone: 40, email: 254, jobTitle: 160, company: 200,
    professionalEmail: 254, previousCallSummary: 4000, nextSendAt: 64, notes: 4000 };
  for (const [field, max] of Object.entries(limits)) {
    if (value[field] === undefined || value[field] === null) continue;
    if (typeof value[field] !== "string" || value[field].length > max) return `invalid_contact_${field}`;
  }
  if (Object.hasOwn(value, "name") && !cleanString(value.name, 160)) return "invalid_contact_name";
  if (Object.hasOwn(value, "phone") && !validPhone(value.phone)) return "invalid_contact_phone";
  if (value.email != null && !validEmail(value.email)) return "invalid_contact_email";
  if (value.professionalEmail != null && !validEmail(value.professionalEmail)) return "invalid_contact_professional_email";
  if (value.nextSendAt && Number.isNaN(Date.parse(value.nextSendAt))) return "invalid_contact_next_send_at";
  if (value.tags !== undefined && (!Array.isArray(value.tags) || value.tags.length > 100 ||
      value.tags.some(tag => typeof tag !== "string" || tag.length > 50))) return "invalid_contact_tags";
  for (const field of ["optedOut", "doNotContact"]) {
    if (value[field] !== undefined && typeof value[field] !== "boolean") return `invalid_contact_${field}`;
  }
  if (value.consent !== undefined && !validConsent(value.consent)) return "invalid_contact_consent";
  if (value.previousMessages !== undefined && (!Array.isArray(value.previousMessages) || value.previousMessages.length > 100 ||
      value.previousMessages.some(message => !message || typeof message !== "object" || Array.isArray(message))))
    return "invalid_contact_message_history";
  return null;
}
function pageFrom(url, max = 200) {
  const rawLimit = url.searchParams.get("limit");
  const rawOffset = url.searchParams.get("offset");
  if ((rawLimit != null && !/^\d+$/.test(rawLimit)) || (rawOffset != null && !/^\d+$/.test(rawOffset))) return null;
  const limit = rawLimit == null ? 100 : Number(rawLimit);
  const offset = rawOffset == null ? 0 : Number(rawOffset);
  if (!Number.isSafeInteger(limit) || limit < 1 || limit > max || !Number.isSafeInteger(offset) || offset < 0) return null;
  return { limit, offset };
}
function sameSecret(a, b) {
  const left = Buffer.from(typeof a === "string" ? a : "");
  const right = Buffer.from(typeof b === "string" ? b : "");
  return left.length > 0 && left.length === right.length && timingSafeEqual(left, right);
}
function maskPhone(value) {
  const digits = phoneKey(value);
  return digits.length > 4 ? `…${digits.slice(-4)}` : "[redacted]";
}
function contactListItem(contact) {
  const { previousMessages, previousCallSummary, notes, ...summary } = contact;
  return summary;
}

export async function handleCrmRoute(req, res, url, ctx) {
  const p = url.pathname;
  if (!p.startsWith("/api/v1/crm/")) return false;
  const webhookRoute = req.method === "POST" && /^\/api\/v1\/crm\/webhooks\/(sms|whatsapp)$/.test(p);
  if (!webhookRoute && !ctx.authAdmin(req)) { fail(res, 401, "unauthorized"); return true; }
  ensure(ctx.state);
  const crm = ctx.state.crm;
  const parts = p.split("/").filter(Boolean).slice(3);
  const resource = parts[0] || "";
  const itemId = parts[1] || "";
  const action = parts[2] || "";
  const b = ["POST", "PUT", "PATCH"].includes(req.method) ? await ctx.body(req) : {};
  if (["POST", "PUT", "PATCH"].includes(req.method) && (!b || typeof b !== "object" || Array.isArray(b))) {
    fail(res, 400, "request_body_must_be_object"); return true;
  }

  // This route must precede generic task-id lookup so /tasks/today is not
  // interpreted as a task whose id is literally "today".
  if (resource === "tasks" && itemId === "today" && req.method === "GET") {
    const today = new Date().toISOString().slice(0, 10);
    return ok(res, 200, { tasks: crm.tasks.filter(x => String(x.dueAt || "").slice(0, 10) === today && !["done", "cancelled"].includes(x.status)) }), true;
  }

  if (resource === "contacts" && itemId && action === "messages" && req.method === "GET") {
    const contact = crm.contacts.find(x => x.id === itemId);
    if (!contact) return fail(res, 404, "contact_not_found"), true;
    const page = pageFrom(url, 100);
    if (!page) return fail(res, 400, "invalid_pagination"), true;
    const messages = Array.isArray(contact.previousMessages) ? contact.previousMessages : [];
    return ok(res, 200, { messages: messages.slice(page.offset, page.offset + page.limit),
      pagination: { total: messages.length, ...page } }), true;
  }

  if (resource === "contacts" && itemId && action === "call-summary" && req.method === "PATCH") {
    const contact = crm.contacts.find(x => x.id === itemId);
    if (!contact) return fail(res, 404, "contact_not_found"), true;
    if (b.summary != null && (typeof b.summary !== "string" || b.summary.length > 4000)) return fail(res, 400, "invalid_summary"), true;
    if (b.lastCallAt != null && (typeof b.lastCallAt !== "string" || Number.isNaN(Date.parse(b.lastCallAt)))) return fail(res, 400, "invalid_last_call_at"), true;
    contact.previousCallSummary = cleanString(b.summary, 4000);
    contact.lastCallAt = b.lastCallAt || new Date().toISOString();
    contact.updatedAt = new Date().toISOString();
    await ctx.save();
    return ok(res, 200, { contact }), true;
  }

  const specs = {
    contacts: ["contacts", ["name","phone","email","jobTitle","company","professionalEmail","previousMessages","previousCallSummary","nextSendAt","tags","notes","optedOut","doNotContact","consent"]],
    filters: ["filters", ["name","description","rules","enabled"]],
    tasks: ["tasks", ["title","description","dueAt","status","priority","contactId","channel"]],
    automations: ["automations", ["name","channel","trigger","enabled","config","replyPolicy"]],
    publications: ["publications", ["channel","title","description","content","url","scheduledAt","status","externalId"]],
    reports: ["reports", ["periodStart","periodEnd","summary","metrics","createdAt"]],
    campaigns: ["campaigns", ["name","channel","filterId","message","status","scheduledAt","createdAt","updatedAt"]],
    templates: ["templates", ["name","channel","subject","message","variables","enabled"]]
  };

  if (specs[resource] && (req.method === "GET" || req.method === "POST")) {
    const [key, fields] = specs[resource];
    if (req.method === "GET" && !itemId) {
      const page = pageFrom(url);
      if (!page) return fail(res, 400, "invalid_pagination"), true;
      const rows = crm[key].slice().reverse();
      const pageRows = rows.slice(page.offset, page.offset + page.limit);
      return ok(res, 200, { [key]: resource === "contacts" ? pageRows.map(contactListItem) : pageRows,
        pagination: { total: rows.length, ...page } }), true;
    }
    if (req.method === "GET" && itemId === "today" && resource === "tasks") {
      const today = new Date().toISOString().slice(0,10);
      return ok(res, 200, { tasks: crm.tasks.filter(x => String(x.dueAt || "").slice(0,10) === today && !["done","cancelled"].includes(x.status)) }), true;
    }
    if (req.method === "GET" && itemId) {
      const found = crm[key].find(x => x.id === itemId);
      return found ? ok(res, 200, { [resource.slice(0,-1)]: found }) : fail(res, 404, "not_found"), true;
    }
    if (req.method === "POST" && !itemId) {
      const record = { id: id(), createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() };
      for (const field of fields) if (b[field] !== undefined) record[field] = b[field];
      if (resource === "contacts" && (!cleanString(record.name, 160) || !cleanString(record.phone, 40)))
        return fail(res, 400, "contact_name_and_phone_required"), true;
      if (resource === "contacts") {
        const invalid = validateContactInput(record);
        if (invalid) return fail(res, 400, invalid), true;
        for (const field of ["name", "phone", "email", "jobTitle", "company", "professionalEmail", "previousCallSummary", "nextSendAt", "notes"])
          if (typeof record[field] === "string") record[field] = record[field].trim();
        if (Array.isArray(record.tags)) record.tags = record.tags.map(tag => tag.trim());
      }
      if (resource === "tasks" && !cleanString(record.title, 200)) return fail(res, 400, "task_title_required"), true;
      crm[key].push(record);
      ctx.audit("crm." + resource + ".created", "api-client", { recordId: record.id });
      await ctx.save();
      return ok(res, 201, { [resource.slice(0,-1)]: record }), true;
    }
  }

  if (specs[resource] && itemId && ["PATCH","DELETE"].includes(req.method)) {
    const [key, fields] = specs[resource];
    const index = crm[key].findIndex(x => x.id === itemId);
    if (index < 0) return fail(res, 404, "not_found"), true;
    if (req.method === "DELETE") crm[key].splice(index, 1);
    else {
      const previousContact = resource === "contacts" ? { ...crm.contacts[index] } : null;
      if (resource === "contacts") {
        const invalid = validateContactInput({ ...crm.contacts[index], ...b });
        if (invalid) return fail(res, 400, invalid), true;
      }
      for (const field of fields) if (b[field] !== undefined) crm[key][index][field] = b[field];
      if (resource === "contacts") {
        for (const field of ["name", "phone", "email", "jobTitle", "company", "professionalEmail", "previousCallSummary", "nextSendAt", "notes"])
          if (typeof crm.contacts[index][field] === "string") crm.contacts[index][field] = crm.contacts[index][field].trim();
        if (Array.isArray(crm.contacts[index].tags)) crm.contacts[index].tags = crm.contacts[index].tags.map(tag => tag.trim());
      }
      crm[key][index].updatedAt = new Date().toISOString();
      if (resource === "contacts") {
        const updatedContact = crm.contacts[index];
        const numberChanged = phoneKey(previousContact.phone) !== phoneKey(updatedContact.phone);
        const consentChanged = Object.hasOwn(b, "consent");
        const blocked = updatedContact.optedOut === true || updatedContact.doNotContact === true;
        for (const job of crm.outbox) {
          const sameContact = job.contactId === updatedContact.id ||
            (!job.contactId && phoneKey(job.to) === phoneKey(previousContact.phone));
          const channel = job.channel === "call" ? "call" : job.channel;
          const consentRevoked = consentChanged && updatedContact.consent?.[channel] !== true;
          const reason = blocked ? "contact_opted_out" : numberChanged ? "contact_phone_changed" : consentRevoked ? "contact_consent_revoked" : "";
          if (sameContact && job.status === "queued" && reason) {
            job.status = "cancelled";
            job.updatedAt = new Date().toISOString();
            job.error = reason;
          }
        }
      }
    }
    ctx.audit("crm." + resource + (req.method === "DELETE" ? ".deleted" : ".updated"), "api-client", { recordId: itemId });
    await ctx.save();
    return ok(res, 200, { ok: true }), true;
  }

  if (resource === "contacts" && itemId === "search" && req.method === "POST") {
    const q = cleanString(b.query, 200).toLowerCase();
    const filterId = cleanString(b.filterId, 100);
    let rows = crm.contacts;
    if (filterId) {
      const filter = crm.filters.find(x => x.id === filterId && x.enabled !== false);
      if (!filter) return fail(res, 404, "filter_not_found"), true;
      const tags = Array.isArray(filter.rules?.tags) ? filter.rules.tags : [];
      if (tags.length) rows = rows.filter(x => tags.some(t => (x.tags || []).includes(t)));
      if (filter.rules?.hasEmail) rows = rows.filter(x => x.email || x.professionalEmail);
      if (filter.rules?.hasPhone) rows = rows.filter(x => x.phone);
    }
    if (q) rows = rows.filter(x => [x.name,x.phone,x.email,x.jobTitle,x.company].some(v => String(v || "").toLowerCase().includes(q)));
    const page = pageFrom(url, 100);
    if (!page) return fail(res, 400, "invalid_pagination"), true;
    return ok(res, 200, { contacts: rows.slice(page.offset, page.offset + page.limit).map(contactListItem),
      pagination: { total: rows.length, ...page } }), true;
  }

  if (["sms","whatsapp","calls"].includes(resource) && req.method === "POST" && !itemId) {
    const channel = resource === "calls" ? "call" : resource;
    const to = cleanString(b.to || b.phone, 40);
    const contactId = cleanString(b.contactId, 100);
    if (!to && !contactId) return fail(res, 400, "recipient_required"), true;
    if (to && !validPhone(to)) return fail(res, 400, "invalid_recipient_phone"), true;
    const contact = contactId ? crm.contacts.find(x => x.id === contactId) : null;
    if (contactId && !contact) return fail(res, 404, "contact_not_found"), true;
    if (contact && to && phoneKey(to) !== phoneKey(contact.phone)) return fail(res, 409, "recipient_contact_phone_mismatch"), true;
    const recipient = to || contact?.phone || "";
    const matchingContacts = contact ? [contact] : crm.contacts.filter(x => phoneKey(x.phone) === phoneKey(recipient));
    if (matchingContacts.length > 1) return fail(res, 409, "recipient_contact_ambiguous"), true;
    const recipientContact = matchingContacts[0] || null;
    const scheduledAt = b.scheduledAt == null ? new Date().toISOString() : b.scheduledAt;
    if (typeof scheduledAt !== "string" || Number.isNaN(Date.parse(scheduledAt))) return fail(res, 400, "invalid_scheduled_at"), true;
    if (!recipientContact) return fail(res, 409, "contact_consent_record_required"), true;
    if (!validPhone(recipientContact.phone)) return fail(res, 409, "contact_phone_invalid"), true;
    if (recipientContact?.doNotContact === true || recipientContact?.optedOut === true)
      return fail(res, 409, "contact_opted_out"), true;
    if (recipientContact.consent?.[channel] !== true) return fail(res, 409, "channel_consent_required"), true;
    const content = cleanString(b.message || b.prompt, 4000);
    if (channel !== "call" && !content) return fail(res, 400, "message_required"), true;
    const idempotencyKey = cleanString(req.headers["idempotency-key"] || b.idempotencyKey, 128);
    if (idempotencyKey) {
      const existing = crm.outbox.find(x => x.idempotencyKey === idempotencyKey);
      if (existing) {
        if (existing.channel !== channel || phoneKey(existing.to) !== phoneKey(recipient) ||
            existing.contactId !== (recipientContact.id || null) || existing.content !== content ||
            (b.scheduledAt != null && existing.scheduledAt !== scheduledAt))
          return fail(res, 409, "idempotency_key_conflict"), true;
        return ok(res, 200, { job: existing, deduplicated: true,
          delivery: "queued_only_provider_not_configured" }), true;
      }
    }
    const job = { id: id(), channel, to: recipient, contactId: recipientContact?.id || null,
      content, scheduledAt,
      status: "queued", provider: "not_configured", createdAt: new Date().toISOString(),
      ...(idempotencyKey ? { idempotencyKey } : {}) };
    crm.outbox.push(job);
    if (channel === "call") crm.calls.push(job);
    if (recipientContact && channel !== "call") {
      recipientContact.previousMessages = [...(Array.isArray(recipientContact.previousMessages) ? recipientContact.previousMessages : []),
        { id: job.id, channel, direction: "outbound", message: job.content, scheduledAt, status: "queued" }].slice(-100);
      recipientContact.updatedAt = new Date().toISOString();
    }
    ctx.audit("crm." + channel + ".queued", "api-client", { jobId: job.id });
    await ctx.save();
    return ok(res, 202, { job, delivery: "queued_only_provider_not_configured" }), true;
  }

  if (resource === "outbox" && req.method === "GET")
    return ok(res, 200, { jobs: crm.outbox.slice(-300).reverse() }), true;

  if (resource === "outbox" && itemId && action === "status" && req.method === "PATCH") {
    const job = crm.outbox.find(x => x.id === itemId);
    if (!job) return fail(res, 404, "not_found"), true;
    const allowed = ["queued","sent","delivered","failed","replied","cancelled"];
    if (!allowed.includes(b.status)) return fail(res, 400, "invalid_status"), true;
    job.status = b.status; job.updatedAt = new Date().toISOString();
    if (b.providerMessageId) job.providerMessageId = cleanString(b.providerMessageId, 200);
    if (b.error) job.error = cleanString(b.error, 500);
    if (job.contactId) {
      const contact = crm.contacts.find(x => x.id === job.contactId);
      if (contact) {
        const history = Array.isArray(contact.previousMessages) ? contact.previousMessages : [];
        const entry = history.find(x => x.id === job.id);
        if (entry) entry.status = job.status;
        contact.updatedAt = new Date().toISOString();
      }
    }
    await ctx.save();
    return ok(res, 200, { job }), true;
  }

  if (resource === "webhooks" && ["sms","whatsapp"].includes(itemId) && req.method === "POST") {
    const expected = process.env.VOICX_MESSAGING_WEBHOOK_TOKEN || "";
    const supplied = req.headers["x-webhook-token"] || "";
    if (expected.length < 32 || !sameSecret(supplied, expected)) return fail(res, 401, "invalid_webhook_token"), true;
    const from = cleanString(b.from, 40);
    const message = cleanString(b.message, 4000);
    const providerMessageId = cleanString(b.messageId, 200);
    if (!validPhone(from) || !message) return fail(res, 400, "invalid_inbound_message"), true;
    if (providerMessageId) {
      const duplicate = crm.outbox.find(x => x.direction === "inbound" && x.channel === itemId && x.providerMessageId === providerMessageId);
      if (duplicate) {
        if (phoneKey(duplicate.from) !== phoneKey(from) || duplicate.message !== message)
          return fail(res, 409, "provider_message_id_conflict"), true;
        return ok(res, 200, { accepted: true, deduplicated: true, contactId: duplicate.contactId || null }), true;
      }
    }
    const incoming = { id: id(), channel: itemId, from,
      message, receivedAt: new Date().toISOString(), providerMessageId };
    crm.outbox.push({ ...incoming, direction: "inbound", status: "replied" });
    const contact = crm.contacts.find(x => phoneKey(x.phone) === phoneKey(incoming.from));
    if (contact) {
      contact.previousMessages = [...(Array.isArray(contact.previousMessages) ? contact.previousMessages : []), incoming].slice(-50);
      contact.updatedAt = new Date().toISOString();
    }
    ctx.audit("crm." + itemId + ".inbound", "provider-webhook", { from: maskPhone(incoming.from) });
    await ctx.save();
    return ok(res, 202, { accepted: true, contactId: contact?.id || null, autoReply: "requires_configured_provider_and_enabled_automation" }), true;
  }

  if (resource === "marketing" && itemId === "status" && req.method === "GET") {
    const count = channel => crm.outbox.filter(x => x.channel === channel);
    const byStatus = Object.fromEntries(["queued","sent","delivered","failed","replied","cancelled"].map(s =>
      [s, crm.outbox.filter(x => x.status === s).length]));
    return ok(res, 200, { contacts: crm.contacts.length, queued: byStatus.queued, byStatus,
      sms: count("sms").length, whatsapp: count("whatsapp").length, calls: count("call").length,
      tasksOpen: crm.tasks.filter(x => !["done","cancelled"].includes(x.status)).length,
      tasksToday: crm.tasks.filter(x => String(x.dueAt || "").slice(0,10) === new Date().toISOString().slice(0,10) && !["done","cancelled"].includes(x.status)).length,
      filters: crm.filters.length, campaigns: crm.campaigns.length, templates: crm.templates.length,
      publications: crm.publications.length, generatedAt: new Date().toISOString() }), true;
  }

  if (resource === "analytics" && itemId === "performance" && req.method === "GET") {
    const period = resolvePeriod(url.searchParams.get("periodStart") || undefined,
      url.searchParams.get("periodEnd") || undefined);
    if (!period) return fail(res, 400, "invalid_report_period"), true;
    return ok(res, 200, { metrics: buildPerformanceMetrics(ctx.state, period.periodStart, period.periodEnd) }), true;
  }

  if (resource === "dashboard" && !itemId && req.method === "GET") {
    const today = new Date().toISOString().slice(0,10);
    return ok(res, 200, {
      contacts: crm.contacts.length,
      dueToday: crm.tasks.filter(x => String(x.dueAt || "").slice(0,10) === today && !["done","cancelled"].includes(x.status)),
      upcomingSends: crm.outbox.filter(x => x.status === "queued").sort((a,b) => Date.parse(a.scheduledAt) - Date.parse(b.scheduledAt)).slice(0,100),
      recentCalls: crm.calls.slice(-50).reverse(),
      recentMessages: crm.outbox.slice(-100).reverse(),
      marketing: { queued: crm.outbox.filter(x => x.status === "queued").length, failed: crm.outbox.filter(x => x.status === "failed").length }
    }), true;
  }

  if (resource === "reports" && itemId === "generate" && req.method === "POST") {
    const period = resolvePeriod(b.periodStart, b.periodEnd);
    if (!period) return fail(res, 400, "invalid_report_period"), true;
    const { startMs: start, endMs: end, periodStart, periodEnd } = period;
    const jobs = crm.outbox.filter(x => Date.parse(x.createdAt) >= start && Date.parse(x.createdAt) <= end);
    const performance = buildPerformanceMetrics(ctx.state, periodStart, periodEnd);
    const report = { id: id(), periodStart, periodEnd,
      summary: "Marketing activity report", metrics: {
        contacts: crm.contacts.length, messagesQueued: jobs.length,
        sms: jobs.filter(x => x.channel === "sms").length,
        whatsapp: jobs.filter(x => x.channel === "whatsapp").length,
        calls: jobs.filter(x => x.channel === "call").length,
        delivered: jobs.filter(x => x.status === "delivered").length,
        failed: jobs.filter(x => x.status === "failed").length,
        replies: jobs.filter(x => x.direction === "inbound").length,
        gatewayCalls: performance.gatewayCalls
      }, createdAt: new Date().toISOString() };
    crm.reports.push(report); await ctx.save();
    return ok(res, 201, { report }), true;
  }

  if (resource === "tasks" && itemId === "today" && req.method === "GET") {
    const today = new Date().toISOString().slice(0,10);
    return ok(res, 200, { tasks: crm.tasks.filter(x => String(x.dueAt || "").slice(0,10) === today && !["done","cancelled"].includes(x.status)) }), true;
  }

  if (resource === "publications" && itemId === "haraj" && req.method === "POST") {
    const record = { id: id(), channel: "haraj", title: cleanString(b.title, 200), content: cleanString(b.content, 5000),
      scheduledAt: b.scheduledAt || null, status: "draft", delivery: "manual_review_required", createdAt: new Date().toISOString() };
    if (!record.title || !record.content) return fail(res, 400, "title_and_content_required"), true;
    crm.publications.push(record); await ctx.save();
    return ok(res, 202, { publication: record }), true;
  }
  if (resource === "publications" && itemId === "website" && req.method === "POST") {
    const record = { id: id(), channel: "website", title: cleanString(b.title, 200), content: cleanString(b.content, 10000),
      url: cleanString(b.url, 500), status: "draft", delivery: "website_cms_adapter_required", createdAt: new Date().toISOString() };
    if (!record.title || !record.content) return fail(res, 400, "title_and_content_required"), true;
    crm.publications.push(record); await ctx.save();
    return ok(res, 202, { publication: record }), true;
  }

  return fail(res, 404, "crm_route_not_found"), true;
}
