import { randomUUID } from "node:crypto";

export const AI_ENGINES = Object.freeze(["voicx_gemini", "dograh"]);
export const TELEPHONY_PROVIDERS = Object.freeze(["android_sim", "cloudonix", "sip_trunk"]);
export const EVENT_PROVIDERS = Object.freeze(["voicx", "dograh", "cloudonix", "android_sim", "sip_trunk"]);
const TERMINAL = new Set(["completed", "busy", "no_answer", "canceled", "failed"]);
const MAX_EVENTS = 20_000;
const MAX_SESSIONS = 20_000;
const SAFE_ID = /^[a-zA-Z0-9._:-]{1,128}$/;

export function ensureTelephonyState(state) {
  state.telephony ||= {};
  state.telephony.sessions ||= [];
  state.telephony.events ||= [];
  state.telephony.eventKeys ||= [];
  state.telephony.idempotency ||= {};
  state.telephony.routes ||= { agents: {}, campaigns: {} };
  state.telephony.routes.agents ||= {};
  state.telephony.routes.campaigns ||= {};
  return state.telephony;
}

export function normalizeCallStatus(provider, rawStatus) {
  const key = String(rawStatus || "").trim().toLowerCase().replace(/[\s_]+/g, "-");
  const common = {
    queued: "queued", initiated: "initiating", initiating: "initiating", dialing: "initiating",
    ringing: "ringing", connecting: "connecting", answered: "active", active: "active",
    connected: "active", "in-progress": "active", inprogress: "active",
    ended: "completed", completed: "completed", complete: "completed", hangup: "completed",
    busy: "busy", "no-answer": "no_answer", noanswer: "no_answer", "no-answer-timeout": "no_answer",
    canceled: "canceled", cancelled: "canceled", rejected: "failed", failed: "failed", error: "failed"
  };
  // Unknown provider states are retained in the event record, never guessed as success.
  return common[key] || "unknown";
}

function externalConfigId(value, envValue) {
  if (Number.isSafeInteger(value) && value > 0) return value;
  const parsed = Number(envValue || 0);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
}

export function resolveRouting(state, { agentId = null, campaignId = null, aiEngine, telephonyProvider,
  dograhWorkflowUuid, telephonyConfigurationId, fromPhoneNumberId } = {}) {
  const telephony = ensureTelephonyState(state);
  const campaign = campaignId ? telephony.routes.campaigns[campaignId] : null;
  const agent = agentId ? telephony.routes.agents[agentId] : null;
  const workflow = agent?.dograhWorkflowUuid || campaign?.dograhWorkflowUuid || process.env.DOGRAH_WORKFLOW_UUID || null;
  return {
    aiEngine: aiEngine || agent?.aiEngine || campaign?.aiEngine || "voicx_gemini",
    telephonyProvider: telephonyProvider || agent?.telephonyProvider || campaign?.telephonyProvider || "android_sim",
    dograhWorkflowUuid: dograhWorkflowUuid || workflow,
    telephonyConfigurationId: externalConfigId(telephonyConfigurationId ?? agent?.telephonyConfigurationId ?? campaign?.telephonyConfigurationId,
      process.env.DOGRAH_TELEPHONY_CONFIGURATION_ID),
    fromPhoneNumberId: externalConfigId(fromPhoneNumberId ?? agent?.fromPhoneNumberId ?? campaign?.fromPhoneNumberId,
      process.env.DOGRAH_FROM_PHONE_NUMBER_ID)
  };
}

export function createCallSession(state, input, { idempotencyKey = null, now = new Date() } = {}) {
  const telephony = ensureTelephonyState(state);
  const route = resolveRouting(state, input);
  const stableInput = {
    direction: input.direction,
    contactId: input.contactId || null,
    agentId: input.agentId || null,
    campaignId: input.campaignId || null,
    aiEngine: route.aiEngine,
    telephonyProvider: route.telephonyProvider,
    dograhWorkflowUuid: route.dograhWorkflowUuid,
    telephonyConfigurationId: route.telephonyConfigurationId,
    fromPhoneNumberId: route.fromPhoneNumberId
  };
  if (idempotencyKey) {
    const existingId = telephony.idempotency[idempotencyKey];
    if (existingId) {
      const existing = telephony.sessions.find(session => session.voicxCallId === existingId);
      if (!existing) return { error: "idempotency_record_inconsistent" };
      const same = Object.keys(stableInput).every(key => (existing[key] ?? null) === (stableInput[key] ?? null));
      return same ? { session: existing, deduplicated: true } : { error: "idempotency_key_conflict" };
    }
  }
  const timestamp = now.toISOString();
  const session = {
    voicxCallId: randomUUID(),
    ...stableInput,
    status: "queued",
    dispatchState: "not_started",
    providerReferences: {},
    createdAt: timestamp,
    updatedAt: timestamp,
    connectedAt: null,
    endedAt: null,
    durationSeconds: null,
    lastProviderEventAt: null,
    ...(idempotencyKey ? { idempotencyKey } : {})
  };
  telephony.sessions.push(session);
  if (telephony.sessions.length > MAX_SESSIONS) telephony.sessions.splice(0, telephony.sessions.length - MAX_SESSIONS);
  if (idempotencyKey) telephony.idempotency[idempotencyKey] = session.voicxCallId;
  return { session, deduplicated: false };
}

