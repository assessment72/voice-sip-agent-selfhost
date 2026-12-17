const DEFAULT_BASE_URL = "https://api.dograh.com";

export class DograhApiError extends Error {
  constructor(message, { status = null, retryable = false, ambiguous = false } = {}) {
    super(message);
    this.name = "DograhApiError";
    this.status = status;
    this.retryable = retryable;
    this.ambiguous = ambiguous;
  }
}

function safeBaseUrl(value) {
  let url;
  try { url = new URL(value || DEFAULT_BASE_URL); }
  catch { throw new DograhApiError("dograh_base_url_invalid"); }
  if (url.username || url.password || url.search || url.hash ||
      !(url.protocol === "https:" || ((url.hostname === "localhost" || url.hostname === "127.0.0.1") && url.protocol === "http:")))
    throw new DograhApiError("dograh_base_url_must_be_https");
  return url.toString().replace(/\/$/, "");
}

function safeSegment(value, name) {
  const text = String(value ?? "");
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(text)) throw new DograhApiError(`invalid_${name}`);
  return encodeURIComponent(text);
}

async function responseJson(response) {
  const text = await response.text();
  if (!text) return {};
  try { return JSON.parse(text); }
  catch { throw new DograhApiError("dograh_invalid_json_response", { status: response.status }); }
}

export class DograhAdapter {
  constructor({ apiKey = process.env.DOGRAH_API_KEY || "", baseUrl = process.env.DOGRAH_BASE_URL || DEFAULT_BASE_URL,
    fetchImpl = fetch, timeoutMs = 15_000 } = {}) {
    this.apiKey = apiKey;
    this.baseUrl = safeBaseUrl(baseUrl);
    this.fetchImpl = fetchImpl;
    this.timeoutMs = timeoutMs;
  }

  get configured() { return typeof this.apiKey === "string" && this.apiKey.length > 0; }

  async startOutbound({ workflowUuid, phoneNumber, initialContext = undefined,
    telephonyConfigurationId = undefined, fromPhoneNumberId = undefined, modelOverrides = undefined } = {}) {
    if (!this.configured) throw new DograhApiError("dograh_api_key_not_configured");
    const workflow = safeSegment(workflowUuid, "workflow_uuid");
    if (typeof phoneNumber !== "string" || !/^\+[1-9]\d{6,14}$/.test(phoneNumber))
      throw new DograhApiError("phone_number_must_be_e164");
    const body = { phone_number: phoneNumber };
    if (initialContext !== undefined) {
      if (!initialContext || typeof initialContext !== "object" || Array.isArray(initialContext))
        throw new DograhApiError("initial_context_must_be_object");
      body.initial_context = initialContext;
    }
    if (telephonyConfigurationId !== undefined) {
      if (!Number.isSafeInteger(telephonyConfigurationId) || telephonyConfigurationId < 1)
        throw new DograhApiError("invalid_telephony_configuration_id");
      body.telephony_configuration_id = telephonyConfigurationId;
    }
    if (fromPhoneNumberId !== undefined) {
      if (!Number.isSafeInteger(fromPhoneNumberId) || fromPhoneNumberId < 1)
        throw new DograhApiError("invalid_from_phone_number_id");
      body.from_phone_number_id = fromPhoneNumberId;
    }
    if (modelOverrides !== undefined) body.model_overrides = modelOverrides;

    let response;
    try {
      response = await this.fetchImpl(`${this.baseUrl}/api/v1/public/agent/workflow/${workflow}`, {
        method: "POST",
        headers: { "content-type": "application/json", "X-API-Key": this.apiKey },
        body: JSON.stringify(body),
        signal: AbortSignal.timeout(this.timeoutMs)
      });
    } catch {
      // The documented trigger endpoint has no idempotency contract. A timeout may
      // happen after Dograh accepted the call, so never auto-retry this POST.
      throw new DograhApiError("dograh_trigger_result_ambiguous_do_not_retry", { ambiguous: true });
    }
    const payload = await responseJson(response);
    if (!response.ok) throw new DograhApiError("dograh_trigger_rejected", { status: response.status });
    if (!Number.isSafeInteger(payload.workflow_run_id) || !payload.status)
      throw new DograhApiError("dograh_trigger_response_invalid", { status: response.status, ambiguous: true });
    return {
      status: String(payload.status).slice(0, 80),
      workflowRunId: payload.workflow_run_id,
      workflowRunName: typeof payload.workflow_run_name === "string" ? payload.workflow_run_name.slice(0, 200) : ""
    };
  }

  async getWorkflowRun({ workflowId, runId } = {}) {
    if (!this.configured) throw new DograhApiError("dograh_api_key_not_configured");
    if (!Number.isSafeInteger(workflowId) || workflowId < 1 || !Number.isSafeInteger(runId) || runId < 1)
      throw new DograhApiError("workflow_id_and_run_id_must_be_positive_integers");
    let response;
    try {
      response = await this.fetchImpl(`${this.baseUrl}/api/v1/workflow/${workflowId}/runs/${runId}`, {
        method: "GET", headers: { "X-API-Key": this.apiKey },
        signal: AbortSignal.timeout(this.timeoutMs)
      });
    } catch {
      throw new DograhApiError("dograh_run_fetch_failed", { retryable: true });
    }
    const payload = await responseJson(response);
    if (!response.ok) throw new DograhApiError("dograh_run_fetch_rejected", {
      status: response.status, retryable: response.status === 429 || response.status >= 500
    });
    return payload;
  }
}
