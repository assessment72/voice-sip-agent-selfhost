import test from "node:test";
import assert from "node:assert/strict";
import { buildPerformanceMetrics, resolvePeriod } from "./analytics.mjs";

const base = Date.parse("2026-12-01T00:00:00.000Z");
const at = seconds => new Date(base + seconds * 1000).toISOString();
const event = (callId, status, direction, seconds, deviceId = "phone-1") => ({
  eventId: `${callId}-${status}-${seconds}`, callId, deviceId,
  type: "gateway.call.state", status, direction, occurredAt: at(seconds)
});

test("aggregates only gateway call metadata and reports unknown outcomes without guessing", () => {
  const state = {
    deviceEvents: [
      event("call-a", "ringing", "incoming", 0),
      event("call-a", "active", "incoming", 5),
      event("call-a", "ended", "incoming", 65),
      event("call-b", "ringing", "outgoing", 10),
      event("call-b", "ended", "outgoing", 20),
      event("call-old", "active", "incoming", -1000)
    ],
    crm: {
      contacts: [{ id: "private", phone: "+967700000000" }],
      tasks: [{ id: "task-1", createdAt: at(10), status: "done" }],
      outbox: [{ id: "job-1", createdAt: at(12), status: "queued" }]
    }
  };
  const metrics = buildPerformanceMetrics(state, at(0), at(90));
  assert.equal(metrics.gatewayCalls.callsObserved, 2);
  assert.equal(metrics.gatewayCalls.incomingCalls, 1);
  assert.equal(metrics.gatewayCalls.outgoingCalls, 1);
  assert.equal(metrics.gatewayCalls.endedAfterActive, 1);
  assert.equal(metrics.gatewayCalls.endedWithoutObservedActive, 1);
  assert.equal(metrics.gatewayCalls.averageConnectedDurationSeconds, 60);
  assert.equal(metrics.contactsTotal, 1);
  assert.equal(metrics.tasksDoneAtReportTime, 1);
  assert.equal(metrics.outboxJobsCreated, 1);
  assert.equal(JSON.stringify(metrics).includes("+967700000000"), false);
});

test("accepts a default seven-day period and rejects invalid or excessive ranges", () => {
  const now = base + 1_000_000;
  const defaults = resolvePeriod(undefined, undefined, now);
  assert.equal(defaults.endMs, now);
  assert.equal(defaults.endMs - defaults.startMs, 7 * 24 * 60 * 60 * 1000);
  assert.equal(resolvePeriod("invalid", at(10), now), null);
  assert.equal(resolvePeriod(at(10), at(0), now), null);
  assert.equal(resolvePeriod(at(0), new Date(base + 367 * 86400000).toISOString(), now), null);
});