export function addProviderReference(session, provider, externalId) {
  if (!EVENT_PROVIDERS.includes(provider) || typeof externalId !== "string" || !SAFE_ID.test(externalId))
    return { error: "invalid_provider_reference" };
  const current = session.providerReferences[provider];
  if (current && current !== externalId) return { error: "provider_reference_conflict" };
  session.providerReferences[provider] = externalId;
  session.updatedAt = new Date().toISOString();
  return { session };
}

export function applyCallEvent(state, session, input, { now = new Date() } = {}) {
  const telephony = ensureTelephonyState(state);
  const { provider, eventId, status: rawStatus, occurredAt, externalCallId = null, detail = null } = input;
  if (!EVENT_PROVIDERS.includes(provider) || typeof eventId !== "string" || !SAFE_ID.test(eventId))
    return { error: "invalid_provider_event_identity" };
  if (typeof rawStatus !== "string" || !rawStatus.trim() || rawStatus.length > 80)
    return { error: "invalid_provider_status" };
  const occurredMs = Date.parse(occurredAt);
  if (!Number.isFinite(occurredMs)) return { error: "invalid_occurred_at" };
  if (externalCallId != null && (typeof externalCallId !== "string" || !SAFE_ID.test(externalCallId)))
    return { error: "invalid_external_call_id" };
  if (detail != null && (typeof detail !== "string" || detail.length > 500)) return { error: "invalid_event_detail" };
  if (externalCallId && session.providerReferences[provider] && session.providerReferences[provider] !== externalCallId)
    return { error: "provider_reference_conflict" };

  const key = `${provider}:${eventId}`;
  const normalized = normalizeCallStatus(provider, rawStatus);
  const occurredIso = new Date(occurredMs).toISOString();
  const duplicate = telephony.events.find(event => event.providerEventKey === key);
  if (duplicate) {
    const same = duplicate.voicxCallId === session.voicxCallId && duplicate.providerStatus === rawStatus &&
      duplicate.occurredAt === occurredIso && duplicate.externalCallId === externalCallId;
    return same ? { event: duplicate, session, deduplicated: true } : { error: "provider_event_id_conflict" };
  }

  const event = {
    id: randomUUID(), providerEventKey: key, provider, eventId,
    voicxCallId: session.voicxCallId, providerStatus: rawStatus,
    normalizedStatus: normalized, occurredAt: occurredIso,
    receivedAt: now.toISOString(), externalCallId, ...(detail ? { detail } : {})
  };
  telephony.events.push(event);
  telephony.eventKeys.push(key);
  if (telephony.events.length > MAX_EVENTS) telephony.events.splice(0, telephony.events.length - MAX_EVENTS);
  if (telephony.eventKeys.length > MAX_EVENTS) telephony.eventKeys.splice(0, telephony.eventKeys.length - MAX_EVENTS);

  if (externalCallId) addProviderReference(session, provider, externalCallId);
  const previousMs = session.lastProviderEventAt ? Date.parse(session.lastProviderEventAt) : -Infinity;
  const outOfOrder = occurredMs < previousMs;
  const canChange = !outOfOrder && normalized !== "unknown" && !TERMINAL.has(session.status);
  if (canChange) {
    session.status = normalized;
    session.lastProviderEventAt = occurredIso;
    session.updatedAt = now.toISOString();
    if (normalized === "active" && !session.connectedAt) session.connectedAt = occurredIso;
    if (TERMINAL.has(normalized)) {
      session.endedAt = occurredIso;
      session.durationSeconds = session.connectedAt
        ? Math.max(0, Math.floor((occurredMs - Date.parse(session.connectedAt)) / 1000)) : null;
    }
  }
  return { event, session, deduplicated: false, outOfOrder, statusChanged: canChange };
}

export function isKnownAiEngine(value) { return AI_ENGINES.includes(value); }
export function isKnownTelephonyProvider(value) { return TELEPHONY_PROVIDERS.includes(value); }
export function isSafeRoutingId(value) { return typeof value === "string" && SAFE_ID.test(value); }
export function isValidDograhWorkflowId(value) { return typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value); }
