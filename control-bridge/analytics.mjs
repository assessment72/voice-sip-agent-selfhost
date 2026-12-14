const DAY_MS = 24 * 60 * 60 * 1000;
const EVENT_STATUSES = new Set(["ringing", "connecting", "active", "ended"]);

export function resolvePeriod(periodStart, periodEnd, now = Date.now()) {
  const endMs = periodEnd === undefined || periodEnd === null || periodEnd === "" ? now : Date.parse(periodEnd);
  const startMs = periodStart === undefined || periodStart === null || periodStart === ""
    ? endMs - 7 * DAY_MS : Date.parse(periodStart);
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || startMs > endMs || endMs - startMs > 366 * DAY_MS)
    return null;
  return { startMs, endMs, periodStart: new Date(startMs).toISOString(), periodEnd: new Date(endMs).toISOString() };
}

function inPeriod(value, startMs, endMs) {
  const at = Date.parse(value || "");
  return Number.isFinite(at) && at >= startMs && at <= endMs;
}

function callsInPeriod(events, startMs, endMs) {
  const grouped = new Map();
  for (const event of events) {
    if (event?.type !== "gateway.call.state" || typeof event.deviceId !== "string" ||
        typeof event.callId !== "string" || !EVENT_STATUSES.has(event.status) ||
        !["incoming", "outgoing"].includes(event.direction) || !Number.isFinite(Date.parse(event.occurredAt || ""))) continue;
    const key = `${event.deviceId}:${event.callId}`;
    const rows = grouped.get(key) || [];
    rows.push(event);
    grouped.set(key, rows);
  }
  return [...grouped.values()].filter(rows => rows.some(event => inPeriod(event.occurredAt, startMs, endMs)))
    .map(rows => rows.sort((a, b) => Date.parse(a.occurredAt) - Date.parse(b.occurredAt)));
}

export function buildPerformanceMetrics(state, periodStart, periodEnd, now = Date.now()) {
  const period = resolvePeriod(periodStart, periodEnd, now);
  if (!period) throw new Error("invalid_report_period");
  const { startMs, endMs } = period;
  const crm = state?.crm || {};
  const calls = callsInPeriod(Array.isArray(state?.deviceEvents) ? state.deviceEvents : [], startMs, endMs);
  const inPeriodEvents = (Array.isArray(state?.deviceEvents) ? state.deviceEvents : [])
    .filter(event => event?.type === "gateway.call.state" && inPeriod(event.occurredAt, startMs, endMs));
  const countStatus = status => inPeriodEvents.filter(event => event.status === status).length;
  const endedCalls = calls.map(rows => ({
    endedAt: rows.findLast(event => event.status === "ended" && inPeriod(event.occurredAt, startMs, endMs)),
    firstActive: rows.find(event => event.status === "active")
  })).filter(call => call.endedAt);
  const durations = endedCalls.filter(call => call.firstActive &&
    Date.parse(call.endedAt.occurredAt) >= Date.parse(call.firstActive.occurredAt))
    .map(call => (Date.parse(call.endedAt.occurredAt) - Date.parse(call.firstActive.occurredAt)) / 1000);
  const outbox = (Array.isArray(crm.outbox) ? crm.outbox : [])
    .filter(job => inPeriod(job.createdAt, startMs, endMs));
  const tasks = (Array.isArray(crm.tasks) ? crm.tasks : [])
    .filter(task => inPeriod(task.createdAt, startMs, endMs));
  const callsByDirection = direction => calls.filter(rows => rows[0]?.direction === direction).length;
  const statusOrder = ["queued", "sent", "delivered", "failed", "replied", "cancelled"];

  return {
    periodStart: period.periodStart,
    periodEnd: period.periodEnd,
    contactsTotal: Array.isArray(crm.contacts) ? crm.contacts.length : 0,
    tasksCreated: tasks.length,
    tasksDoneAtReportTime: tasks.filter(task => task.status === "done").length,
    outboxJobsCreated: outbox.length,
    outboxByStatus: Object.fromEntries(statusOrder.map(status =>
      [status, outbox.filter(job => job.status === status).length])),
    gatewayCalls: {
      callsObserved: calls.length,
      incomingCalls: callsByDirection("incoming"),
      outgoingCalls: callsByDirection("outgoing"),
      stateEvents: inPeriodEvents.length,
      ringingEvents: countStatus("ringing"),
      activeEvents: countStatus("active"),
      endedEvents: countStatus("ended"),
      callsEndedInPeriod: endedCalls.length,
      endedAfterActive: durations.length,
      endedWithoutObservedActive: endedCalls.length - durations.length,
      averageConnectedDurationSeconds: durations.length
        ? Math.round(durations.reduce((sum, value) => sum + value, 0) / durations.length) : null
    }
  };
}
