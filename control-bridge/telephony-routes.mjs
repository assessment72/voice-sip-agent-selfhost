import { addProviderReference, applyCallEvent, createCallSession, ensureTelephonyState,
  isKnownAiEngine, isKnownTelephonyProvider, isSafeRoutingId, isValidDograhWorkflowId, normalizeCallStatus } from "./call-sessions.mjs";

const ROUTE_KINDS = new Set(["agents", "campaigns"]);
const ROUTE_FIELDS = new Set(["aiEngine", "telephonyProvider", "dograhWorkflowUuid", "telephonyConfigurationId", "fromPhoneNumberId"]);

function send(res, status, value) {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" });
  res.end(JSON.stringify(value));
  return true;
}
function fail(res, status, error) { return send(res, status, { error }); }
function page(url) {
  const raw = url.searchParams.get("limit") || "100";
  if (!/^\d+$/.test(raw)) return null;
  const limit = Number(raw);
  if (!Number.isSafeInteger(limit) || limit < 1 || limit > 200) return null;
  return limit;
}
function validOptionalPositiveInteger(value) {
  return value === undefined || (Number.isSafeInteger(value) && value > 0);
}

export async function handleTelephonyRoute(req, res, url, ctx) {
  const path = url.pathname;
  if (!path.startsWith("/api/v1/telephony/")) return false;
  if (!ctx.authAdmin(req)) return fail(res, 401, "unauthorized");
  const telephony = ensureTelephonyState(ctx.state);
  const parts = path.split("/").filter(Boolean).slice(3);
  const resource = parts[0] || "";

  if (req.method === "GET" && resource === "providers" && parts.length === 1) {
    const deviceCount = Number(ctx.configuredDeviceCount || 0);
    return send(res, 200, {
      aiEngines: [
        { id: "voicx_gemini", available: true, mode: "existing_android_runtime" },
        { id: "dograh", available: !!process.env.DOGRAH_API_KEY, mode: process.env.DOGRAH_API_KEY ? "api_key_configured" : "not_configured" }
      ],
      telephonyProviders: [
        { id: "android_sim", available: deviceCount > 0, configuredDevices: deviceCount },
        { id: "cloudonix", available: false, mode: "adapter_not_implemented" },
        { id: "sip_trunk", available: false, mode: "adapter_not_implemented" }
      ],
      callsStartedByThisApi: false
    });
  }

  if (resource === "routes" && req.method === "GET" && parts.length === 1)
    return send(res, 200, { routes: telephony.routes });

  if (resource === "routes" && req.method === "PUT" && parts.length === 3 && ROUTE_KINDS.has(parts[1])) {
    const kind = parts[1], id = decodeURIComponent(parts[2]);
    if (!isSafeRoutingId(id)) return fail(res, 400, "invalid_route_id");
    const body = await ctx.body(req);
    if (!body || typeof body !== "object" || Array.isArray(body) ||
        Object.keys(body).some(key => !ROUTE_FIELDS.has(key)) ||
        (!Object.keys(body).some(key => ROUTE_FIELDS.has(key)))) return fail(res, 400, "invalid_route_policy");
    if (body.aiEngine !== undefined && !isKnownAiEngine(body.aiEngine)) return fail(res, 400, "invalid_ai_engine");
    if (body.telephonyProvider !== undefined && !isKnownTelephonyProvider(body.telephonyProvider))
      return fail(res, 400, "invalid_telephony_provider");
    if (body.dograhWorkflowUuid !== undefined && !isValidDograhWorkflowId(body.dograhWorkflowUuid))
      return fail(res, 400, "invalid_dograh_workflow_uuid");
    if (!validOptionalPositiveInteger(body.telephonyConfigurationId) || !validOptionalPositiveInteger(body.fromPhoneNumberId))
      return fail(res, 400, "invalid_dograh_telephony_configuration");
    const current = telephony.routes[kind][id] || {};
    const policy = { ...current, ...body, updatedAt: new Date().toISOString() };
    telephony.routes[kind][id] = policy;
    ctx.audit("telephony.route.updated", "api-client", { kind, id, aiEngine: policy.aiEngine || null,
      telephonyProvider: policy.telephonyProvider || null });
    await ctx.save();
    return send(res, 200, { kind, id, policy });
  }

  if (resource === "sessions" && req.method === "GET" && parts.length === 1) {
    const limit = page(url);
    if (!limit) return fail(res, 400, "invalid_pagination");
    return send(res, 200, { sessions: telephony.sessions.slice(-limit).reverse() });
  }

  if (resource === "sessions" && req.method === "POST" && parts.length === 1) {
    const body = await ctx.body(req);
    if (!body || typeof body !== "object" || Array.isArray(body)) return fail(res, 400, "request_body_must_be_object");
    if (!new Set(["inbound", "outbound"]).has(body.direction)) return fail(res, 400, "invalid_call_direction");
    const allowed = new Set(["direction", "contactId", "campaignId", "agentId", ...ROUTE_FIELDS]);
    if (Object.keys(body).some(key => !allowed.has(key))) return fail(res, 400, "invalid_call_session_shape");
    for (const key of ["contactId", "campaignId", "agentId"]) {
      if (body[key] !== undefined && !isSafeRoutingId(body[key])) return fail(res, 400, `invalid_${key}`);
    }
    if (body.aiEngine !== undefined && !isKnownAiEngine(body.aiEngine)) return fail(res, 400, "invalid_ai_engine");
    if (body.telephonyProvider !== undefined && !isKnownTelephonyProvider(body.telephonyProvider))
      return fail(res, 400, "invalid_telephony_provider");
    if (body.dograhWorkflowUuid !== undefined && !isValidDograhWorkflowId(body.dograhWorkflowUuid))
      return fail(res, 400, "invalid_dograh_workflow_uuid");
    if (!validOptionalPositiveInteger(body.telephonyConfigurationId) || !validOptionalPositiveInteger(body.fromPhoneNumberId))
      return fail(res, 400, "invalid_dograh_telephony_configuration");
    if (body.direction === "outbound") {
      if (!body.contactId) return fail(res, 400, "outbound_contact_required");
      const contact = ctx.state.crm?.contacts?.find(item => item.id === body.contactId);
      if (!contact) return fail(res, 404, "contact_not_found");
      if (contact.optedOut === true || contact.doNotContact === true) return fail(res, 409, "contact_opted_out");
      if (contact.consent?.call !== true) return fail(res, 409, "call_consent_required");
    }
    const idempotencyKey = String(req.headers["idempotency-key"] || "").trim();
    if (idempotencyKey && !/^[A-Za-z0-9._:-]{1,128}$/.test(idempotencyKey)) return fail(res, 400, "invalid_idempotency_key");
    const result = createCallSession(ctx.state, body, { idempotencyKey: idempotencyKey || null });
    if (result.error) return fail(res, 409, result.error);
    ctx.audit("telephony.session.created", "api-client", { voicxCallId: result.session.voicxCallId,
      direction: result.session.direction, aiEngine: result.session.aiEngine,
      telephonyProvider: result.session.telephonyProvider, deduplicated: result.deduplicated });
    if (!result.deduplicated) await ctx.save();
    return send(res, result.deduplicated ? 200 : 202, { session: result.session, deduplicated: result.deduplicated,
      delivery: "session_recorded_no_call_started" });
  }

  if (resource === "sessions" && parts[1] && parts[2] === "dograh" && parts[3] === "start" && req.method === "POST" && parts.length === 4) {
    const session = telephony.sessions.find(item => item.voicxCallId === parts[1]);
    if (!session) return fail(res, 404, "call_session_not_found");
    const body = await ctx.body(req);
    if (!body || typeof body !== "object" || Array.isArray(body) || Object.keys(body).some(key => key !== "confirmLiveCall"))
      return fail(res, 400, "invalid_dograh_start_request");
    if (body.confirmLiveCall !== true) return fail(res, 400, "explicit_live_call_confirmation_required");
    if (ctx.dograhLiveCallsEnabled !== true) return fail(res, 503, "live_dograh_calls_disabled");
    if (!ctx.dograhAdapter?.configured) return fail(res, 503, "dograh_api_key_not_configured");
    if (session.direction !== "outbound" || session.aiEngine !== "dograh") return fail(res, 409, "session_not_dograh_outbound");
    if (session.telephonyProvider !== "cloudonix") return fail(res, 409, "dograh_adapter_requires_cloudonix_telephony");
    if (session.dispatchState === "started") return send(res, 200, { session, deduplicated: true });
    if (session.dispatchState !== "not_started") return fail(res, 409, "dograh_dispatch_not_retryable");
    if (!isValidDograhWorkflowId(session.dograhWorkflowUuid)) return fail(res, 409, "dograh_workflow_uuid_not_configured");
    const contact = ctx.state.crm?.contacts?.find(item => item.id === session.contactId);
    if (!contact || !contact.phone) return fail(res, 409, "outbound_contact_phone_required");
    if (!/^\+[1-9]\d{6,14}$/.test(contact.phone)) return fail(res, 409, "outbound_phone_must_be_e164");
    if (contact.optedOut === true || contact.doNotContact === true || contact.consent?.call !== true)
      return fail(res, 409, "outbound_contact_not_authorized");

    session.dispatchState = "requesting";
    session.updatedAt = new Date().toISOString();
    ctx.audit("telephony.dograh.dispatch_started", "api-client", { voicxCallId: session.voicxCallId });
    await ctx.save();
    try {
      const result = await ctx.dograhAdapter.startOutbound({
        workflowUuid: session.dograhWorkflowUuid,
        phoneNumber: contact.phone,
        initialContext: { voicx_call_id: session.voicxCallId, contact_id: session.contactId,
          ...(session.campaignId ? { campaign_id: session.campaignId } : {}) },
        ...(session.telephonyConfigurationId ? { telephonyConfigurationId: session.telephonyConfigurationId } : {}),
        ...(session.fromPhoneNumberId ? { fromPhoneNumberId: session.fromPhoneNumberId } : {})
      });
      addProviderReference(session, "dograh", String(result.workflowRunId));
      session.dispatchState = "started";
      session.providerStartStatus = result.status;
      session.status = normalizeCallStatus("dograh", result.status);
      if (session.status === "unknown" || session.status === "queued") session.status = "initiating";
      session.updatedAt = new Date().toISOString();
      ctx.audit("telephony.dograh.dispatch_accepted", "dograh", { voicxCallId: session.voicxCallId,
        dograhWorkflowRunId: result.workflowRunId });
      await ctx.save();
      return send(res, 202, { session, workflowRunName: result.workflowRunName });
    } catch (error) {
      session.dispatchState = error?.ambiguous ? "ambiguous" : "failed";
      session.dispatchError = error?.ambiguous ? "provider_response_ambiguous_manual_reconciliation_required" :
        error?.status ? `dograh_http_${error.status}` : "dograh_dispatch_failed";
      session.updatedAt = new Date().toISOString();
      ctx.audit("telephony.dograh.dispatch_failed", "dograh", { voicxCallId: session.voicxCallId,
        dispatchState: session.dispatchState, error: session.dispatchError });
      await ctx.save();
      return fail(res, error?.ambiguous ? 502 : 502, session.dispatchError);
    }
  }

  if (resource === "sessions" && parts[1] && req.method === "GET" && parts.length === 2) {
    const session = telephony.sessions.find(item => item.voicxCallId === parts[1]);
    return session ? send(res, 200, { session }) : fail(res, 404, "call_session_not_found");
  }

  if (resource === "sessions" && parts[1] && parts[2] === "events" && req.method === "POST" && parts.length === 3) {
    const session = telephony.sessions.find(item => item.voicxCallId === parts[1]);
    if (!session) return fail(res, 404, "call_session_not_found");
    const body = await ctx.body(req);
    if (!body || typeof body !== "object" || Array.isArray(body) ||
        Object.keys(body).some(key => !["provider", "eventId", "status", "occurredAt", "externalCallId", "detail"].includes(key)))
      return fail(res, 400, "invalid_provider_event_shape");
    const result = applyCallEvent(ctx.state, session, body);
    if (result.error) return fail(res, result.error.endsWith("conflict") ? 409 : 400, result.error);
    if (!result.deduplicated) {
      ctx.audit("telephony.provider.event", "api-client", { voicxCallId: session.voicxCallId,
        provider: body.provider, eventId: body.eventId, status: result.event.normalizedStatus,
        outOfOrder: result.outOfOrder });
      await ctx.save();
    }
    return send(res, result.deduplicated ? 200 : 202, { event: result.event, session,
      deduplicated: result.deduplicated, outOfOrder: !!result.outOfOrder });
  }

  return fail(res, 404, "telephony_route_not_found");
}
